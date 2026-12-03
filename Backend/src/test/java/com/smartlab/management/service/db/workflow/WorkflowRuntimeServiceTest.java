package com.smartlab.management.service.db.workflow;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartlab.engine.workflow.WorkflowTriggerState;
import com.smartlab.global.event.WorkflowNodeObservationEvent;
import com.smartlab.global.util.JsonNodeSupport;
import com.smartlab.management.entity.workflow.FlowNode;
import com.smartlab.management.entity.workflow.Task;
import com.smartlab.management.entity.workflow.TaskStep;
import com.smartlab.management.mapper.workflow.FlowNodeMapper;
import com.smartlab.management.mapper.workflow.TaskMapper;
import com.smartlab.management.mapper.workflow.TaskStepMapper;
import com.smartlab.management.service.db.resource.adapter.VirtualLeaseService;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

class WorkflowRuntimeServiceTest {
    @Test
    void storesRepeatedSignalAsOneDurableEventByEventIdAndAcknowledgesIt() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        WorkflowRuntimeService runtime = runtime(steps, mock(FlowNodeMapper.class));
        TaskStep step = step("SUCCEEDED");
        step.setVariableSpace(JsonNodeSupport.objectNode());
        when(steps.selectById(step.getId())).thenReturn(step);
        ArrayNode snapshot = JsonNodeSupport.arrayNode().add(JsonNodeSupport.objectNode()
                .put("interfaceName", "workflow-in").put("signalName", "ACTIVE"));
        ObjectNode payload = JsonNodeSupport.objectNode().put("cycle", 1);

        runtime.receiveWorkflowEvent(step, snapshot, "workflow-in", "ACTIVE", payload, "event-1");
        runtime.receiveWorkflowEvent(step, snapshot, "workflow-in", "ACTIVE", payload, "event-1");

        assertEquals(1, runtime.pendingWorkflowEvents(step).size());
        assertEquals("event-1", runtime.pendingWorkflowEvents(step).get(0).path("eventId").asText());
        assertEquals("ACTIVE", step.getInterfaceInSnapshot().get(0).path("signalName").asText());
        runtime.acknowledgeWorkflowEvent(step, "event-1");
        runtime.receiveWorkflowEvent(step, snapshot, "workflow-in", "ACTIVE", payload, "event-1");

