package com.smartlab.management.service.db.workflow;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartlab.global.util.JsonNodeSupport;
import com.smartlab.management.entity.workflow.FlowNode;
import com.smartlab.management.entity.workflow.Task;
import com.smartlab.management.entity.workflow.TaskStep;
import com.smartlab.management.mapper.workflow.FlowNodeMapper;
import com.smartlab.management.mapper.workflow.TaskMapper;
import com.smartlab.management.mapper.workflow.TaskStepMapper;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkflowEventInboxTest {
    @Test
    void storesNewSignalsSeparatelyFromSnapshotsAndDeduplicatesByEventId() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        WorkflowRuntimeService runtime = runtime(steps);
        TaskStep step = step("SUCCEEDED");
        when(steps.selectByIdForUpdate(step.getId())).thenReturn(step);
        ArrayNode snapshot = JsonNodeSupport.arrayNode();
        snapshot.addObject().put("interfaceName", "in").put("signalName", "ACTIVE");
        ObjectNode payload = JsonNodeSupport.objectNode().put("attempt", 1);

        runtime.receiveWorkflowEvent(step, snapshot, "in", "ACTIVE", payload, "event-1");
        runtime.receiveWorkflowEvent(step, snapshot, "in", "ACTIVE", payload, "event-1");
        runtime.receiveWorkflowEvent(step, snapshot, "in", "ACTIVE", payload, "event-2");

        assertEquals(2, runtime.pendingWorkflowEvents(step).size());
        assertEquals("SIGNAL_RECEIVED", runtime.pendingWorkflowEvents(step).get(0).path("eventType").asText());
        assertEquals("event-1", runtime.pendingWorkflowEvents(step).get(0).path("eventId").asText());
        assertEquals("ACTIVE", step.getInterfaceInSnapshot().get(0).path("signalName").asText());
        verify(steps, times(3)).updateById(step);

        runtime.acknowledgeWorkflowEvent(step, "event-1");

        assertEquals(1, runtime.pendingWorkflowEvents(step).size());
        assertEquals("event-2", runtime.pendingWorkflowEvents(step).get(0).path("eventId").asText());
        verify(steps, times(4)).selectByIdForUpdate(step.getId());
    }

    @Test
    void persistsLifecycleTransitionsIntoTheSameExistingJsonbQueue() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        WorkflowRuntimeService runtime = runtime(steps);
        TaskStep step = step("SUCCEEDED");
        step.setFlowNodeId(4L);
        step.setNodeIdRef(8L);
        step.setVariableSpace(JsonNodeSupport.objectNode().put("_executionNo", 1));
        when(steps.selectById(step.getId())).thenReturn(step);
        when(steps.selectByIdForUpdate(step.getId())).thenReturn(step);
        Task task = new Task();
        task.setId(2L);
        ObjectNode lifecycle = JsonNodeSupport.objectNode();
        lifecycle.putArray("states").add("SUCCEEDED").add("RUNNING");
        lifecycle.putArray("transitions").addObject()
                .put("fromStateName", "SUCCEEDED").put("toStateName", "RUNNING");
        FlowNode node = new FlowNode();
        node.setId(4L);
        node.setNodeIdRef(8L);
        node.setLifecycle(lifecycle);

        runtime.transitionNodeLifecycle(task, step, node, "RUNNING");

        assertEquals("RUNNING", step.getNodeStatus());
        assertEquals("NODE_LIFECYCLE_CHANGED", runtime.pendingWorkflowEvents(step).get(0)
                .path("eventType").asText());
        assertEquals("SUCCEEDED", runtime.pendingWorkflowEvents(step).get(0)
                .path("payload").path("beforeState").asText());
        assertEquals("RUNNING", runtime.pendingWorkflowEvents(step).get(0)
                .path("payload").path("afterState").asText());
        verify(steps, times(2)).updateById(step);
    }

    @Test
    void recordsOnlyActualUserVariableChangesWithBeforeAndAfterValues() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        WorkflowRuntimeService runtime = runtime(steps);
        TaskStep step = step("RUNNING");
        step.setVariableSpace(JsonNodeSupport.objectNode().put("ready", false));
        when(steps.selectByIdForUpdate(step.getId())).thenReturn(step);

        runtime.mergeVariableSpace(step, JsonNodeSupport.objectNode().put("ready", true));
        runtime.mergeVariableSpace(step, JsonNodeSupport.objectNode().put("ready", true));

        assertEquals(1, runtime.pendingWorkflowEvents(step).size());
        ObjectNode event = (ObjectNode) runtime.pendingWorkflowEvents(step).get(0);
        assertEquals("VARIABLES_CHANGED", event.path("eventType").asText());
        assertEquals(false, event.path("payload").path("before").path("ready").asBoolean());
        assertEquals(true, event.path("payload").path("after").path("ready").asBoolean());
        assertEquals("ready", event.path("payload").path("changedPaths").get(0).asText());
    }

    @Test
    void recordsSamePortValueAsANewArrivalForEachProducerExecution() {
        TaskStepMapper steps = mock(TaskStepMapper.class);
        WorkflowRuntimeService runtime = runtime(steps);
        TaskStep step = step("RUNNING");
        when(steps.selectByIdForUpdate(step.getId())).thenReturn(step);
        ObjectNode sameValue = JsonNodeSupport.objectNode().put("closed", false);

        runtime.receivePortValueEvent(step, "camera-out", "closed", sameValue.get("closed"), "port-source-1-exec-1");
        runtime.receivePortValueEvent(step, "camera-out", "closed", sameValue.get("closed"), "port-source-1-exec-1");
        runtime.receivePortValueEvent(step, "camera-out", "closed", sameValue.get("closed"), "port-source-1-exec-2");

        assertEquals(2, runtime.pendingWorkflowEvents(step).size());
        ObjectNode event = (ObjectNode) runtime.pendingWorkflowEvents(step).get(0);
        assertEquals("PORT_VALUE_RECEIVED", event.path("eventType").asText());
        assertEquals("camera-out", event.path("payload").path("portName").asText());
        assertEquals("closed", event.path("payload").path("changedPaths").get(0).asText());
        assertEquals(false, event.path("payload").path("after").path("closed").asBoolean());
    }

    private WorkflowRuntimeService runtime(TaskStepMapper steps) {
        return new WorkflowRuntimeService(mock(TaskMapper.class), steps, mock(FlowNodeMapper.class),
                mock(ExecutionLogService.class), mock(ApplicationEventPublisher.class));
    }

    private TaskStep step(String status) {
        TaskStep step = new TaskStep();
        step.setId(10L);
        step.setTaskId(2L);
        step.setNodeStatus(status);
        step.setVariableSpace(JsonNodeSupport.objectNode());
        step.setInterfaceInSnapshot(JsonNodeSupport.arrayNode());
        return step;
    }
}