        assertTrue(runtime.pendingWorkflowEvents(step).isEmpty());
        verify(steps, times(4)).updateById(step);
    }

    @Test
    void succeededReentryStartsANewExecutionAndClearsPreviousTiming() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        TaskMapper tasks = mock(TaskMapper.class);
        FlowNodeMapper nodes = mock(FlowNodeMapper.class);
        WorkflowRuntimeService runtime = new WorkflowRuntimeService(tasks, steps, nodes,
                mock(ExecutionLogService.class), mock(ApplicationEventPublisher.class));
        Task task = new Task();
        task.setId(5L);
        TaskStep step = step("SUCCEEDED");
        step.setVariableSpace(JsonNodeSupport.objectNode().put("_executionNo", 1));
        step.setStartTime(java.time.OffsetDateTime.now().minusMinutes(2));
        step.setEndTime(java.time.OffsetDateTime.now().minusMinutes(1));
        step.setDurationMs(60_000L);
        ObjectNode lifecycle = JsonNodeSupport.objectNode();
        lifecycle.putArray("states").add("PENDING").add("RUNNING").add("SUCCEEDED");
        lifecycle.putArray("transitions").addObject()
                .put("fromStateName", "SUCCEEDED").put("toStateName", "RUNNING");
        FlowNode node = node(lifecycle);
        when(steps.selectById(step.getId())).thenReturn(step);

        runtime.transitionNodeLifecycle(task, step, node, "RUNNING");

        assertEquals("RUNNING", step.getNodeStatus());
        assertEquals(2, step.getVariableSpace().path("_executionNo").asInt());
        assertNotNull(step.getStartTime());
        assertTrue(step.getEndTime() == null);
        assertTrue(step.getDurationMs() == null);
    }

    @Test
    void stopsAcceptingFeedbackEventsAtTheDeclaredTraversalLimit() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        WorkflowRuntimeService runtime = runtime(steps, mock(FlowNodeMapper.class));
        TaskStep step = step("RUNNING");
        step.setVariableSpace(JsonNodeSupport.objectNode());
        when(steps.selectById(step.getId())).thenReturn(step);
        ArrayNode snapshot = JsonNodeSupport.arrayNode();

        assertNotNull(runtime.receiveWorkflowEvent(step, snapshot, "loop-in", "ACTIVE", null,
                "loop-event-1", "camera-retry", 2));
        assertNotNull(runtime.receiveWorkflowEvent(step, snapshot, "loop-in", "ACTIVE", null,
                "loop-event-2", "camera-retry", 2));
        assertTrue(runtime.receiveWorkflowEvent(step, snapshot, "loop-in", "ACTIVE", null,
                "loop-event-3", "camera-retry", 2) == null);

        assertEquals(2, step.getVariableSpace().path("_loopTraversalCounts").path("camera-retry").asInt());
        assertEquals(2, runtime.pendingWorkflowEvents(step).size());
    }

    @Test
    void terminationSettlesAsAbortedWhenAnyNodeFailed() {
        TaskMapper tasks = mock(TaskMapper.class);
        TaskStepMapper steps = mock(TaskStepMapper.class);
        Task task = new Task();
        task.setId(5L);
        task.setTaskStatus("TERMINATING");
        when(tasks.selectById(5L)).thenReturn(task);
        when(steps.selectCount(any())).thenReturn(0L, 1L);
        WorkflowRuntimeService runtime = new WorkflowRuntimeService(tasks, steps, mock(FlowNodeMapper.class),
                mock(ExecutionLogService.class), mock(ApplicationEventPublisher.class));

        Task result = runtime.completeTerminationIfSettled(5L);

        assertEquals("TERMINATED", result.getTaskStatus());
        verify(tasks).updateById(task);
    }

    @Test
    void createStepInitializesCanonicalInputAndOutputInterfaceArrays() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        WorkflowRuntimeService runtime = runtime(steps, mock(FlowNodeMapper.class));
        Task task = new Task();
        task.setId(5L);
        task.setTaskVariables(JsonNodeSupport.objectNode());
        FlowNode node = node(lifecycle("PENDING", "RUNNING", "RUNNING", "SUCCEEDED"));
        node.setInterfaces(interfaces());
        when(steps.selectOne(any())).thenReturn(null);

        TaskStep created = runtime.createStep(task, node, null, 0, null);

        assertTrue(created.getInterfaceInSnapshot().isArray());
        assertTrue(created.getInterfaceOutSnapshot().isArray());
        assertEquals(2, created.getInterfaceInSnapshot().size());
        assertEquals("workflow-in", created.getInterfaceInSnapshot().get(0).path("interfaceName").asText());
        assertTrue(created.getInterfaceInSnapshot().get(0).path("signalName").isNull());
        assertEquals(1, created.getInterfaceOutSnapshot().size());
        assertEquals("workflow-out", created.getInterfaceOutSnapshot().get(0).path("interfaceName").asText());
        assertTrue(created.getInterfaceOutSnapshot().get(0).path("signalName").isNull());
        assertTrue(created.getPortInSnapshot().isArray());
        assertTrue(created.getPortOutSnapshot().isArray());
        assertEquals(0, created.getPortInSnapshot().size());
        assertEquals(0, created.getPortOutSnapshot().size());
    }

    @Test
    void createStepInitializesCanonicalInputAndOutputPortArrays() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        WorkflowRuntimeService runtime = runtime(steps, mock(FlowNodeMapper.class));
        Task task = new Task();
        task.setId(5L);
        task.setTaskVariables(JsonNodeSupport.objectNode());
        FlowNode node = node(lifecycle("PENDING", "RUNNING", "RUNNING", "SUCCEEDED"));
        node.setInterfaces(interfaces());
        ArrayNode ports = JsonNodeSupport.arrayNode();
        ports.addObject().put("name", "temperatureIn").put("direction", "IN")
                .put("internalVariableName", "target");
        ports.addObject().put("name", "temperatureOut").put("direction", "OUT")
                .put("internalVariableName", "measured");
        node.setPorts(ports);
        when(steps.selectOne(any())).thenReturn(null);

        TaskStep created = runtime.createStep(task, node, null, 0, null);

        assertEquals(1, created.getPortInSnapshot().size());
        assertEquals("temperatureIn", created.getPortInSnapshot().get(0).path("portName").asText());
        assertTrue(created.getPortInSnapshot().get(0).path("value").isNull());
        assertEquals(1, created.getPortOutSnapshot().size());
        assertEquals("temperatureOut", created.getPortOutSnapshot().get(0).path("portName").asText());
        assertTrue(created.getPortOutSnapshot().get(0).path("value").isNull());
    }

    @Test
    void createStepInitializesDeclaredInternalVariableDefaultsWithoutOverwritingTaskValues() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        WorkflowRuntimeService runtime = runtime(steps, mock(FlowNodeMapper.class));
        Task task = new Task();
        task.setId(5L);
        task.setTaskVariables(JsonNodeSupport.objectNode().put("preset", 7));
        FlowNode node = node(lifecycle("PENDING", "RUNNING", "RUNNING", "SUCCEEDED"));
        node.setInterfaces(interfaces());
        node.setInVariables(JsonNodeSupport.arrayNode()
                .add(JsonNodeSupport.objectNode().put("name", "aggregateCount")
                        .put("dataType", "INTEGER").put("initialValue", 0))
                .add(JsonNodeSupport.objectNode().put("name", "preset")
                        .put("dataType", "INTEGER").put("initialValue", 1)));
        when(steps.selectOne(any())).thenReturn(null);
        doAnswer(invocation -> {
            ((TaskStep) invocation.getArgument(0)).setId(10L);
            return 1;
        }).when(steps).insert(any(TaskStep.class));

        TaskStep created = runtime.createStep(task, node, null, 0, null);

        assertTrue(created.getVariableSpace().has("aggregateCount"));
        assertEquals(0, created.getVariableSpace().path("aggregateCount").asInt());
        assertEquals(7, created.getVariableSpace().path("preset").asInt());
        assertEquals("VARIABLES_CHANGED", runtime.pendingWorkflowEvents(created).get(1)
                .path("eventType").asText());
        assertEquals("aggregateCount", runtime.pendingWorkflowEvents(created).get(1)
                .path("payload").path("changedPaths").get(0).asText());
    }

    @Test
    void pollsActiveAndUnobservedTerminalStepsOnly() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        WorkflowRuntimeService runtime = runtime(steps, mock(FlowNodeMapper.class));
        TaskStep pending = stepWithId(11L, "PENDING");
        TaskStep running = stepWithId(12L, "RUNNING");
        TaskStep terminating = stepWithId(13L, "TERMINATING");
        TaskStep succeeded = stepWithId(14L, "SUCCEEDED");
        TaskStep failed = stepWithId(15L, "FAILED");
        TaskStep terminated = stepWithId(16L, "TERMINATED");
        TaskStep observed = stepWithId(17L, "SUCCEEDED");
        observed.setVariableSpace(JsonNodeSupport.objectNode().set("_triggerStates",
                JsonNodeSupport.objectNode().put(WorkflowTriggerState.TERMINAL_OBSERVED_KEY, true)));
        when(steps.selectList(any())).thenReturn(List.of(
                pending, running, terminating, succeeded, failed, terminated, observed));

        List<TaskStep> pollable = runtime.pollableSteps(5L);

        assertEquals(List.of(pending, running, terminating, succeeded, failed, terminated), pollable);
    }

    @Test
    void updatesCanonicalOutputSnapshotWithoutChangingItsShape() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        WorkflowRuntimeService runtime = runtime(steps, mock(FlowNodeMapper.class));
        TaskStep step = step("RUNNING");
        ArrayNode snapshot = JsonNodeSupport.arrayNode();
        snapshot.addObject().put("interfaceName", "workflow-out").put("signalName", "ACTIVE");

        runtime.updateOutputSnapshot(step, snapshot);

        assertTrue(step.getInterfaceOutSnapshot().isArray());
        assertEquals(snapshot, step.getInterfaceOutSnapshot());
        verify(steps).updateById(step);
    }

    @Test
    void updateOutputSnapshotPreservesPersistedVariableSpaceFromDatabase() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        WorkflowRuntimeService runtime = runtime(steps, mock(FlowNodeMapper.class));
        TaskStep stale = stepWithId(12L, "RUNNING");
        stale.setVariableSpace(JsonNodeSupport.objectNode().put("stale", true));
        TaskStep persisted = stepWithId(12L, "RUNNING");
        ObjectNode latestVariables = JsonNodeSupport.objectNode();
        latestVariables.putObject("_workflowEventAcks").put("evt-1", true);
        persisted.setVariableSpace(latestVariables);
        when(steps.selectByIdForUpdate(12L)).thenReturn(persisted);
        ArrayNode snapshot = JsonNodeSupport.arrayNode();
        snapshot.addObject().put("interfaceName", "Interface_state_out").put("signalName", "WF_EXECUTE_START");

        runtime.updateOutputSnapshot(stale, snapshot);

        verify(steps).updateById(persisted);
        assertEquals(snapshot, persisted.getInterfaceOutSnapshot());
        assertTrue(persisted.getVariableSpace().path("_workflowEventAcks").path("evt-1").asBoolean());
        assertTrue(stale.getVariableSpace().path("_workflowEventAcks").path("evt-1").asBoolean());
    }

    @Test
    void failStepPreservesCanonicalArrayInterfaceOutSnapshot() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        FlowNodeMapper nodes = mock(FlowNodeMapper.class);
        WorkflowRuntimeService runtime = runtime(steps, nodes);
        TaskStep step = stepWithId(20L, "RUNNING");
        step.setFlowNodeId(5L);
        step.setTaskId(9L);
        ArrayNode existingOut = JsonNodeSupport.arrayNode();
        existingOut.addObject().put("interfaceName", "Interface_state_out").put("signalName", "WF_EXECUTE_START");
        step.setInterfaceOutSnapshot(existingOut);
        FlowNode flowNode = new FlowNode();
        flowNode.setId(5L);
        when(steps.selectByIdForUpdate(20L)).thenReturn(step);
        when(nodes.selectById(5L)).thenReturn(flowNode);

        runtime.failStep(step, "终止目标messageId与当前普通命令不一致");

        assertEquals("FAILED", step.getNodeStatus());
        assertTrue(step.getInterfaceOutSnapshot().isArray());
        assertEquals(existingOut, step.getInterfaceOutSnapshot());
    }

    @Test
    void snapshotAndPortUpdatesPublishNodeObservation() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        FlowNodeMapper nodes = mock(FlowNodeMapper.class);
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        WorkflowRuntimeService runtime = new WorkflowRuntimeService(mock(TaskMapper.class), steps, nodes,
                mock(ExecutionLogService.class), events);
        TaskStep step = step("RUNNING");
        when(nodes.selectById(7L)).thenReturn(node(lifecycle("PENDING", "RUNNING", "RUNNING", "SUCCEEDED")));
        ArrayNode snapshot = JsonNodeSupport.arrayNode();
        snapshot.addObject().put("interfaceName", "workflow-in").put("signalName", "ACTIVE");

        runtime.updateInputSnapshot(step, snapshot);
        runtime.updateOutputSnapshot(step, snapshot);
        runtime.updatePortInSnapshot(step, snapshot);
        runtime.updatePortOutSnapshot(step, snapshot);

        verify(events, times(4)).publishEvent(any(WorkflowNodeObservationEvent.class));
    }

    @Test
    void explicitlyTransitionsPendingNodeToRunningThroughDeclaredLifecycleEdge() throws Exception {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        FlowNodeMapper nodes = mock(FlowNodeMapper.class);
        WorkflowRuntimeService runtime = runtime(steps, nodes);
        TaskStep step = step("PENDING");
        FlowNode node = node(lifecycle("PENDING", "RUNNING", "RUNNING", "SUCCEEDED"));
        Task task = new Task();
        task.setId(5L);
        task.setTaskStatus("RUNNING");
        when(steps.selectById(11L)).thenReturn(step);

        runtime.getClass()
                .getMethod("transitionNodeLifecycle", Task.class, TaskStep.class, FlowNode.class, String.class)
                .invoke(runtime, task, step, node, "RUNNING");

        assertEquals("RUNNING", step.getNodeStatus());
        assertNotNull(step.getStartTime());
        verify(steps, times(2)).updateById(step);
    }

    @Test
    void createStepLogsCanonicalNodeCreatedMessage() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        ExecutionLogService logs = mock(ExecutionLogService.class);
        WorkflowService workflows = mock(WorkflowService.class);
        WorkflowRuntimeService runtime = new WorkflowRuntimeService(mock(TaskMapper.class), steps,
                mock(FlowNodeMapper.class), logs, mock(ApplicationEventPublisher.class), workflows);
        Task task = new Task();
        task.setId(5L);
        task.setTaskVariables(JsonNodeSupport.objectNode());
        FlowNode node = node(lifecycle("PENDING", "RUNNING", "RUNNING", "SUCCEEDED"));
        node.setInterfaces(interfaces());
        when(steps.selectOne(any())).thenReturn(null);
        when(workflows.nodeName(3L, 1L)).thenReturn("start1");

        runtime.createStep(task, node, null, 0, null);

        verify(logs).append(eq("TASK"), eq(5L), nullable(Long.class), isNull(), eq("INFO"), eq("节点已创建: start1 (#1)"));
    }

    @Test
    void lifecycleTransitionLogsCanonicalStateChange() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        ExecutionLogService logs = mock(ExecutionLogService.class);
        WorkflowService workflows = mock(WorkflowService.class);
        WorkflowRuntimeService runtime = new WorkflowRuntimeService(mock(TaskMapper.class), steps,
                mock(FlowNodeMapper.class), logs, mock(ApplicationEventPublisher.class), workflows);
        TaskStep step = step("PENDING");
        FlowNode node = node(lifecycle("PENDING", "RUNNING", "RUNNING", "SUCCEEDED"));
        Task task = new Task();
        task.setId(5L);
        task.setTaskStatus("RUNNING");
        when(steps.selectById(11L)).thenReturn(step);
        when(workflows.nodeName(3L, 1L)).thenReturn("start1");

        runtime.transitionNodeLifecycle(task, step, node, "RUNNING");

        verify(logs).append(eq("TASK"), eq(5L), eq(11L), isNull(), eq("INFO"),
                eq("节点 start1 (#1) 生命周期 PENDING → RUNNING"));
    }

    @Test
    void mergeVariableSpaceSkipsWriteWhenValuesAreAlreadyPresent() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        WorkflowRuntimeService runtime = runtime(steps, mock(FlowNodeMapper.class));
        TaskStep step = step("RUNNING");
        step.setVariableSpace(JsonNodeSupport.objectNode().put("temperature", 28));
        when(steps.selectById(11L)).thenReturn(step);

        runtime.mergeVariableSpace(step, JsonNodeSupport.objectNode().put("temperature", 28));

        verify(steps, never()).updateById(step);
    }

    @Test
    void rejectsNodeStatusTransitionThatIsNotDeclaredByLifecycle() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        FlowNodeMapper nodes = mock(FlowNodeMapper.class);
        WorkflowRuntimeService runtime = runtime(steps, nodes);
        TaskStep step = step("RUNNING");
        when(steps.selectById(11L)).thenReturn(step);
        when(nodes.selectById(7L)).thenReturn(node(lifecycle("PENDING", "RUNNING", "PENDING", "RUNNING")));

        assertThrows(IllegalStateException.class, () -> runtime.completeStep(step, JsonNodeSupport.objectNode()));
        verify(steps, never()).updateById(step);
    }

    @Test
    void failTaskDoesNotMoveTerminatingTaskToFailed() {
        TaskMapper tasks = mock(TaskMapper.class);
        WorkflowRuntimeService runtime = new WorkflowRuntimeService(tasks, mock(TaskStepMapper.class),
                mock(FlowNodeMapper.class), mock(ExecutionLogService.class), mock(ApplicationEventPublisher.class));
        Task task = new Task();
        task.setId(5L);
        task.setTaskStatus("TERMINATING");

        runtime.failTask(task, "boom");

        assertEquals("TERMINATING", task.getTaskStatus());
        verify(tasks, never()).updateById(task);
    }

    @Test
    void failTaskStillFailsRunningTask() {
        TaskMapper tasks = mock(TaskMapper.class);
        WorkflowRuntimeService runtime = new WorkflowRuntimeService(tasks, mock(TaskStepMapper.class),
                mock(FlowNodeMapper.class), mock(ExecutionLogService.class), mock(ApplicationEventPublisher.class));
        Task task = new Task();
        task.setId(5L);
        task.setTaskStatus("RUNNING");

        runtime.failTask(task, "boom");

        assertEquals("FAILED", task.getTaskStatus());
        verify(tasks).updateById(task);
    }

    @Test
    void completeSimulationTaskReleasesLeases() {
        TaskMapper tasks = mock(TaskMapper.class);
        VirtualLeaseService leases = mock(VirtualLeaseService.class);
        WorkflowRuntimeService runtime = new WorkflowRuntimeService(tasks, mock(TaskStepMapper.class),
                mock(FlowNodeMapper.class), mock(ExecutionLogService.class), mock(ApplicationEventPublisher.class),
                null, leases);
        Task task = new Task();
        task.setId(5L);
        task.setTaskStatus("RUNNING");
        task.setExecutionKind("SIMULATION");

        runtime.completeTask(task);

        assertEquals("SUCCEEDED", task.getTaskStatus());
        verify(leases).releaseForTask(5L);
    }

    @Test
    void failSimulationTaskReleasesLeases() {
        TaskMapper tasks = mock(TaskMapper.class);
        VirtualLeaseService leases = mock(VirtualLeaseService.class);
        WorkflowRuntimeService runtime = new WorkflowRuntimeService(tasks, mock(TaskStepMapper.class),
                mock(FlowNodeMapper.class), mock(ExecutionLogService.class), mock(ApplicationEventPublisher.class),
                null, leases);
        Task task = new Task();
        task.setId(5L);
        task.setTaskStatus("RUNNING");
        task.setExecutionKind("SIMULATION");

        runtime.failTask(task, "boom");

        assertEquals("FAILED", task.getTaskStatus());
        verify(leases).releaseForTask(5L);
    }

    @Test
    void terminatesDeviceStepThroughDeclaredRunningAndTerminatingTransitions() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        FlowNodeMapper nodes = mock(FlowNodeMapper.class);
        WorkflowRuntimeService runtime = runtime(steps, nodes);
        TaskStep step = step("RUNNING");
        when(steps.selectById(11L)).thenReturn(step);
        when(nodes.selectById(7L)).thenReturn(node(lifecycle("RUNNING", "TERMINATING", "TERMINATING", "TERMINATED")));

        assertDoesNotThrow(() -> runtime.beginTerminationStep(step));
        assertDoesNotThrow(() -> runtime.terminateStep(step, JsonNodeSupport.objectNode()));
        verify(steps, times(4)).updateById(step);
    }

    @Test
    void taskStepMapperSelectByIdForUpdateUsesBaseMapperSelectOneSoAutoResultMapDeserializesJsonb() throws Exception {
        var method = TaskStepMapper.class.getMethod("selectByIdForUpdate", Long.class);
        assertTrue(method.isDefault(), "selectByIdForUpdate must be a default method using BaseMapper.selectOne");
        assertTrue(method.getAnnotation(org.apache.ibatis.annotations.Select.class) == null,
                "Raw @Select bypasses MyBatis-Plus autoResultMap and drops JSONB fields like variable_space");

        TaskStepMapper mapper = mock(TaskStepMapper.class);
        TaskStep expected = step("RUNNING");
        expected.setVariableSpace(JsonNodeSupport.objectNode()
                .put("_executionNo", 2)
                .put("temperature", 42));
        when(mapper.selectByIdForUpdate(11L)).thenCallRealMethod();
        when(mapper.selectOne(any())).thenReturn(expected);

        TaskStep actual = mapper.selectByIdForUpdate(11L);

        assertEquals(expected, actual);
        assertEquals(2, actual.getVariableSpace().path("_executionNo").asInt());
        assertEquals(42, actual.getVariableSpace().path("temperature").asInt());
        verify(mapper).selectOne(any());
    }

    @Test
    void ensureTaskLifecycleEventEnqueuesOnceAndSkipsWhenAlreadyPendingOrAcknowledged() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        WorkflowRuntimeService runtime = runtime(steps, mock(FlowNodeMapper.class));
        TaskStep step = step("RUNNING");
        step.setVariableSpace(JsonNodeSupport.objectNode());
        when(steps.selectByIdForUpdate(11L)).thenReturn(step);

        runtime.ensureTaskLifecycleEvent(step, 5L, "TERMINATING");
        runtime.ensureTaskLifecycleEvent(step, 5L, "TERMINATING");

        assertEquals(1, runtime.pendingWorkflowEvents(step).size());
        assertEquals("TASK_LIFECYCLE_CHANGED", runtime.pendingWorkflowEvents(step).get(0).path("eventType").asText());
        assertEquals("TERMINATING", runtime.pendingWorkflowEvents(step).get(0).path("payload").path("afterState").asText());
        verify(steps, times(1)).selectByIdForUpdate(11L);

        String eventId = runtime.pendingWorkflowEvents(step).get(0).path("eventId").asText();
        ((ObjectNode) step.getVariableSpace()).putObject("_workflowEventReceipts")
                .put(eventId + "::Interface_workflow_in::hash::0", true)
                .put("other-event::Interface_workflow_in::hash::0", true);
        runtime.acknowledgeWorkflowEvent(step, eventId);
        runtime.ensureTaskLifecycleEvent(step, 5L, "TERMINATING");

        assertTrue(runtime.pendingWorkflowEvents(step).isEmpty());
        assertTrue(!step.getVariableSpace().path("_workflowEventReceipts")
                .has(eventId + "::Interface_workflow_in::hash::0"));
        assertTrue(step.getVariableSpace().path("_workflowEventReceipts")
                .path("other-event::Interface_workflow_in::hash::0").asBoolean());
        verify(steps, times(2)).selectByIdForUpdate(11L);
    }

    private WorkflowRuntimeService runtime(TaskStepMapper steps, FlowNodeMapper nodes) {
        return new WorkflowRuntimeService(mock(TaskMapper.class), steps, nodes,
                mock(ExecutionLogService.class), mock(ApplicationEventPublisher.class));
    }

    private TaskStep step(String status) {
        return stepWithId(11L, status);
    }

    private TaskStep stepWithId(Long id, String status) {
        TaskStep step = new TaskStep();
        step.setId(id);
        step.setTaskId(5L);
        step.setFlowNodeId(7L);
        step.setNodeIdRef(1L);
        step.setNodeStatus(status);
        return step;
    }

    private FlowNode node(ObjectNode lifecycle) {
        FlowNode node = new FlowNode();
        node.setId(7L);
        node.setFlowModelId(3L);
        node.setNodeIdRef(1L);
        node.setLifecycle(lifecycle);
        return node;
    }

    private ObjectNode lifecycle(String firstFrom, String firstTo, String secondFrom, String secondTo) {
        ObjectNode lifecycle = JsonNodeSupport.objectNode();
        lifecycle.put("initialStateName", "PENDING");
        lifecycle.putArray("states").add("PENDING").add("RUNNING").add("TERMINATING").add("TERMINATED").add("SUCCEEDED");
        var transitions = lifecycle.putArray("transitions");
        transitions.addObject().put("fromStateName", firstFrom).put("toStateName", firstTo);
        transitions.addObject().put("fromStateName", secondFrom).put("toStateName", secondTo);
        return lifecycle;
    }

    private ArrayNode interfaces() {
        ArrayNode interfaces = JsonNodeSupport.arrayNode();
        addInterface(interfaces, "workflow-in", "IN", "ACTIVE");
        addInterface(interfaces, "state-in", "IN", "CMD_STATE");
        addInterface(interfaces, "workflow-out", "OUT", "ACTIVE");
        return interfaces;
    }

    private void addInterface(ArrayNode interfaces, String name, String direction, String signalName) {
        ObjectNode definition = interfaces.addObject();
        definition.put("name", name);
        definition.put("direction", direction);
        definition.putArray("allowedSignals").add(signalName);
    }
}
