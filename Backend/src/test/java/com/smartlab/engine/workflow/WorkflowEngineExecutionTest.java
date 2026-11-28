package com.smartlab.engine.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartlab.engine.constraint.ConstraintExpressionEvaluator;
import com.smartlab.engine.statemachine.StateMachineInterfaceSignalEvent;
import com.smartlab.engine.workflow.action.EmitSignalWorkflowActionExecutor;
import com.smartlab.engine.workflow.action.WorkflowActionContext;
import com.smartlab.engine.workflow.action.WorkflowActionDefinition;
import com.smartlab.engine.workflow.action.WorkflowActionExecutor;
import com.smartlab.engine.workflow.action.WorkflowActionRegistry;
import com.smartlab.engine.workflow.action.WorkflowActionResult;
import com.smartlab.engine.workflow.action.UpdateWorkflowActionExecutor;
import com.smartlab.global.util.JsonNodeSupport;
import com.smartlab.management.dto.workflow.WorkflowDetailResponse;
import com.smartlab.management.entity.workflow.FlowNode;
import com.smartlab.management.entity.workflow.Task;
import com.smartlab.management.entity.workflow.TaskStep;
import com.smartlab.management.service.db.workflow.FlowNodeService;
import com.smartlab.management.service.db.workflow.WorkflowRuntimeService;
import com.smartlab.management.service.db.workflow.WorkflowService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkflowEngineExecutionTest {

    @Test
    void nodeAssignmentResultIsPersistedAndVisibleToTriggersInTheSamePoll() {
        Task task = pollingTask();
        TaskStep step = pollingStep("RUNNING");
        step.setVariableSpace(JsonNodeSupport.objectNode().put("temperature", 2.0));
        ObjectNode output = triggerInterface("branch-out", "OUT", "calculated");
        output.path("bindingTriggers").get(0).path("condition").deepCopy();
        ((ObjectNode) output.path("bindingTriggers").get(0).path("condition"))
                .put("object", "scaled").put("operator", "=").put("threshold", 200.0);
        FlowNode node = pollingNode(List.of(output));
        node.setNodeType("FUNC_NODE");
        node.setCapability(JsonNodeSupport.objectNode()
                .put("functionType", "BRANCH")
                .put("expression", "scaled = temperature * 100"));
        node.setInVariables(JsonNodeSupport.arrayNode()
                .add(JsonNodeSupport.objectNode().put("name", "temperature").put("dataType", "DOUBLE"))
                .add(JsonNodeSupport.objectNode().put("name", "scaled").put("dataType", "DOUBLE")));
        stubPoll(task, step, node);
        when(workflows.compileDefinition(node.getFlowModelId())).thenReturn(new WorkflowDefinitionCompiler.CompiledWorkflow(
                Map.of(), Map.of(), Map.of(), Map.of("candidate", node.getNodeIdRef()), 1L, 2L));
        doAnswer(invocation -> {
            ObjectNode merged = (ObjectNode) step.getVariableSpace().deepCopy();
            JsonNode updates = invocation.getArgument(1);
            ObjectNode before = merged.deepCopy();
            merge(merged, updates);
            ArrayNode changedPaths = JsonNodeSupport.arrayNode();
            ObjectNode beforeChanges = JsonNodeSupport.objectNode();
            ObjectNode afterChanges = JsonNodeSupport.objectNode();
            updates.fieldNames().forEachRemaining(name -> {
                if (name.startsWith("_")) return;
                JsonNode oldVal = before.get(name);
                JsonNode newVal = merged.get(name);
                if (java.util.Objects.equals(oldVal, newVal)) return;
                if (oldVal == null) beforeChanges.putNull(name);
                else beforeChanges.set(name, oldVal.deepCopy());
                afterChanges.set(name, newVal.deepCopy());
                changedPaths.add(name);
            });
            if (!changedPaths.isEmpty()) {
                ObjectNode payload = JsonNodeSupport.objectNode();
                payload.set("before", beforeChanges);
                payload.set("after", afterChanges);
                payload.set("changedPaths", changedPaths);
                merged.withArray("_workflowEvents").addObject()
                        .put("eventId", "var-evt-" + changedPaths.get(0).asText())
                        .put("eventType", "VARIABLES_CHANGED")
                        .set("payload", payload);
            }
            step.setVariableSpace(merged);
            return null;
        }).when(runtime).mergeVariableSpace(eq(step), org.mockito.ArgumentMatchers.any());
        when(runtime.pendingWorkflowEvents(step)).thenAnswer(invocation -> {
            JsonNode events = step.getVariableSpace().path("_workflowEvents");
            if (!events.isArray()) return List.of();
            List<JsonNode> list = new ArrayList<>();
            events.forEach(item -> list.add(item.deepCopy()));
            return list;
        });

        engine.processTask(task);

        assertThat(step.getVariableSpace().path("scaled").asDouble()).isEqualTo(200.0);
        assertThat(executionOrder).containsExactly("calculated");
    }

    @Test
    void lifecycleUpdateBecomesVisibleToEmitTriggerOnFollowingPollOnly() {
        Task task = pollingTask();
        TaskStep step = pollingStep("RUNNING");
        FlowNode node = pollingNode(List.of(
                lifecycleTriggerInterface("workflow-out", "OUT", "SUCCEEDED", "EMIT"),
                triggerInterface("workflow-in", "IN", "UPDATE")));
        step.setInterfaceInSnapshot(WorkflowInterfaceSnapshots.initialize(node.getInterfaces(), "IN"));
        step.setInterfaceOutSnapshot(WorkflowInterfaceSnapshots.initialize(node.getInterfaces(), "OUT"));
        node.setActions(JsonNodeSupport.arrayNode().add("UPDATE").add("EMIT"));
        WorkflowActionRegistry lifecycleRegistry = new WorkflowActionRegistry(List.of(
                mutatingLifecycleExecutor(),
                executor("EMIT", WorkflowActionResult.emitWorkflowSignal("workflow-out", "ACTIVE"))));
        WorkflowEngine lifecycleEngine = new WorkflowEngine(runtime, workflows, flowNodes,
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator(), lifecycleRegistry,
                operations);
        when(runtime.pollableSteps(task.getId())).thenReturn(List.of(step));
        when(runtime.steps(task.getId())).thenReturn(List.of(step));
        when(runtime.stepsForRound(eq(task.getId()), org.mockito.ArgumentMatchers.any())).thenReturn(List.of(step));
        when(runtime.task(task.getId())).thenReturn(task);
        when(flowNodes.getById(step.getFlowNodeId())).thenReturn(node);
        when(operations.resolveMappedVariables(task, step, node)).thenReturn(JsonNodeSupport.objectNode());
        when(workflows.compileDefinition(node.getFlowModelId())).thenReturn(emptyCompiledWorkflow());
        List<JsonNode> queue = new ArrayList<>(List.of(variableChangedEvent("var-ready", "ready", false, true)));
        when(runtime.pendingWorkflowEvents(step)).thenAnswer(invocation -> List.copyOf(queue));
        doAnswer(invocation -> {
            String id = invocation.getArgument(1);
            queue.removeIf(item -> id.equals(item.path("eventId").asText()));
            return null;
        }).when(runtime).acknowledgeWorkflowEvent(eq(step), org.mockito.ArgumentMatchers.anyString());
        doAnswer(invocation -> {
            ObjectNode merged = step.getVariableSpace() == null
                    ? JsonNodeSupport.objectNode() : (ObjectNode) step.getVariableSpace().deepCopy();
            merge(merged, invocation.getArgument(1));
            step.setVariableSpace(merged);
            return null;
        }).when(runtime).mergeVariableSpace(eq(step), org.mockito.ArgumentMatchers.any());

        lifecycleEngine.processTask(task);
        assertThat(executionOrder).containsExactly("UPDATE");

        queue.add(lifecycleEvent("life-succeeded", "RUNNING", "SUCCEEDED"));
        lifecycleEngine.processTask(task);
        assertThat(executionOrder).containsExactly("UPDATE", "EMIT");
        assertThat(step.getVariableSpace().path("_triggerStates")
                .path(WorkflowTriggerState.TERMINAL_OBSERVED_KEY).asBoolean()).isTrue();
    }

    @Test
    void sameInterfaceLaterTriggerSeesLifecycleUpdateOnFollowingPollOnly() {
        Task task = pollingTask();
        TaskStep step = pollingStep("RUNNING");
        ObjectNode output = JsonNodeSupport.objectNode();
        output.put("name", "workflow-out");
        output.put("direction", "OUT");
        output.put("interfaceType", "WORKFLOW");
        output.putArray("allowedSignals").add("ACTIVE");
        ArrayNode triggers = output.putArray("bindingTriggers");
        ObjectNode update = triggers.addObject();
        update.putObject("condition").put("object", "nodeLifecycleState")
                .put("operator", "=").put("threshold", "RUNNING");
        update.putObject("action").put("actionName", "UPDATE").putObject("payload")
                .put("updateType", "NODE_LIFECYCLE").put("targetName", "SUCCEEDED");
        ObjectNode emit = triggers.addObject();
        emit.putObject("condition").put("object", "nodeLifecycleState")
                .put("operator", "=").put("threshold", "SUCCEEDED");
        emit.putObject("action").put("actionName", "EMIT").putObject("payload")
                .put("targetInterfaceName", "workflow-out").put("signalName", "ACTIVE");
        FlowNode node = pollingNode(List.of(output));
        step.setInterfaceOutSnapshot(WorkflowInterfaceSnapshots.initialize(node.getInterfaces(), "OUT"));
        node.setActions(JsonNodeSupport.arrayNode().add("UPDATE").add("EMIT"));
        WorkflowActionRegistry lifecycleRegistry = new WorkflowActionRegistry(List.of(
                mutatingLifecycleExecutor(),
                executor("EMIT", WorkflowActionResult.emitWorkflowSignal("workflow-out", "ACTIVE"))));
        WorkflowEngine lifecycleEngine = new WorkflowEngine(runtime, workflows, flowNodes,
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator(), lifecycleRegistry,
                operations);
        when(runtime.pollableSteps(task.getId())).thenReturn(List.of(step));
        when(runtime.steps(task.getId())).thenReturn(List.of(step));
        when(runtime.stepsForRound(eq(task.getId()), org.mockito.ArgumentMatchers.any())).thenReturn(List.of(step));
        when(runtime.task(task.getId())).thenReturn(task);
        when(flowNodes.getById(step.getFlowNodeId())).thenReturn(node);
        when(operations.resolveMappedVariables(task, step, node)).thenReturn(JsonNodeSupport.objectNode());
        when(workflows.compileDefinition(node.getFlowModelId())).thenReturn(emptyCompiledWorkflow());
        List<JsonNode> queue = new ArrayList<>(List.of(lifecycleEvent("life-running", "PENDING", "RUNNING")));
        when(runtime.pendingWorkflowEvents(step)).thenAnswer(invocation -> List.copyOf(queue));
        doAnswer(invocation -> {
            String id = invocation.getArgument(1);
            queue.removeIf(item -> id.equals(item.path("eventId").asText()));
            return null;
        }).when(runtime).acknowledgeWorkflowEvent(eq(step), org.mockito.ArgumentMatchers.anyString());
        doAnswer(invocation -> {
            ObjectNode merged = step.getVariableSpace() == null
                    ? JsonNodeSupport.objectNode() : (ObjectNode) step.getVariableSpace().deepCopy();
            merge(merged, invocation.getArgument(1));
            step.setVariableSpace(merged);
            return null;
        }).when(runtime).mergeVariableSpace(eq(step), org.mockito.ArgumentMatchers.any());

        lifecycleEngine.processTask(task);
        assertThat(executionOrder).containsExactly("UPDATE");
        assertThat(step.getNodeStatus()).isEqualTo("SUCCEEDED");

        queue.add(lifecycleEvent("life-succeeded", "RUNNING", "SUCCEEDED"));
        lifecycleEngine.processTask(task);
        assertThat(executionOrder).containsExactly("UPDATE", "EMIT");
        com.fasterxml.jackson.databind.JsonNode states = step.getVariableSpace().path("_triggerStates");
        assertThat(states.path(WorkflowTriggerState.indexKey("workflow-out", 0)).asBoolean()).isTrue();
        assertThat(states.path(WorkflowTriggerState.indexKey("workflow-out", 1)).asBoolean()).isTrue();
    }

    @Test
    void triggerActionsArrayRunsInOrderOnTheSameRisingEdge() {
        Task task = pollingTask();
        TaskStep step = pollingStep("RUNNING");
        ObjectNode output = triggerInterface("workflow-out", "OUT", "unused");
        ObjectNode trigger = (ObjectNode) output.path("bindingTriggers").get(0);
        ArrayNode actions = trigger.putArray("actions");
        ObjectNode first = actions.addObject();
        first.put("actionName", "UPDATE");
        first.putObject("payload").put("updateType", "INTERNAL_VARIABLE")
                .put("targetName", "ready").put("value", true).put("trace", "first");
        ObjectNode second = actions.addObject();
        second.put("actionName", "UPDATE");
        second.putObject("payload").put("updateType", "INTERNAL_VARIABLE")
                .put("targetName", "ready").put("value", true).put("trace", "second");
        FlowNode node = pollingNode(List.of(output));
        node.setActions(JsonNodeSupport.arrayNode().add("UPDATE").add("EMIT"));
        stubPoll(task, step, node);
        when(runtime.pendingWorkflowEvents(step)).thenReturn(
                List.of(variableChangedEvent("var-ready", "ready", false, true)), List.of());
        when(workflows.compileDefinition(node.getFlowModelId())).thenReturn(emptyCompiledWorkflow());

        engine.processTask(task);

        assertThat(executionOrder).containsExactly("first", "second");
    }

    @Test
    void terminatingTaskKeepsPollingAndAsksRuntimeToSettle() {
        Task task = pollingTask();
        task.setTaskStatus("TERMINATING");
        TaskStep step = pollingStep("PENDING");
        FlowNode node = pollingNode(List.of(triggerInterface("workflow-in", "IN", "pending")));
        stubPoll(task, step, node);
        when(workflows.compileDefinition(node.getFlowModelId())).thenReturn(emptyCompiledWorkflow());

        engine.processTask(task);

        verify(runtime).completeTerminationIfSettled(9L);
        verify(runtime, never()).failTask(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void nodeFailedDuringTerminatingDoesNotFailTheTask() {
        Task task = pollingTask();
        task.setTaskStatus("TERMINATING");
        TaskStep step = pollingStep("FAILED");
        FlowNode node = pollingNode(List.of());
        stubPoll(task, step, node);
        when(workflows.compileDefinition(node.getFlowModelId())).thenReturn(emptyCompiledWorkflow());

        engine.processTask(task);

        verify(runtime, never()).failTask(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString());
        verify(runtime).completeTerminationIfSettled(9L);
    }

    @Test
    void nodeFailedWhileTaskRunningFailsTheTask() {
        Task task = pollingTask();
        TaskStep step = pollingStep("FAILED");
        FlowNode node = pollingNode(List.of());
        stubPoll(task, step, node);
        when(workflows.compileDefinition(node.getFlowModelId())).thenReturn(emptyCompiledWorkflow());

        engine.processTask(task);

        verify(runtime).failTask(task, "节点失败: 2");
    }

    @Test
    void consecutiveUpdatesUseLatestVariableSpaceWhileConditionsRemainFrozen() {
        Task task = pollingTask();
        TaskStep step = pollingStep("RUNNING");
        step.setVariableSpace(JsonNodeSupport.objectNode().put("aggregateCount", 0));
        ObjectNode firstInput = incrementTriggerInterface("aggregate-in-1");
        ObjectNode secondInput = incrementTriggerInterface("aggregate-in-2");
        FlowNode node = pollingNode(List.of(firstInput, secondInput));
        node.setNodeType("FUNC_NODE");
        node.setCapability(JsonNodeSupport.objectNode().put("functionType", "AGGREGATE"));
        node.setInVariables(JsonNodeSupport.arrayNode()
                .add(JsonNodeSupport.objectNode().put("name", "aggregateCount").put("dataType", "INTEGER")));
        step.setInterfaceInSnapshot(JsonNodeSupport.arrayNode()
                .add(JsonNodeSupport.objectNode().put("interfaceName", "aggregate-in-1").put("signalName", "ACTIVE"))
                .add(JsonNodeSupport.objectNode().put("interfaceName", "aggregate-in-2").put("signalName", "ACTIVE")));
        WorkflowActionRegistry latestValueRegistry = new WorkflowActionRegistry(List.of(
                new UpdateWorkflowActionExecutor(new ConstraintExpressionEvaluator(),
                        new WorkflowExpressionHistoryResolver(workflows, flowNodes, runtime, operations,
                                mock(com.smartlab.engine.observation.ObservableSnapshotReader.class),
                                new ConstraintExpressionEvaluator())),
                executor("EMIT", WorkflowActionResult.continueExecution())));
        WorkflowEngine latestValueEngine = new WorkflowEngine(runtime, workflows, flowNodes,
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator(), latestValueRegistry,
                operations);
        stubPoll(task, step, node);
        when(runtime.pendingWorkflowEvents(step)).thenReturn(List.of(
                workflowEvent("evt-1", "aggregate-in-1", "ACTIVE", null),
                workflowEvent("evt-2", "aggregate-in-2", "ACTIVE", null)));
        when(workflows.compileDefinition(node.getFlowModelId())).thenReturn(emptyCompiledWorkflow());
        doAnswer(invocation -> {
            ObjectNode merged = (ObjectNode) step.getVariableSpace().deepCopy();
            merge(merged, invocation.getArgument(1));
            step.setVariableSpace(merged);
            return null;
        }).when(runtime).mergeVariableSpace(eq(step), org.mockito.ArgumentMatchers.any());

        latestValueEngine.processTask(task);

        verify(runtime, never()).failStep(eq(step), org.mockito.ArgumentMatchers.anyString());
        assertThat(step.getVariableSpace().path("aggregateCount").asInt()).isEqualTo(2);
    }

    @Test
    void terminalPollEvaluatesOutputTriggersButNotInputTriggers() {
        Task task = pollingTask();
        TaskStep step = pollingStep("SUCCEEDED");
        FlowNode node = pollingNode(List.of(
                lifecycleTriggerInterface("workflow-out", "OUT", "SUCCEEDED", "EMIT"),
                triggerInterface("workflow-in", "IN", "input-cleanup")));
        node.setActions(JsonNodeSupport.arrayNode().add("UPDATE").add("EMIT"));
        WorkflowActionRegistry terminalRegistry = new WorkflowActionRegistry(List.of(
                executor("UPDATE", WorkflowActionResult.continueExecution()),
                executor("EMIT", WorkflowActionResult.emitWorkflowSignal("workflow-out", "ACTIVE"))));
        WorkflowEngine terminalEngine = new WorkflowEngine(runtime, workflows, flowNodes,
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator(), terminalRegistry,
                operations);
        stubPoll(task, step, node);
        stubPendingEvents(step, lifecycleEvent("life-succeeded", "RUNNING", "SUCCEEDED"));
        when(workflows.compileDefinition(node.getFlowModelId())).thenReturn(emptyCompiledWorkflow());

        terminalEngine.processTask(task);

        assertThat(executionOrder).containsExactly("EMIT");
    }

    @Test
    void durableLifecycleEventEvaluatesItsAfterStateWithoutSnapshotPolling() {
        Task task = pollingTask();
        TaskStep step = pollingStep("SUCCEEDED");
        ObjectNode output = triggerInterface("workflow-out", "OUT", "lifecycle-event");
        ((ObjectNode) output.path("bindingTriggers").get(0).path("condition"))
                .put("object", "nodeLifecycleState").put("threshold", "SUCCEEDED");
        FlowNode node = pollingNode(List.of(output));
        node.setActions(JsonNodeSupport.arrayNode().add("UPDATE"));
        WorkflowEngine lifecycleEngine = new WorkflowEngine(runtime, workflows, flowNodes,
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator(), registry,
                operations);
        stubPoll(task, step, node);
        ObjectNode lifecycleEvent = JsonNodeSupport.objectNode().put("eventId", "life-1")
                .put("eventType", "NODE_LIFECYCLE_CHANGED");
        lifecycleEvent.set("payload", JsonNodeSupport.objectNode()
                .put("beforeState", "RUNNING").put("afterState", "SUCCEEDED"));
        stubPendingEvents(step, lifecycleEvent);
        when(workflows.compileDefinition(node.getFlowModelId())).thenReturn(emptyCompiledWorkflow());
        doAnswer(invocation -> {
            ObjectNode merged = step.getVariableSpace() == null
                    ? JsonNodeSupport.objectNode() : (ObjectNode) step.getVariableSpace().deepCopy();
            merge(merged, invocation.getArgument(1));
            step.setVariableSpace(merged);
            return null;
        }).when(runtime).mergeVariableSpace(eq(step), org.mockito.ArgumentMatchers.any());

        lifecycleEngine.processTask(task);

        assertThat(executionOrder).containsExactly("lifecycle-event");
        verify(runtime).acknowledgeWorkflowEvent(step, "life-1");
    }

    @Test
    void durableVariableEventEvaluatesOnlyTriggersDependingOnChangedValues() {
        Task task = pollingTask();
        TaskStep step = pollingStep("RUNNING");
        step.setVariableSpace(JsonNodeSupport.objectNode().put("ready", true));
        ObjectNode output = triggerInterface("workflow-out", "OUT", "variable-rise");
        ((ObjectNode) output.path("bindingTriggers").get(0).path("condition"))
                .put("object", "ready").put("threshold", true);
        FlowNode node = pollingNode(List.of(output));
        node.setActions(JsonNodeSupport.arrayNode().add("UPDATE"));
        stubPoll(task, step, node);
        ObjectNode variableEvent = JsonNodeSupport.objectNode().put("eventId", "var-1")
                .put("eventType", "VARIABLES_CHANGED");
        ObjectNode variablePayload = JsonNodeSupport.objectNode();
        variablePayload.set("before", JsonNodeSupport.objectNode().put("ready", false));
        variablePayload.set("after", JsonNodeSupport.objectNode().put("ready", true));
        variablePayload.set("changedPaths", JsonNodeSupport.arrayNode().add("ready"));
        variableEvent.set("payload", variablePayload);
        when(runtime.pendingWorkflowEvents(step)).thenReturn(List.of(variableEvent), List.of());
        when(workflows.compileDefinition(node.getFlowModelId())).thenReturn(emptyCompiledWorkflow());
        doAnswer(invocation -> {
            ObjectNode merged = (ObjectNode) step.getVariableSpace().deepCopy();
            merge(merged, invocation.getArgument(1));
            step.setVariableSpace(merged);
            return null;
        }).when(runtime).mergeVariableSpace(eq(step), org.mockito.ArgumentMatchers.any());

        engine.processTask(task);

        assertThat(executionOrder).containsExactly("variable-rise");
        verify(runtime).acknowledgeWorkflowEvent(step, "var-1");
    }

    @Test
    void sameValuePortArrivalStillEvaluatesDependentTrigger() {
        Task task = pollingTask();
        TaskStep step = pollingStep("RUNNING");
        step.setVariableSpace(JsonNodeSupport.objectNode().put("closed", false));
        ObjectNode output = triggerInterface("workflow-out", "OUT", "same-port-value");
        ((ObjectNode) output.path("bindingTriggers").get(0).path("condition"))
                .put("object", "closed").put("threshold", false);
        FlowNode node = pollingNode(List.of(output));
        node.setActions(JsonNodeSupport.arrayNode().add("UPDATE"));
        stubPoll(task, step, node);
        ObjectNode portEvent = JsonNodeSupport.objectNode().put("eventId", "port-source-1-exec-2")
                .put("eventType", "PORT_VALUE_RECEIVED");
        ObjectNode portPayload = JsonNodeSupport.objectNode().put("portName", "camera-out");
        portPayload.set("after", JsonNodeSupport.objectNode().put("closed", false));
        portPayload.set("changedPaths", JsonNodeSupport.arrayNode().add("closed"));
        portEvent.set("payload", portPayload);
        when(runtime.pendingWorkflowEvents(step)).thenReturn(List.of(portEvent), List.of());
        when(workflows.compileDefinition(node.getFlowModelId())).thenReturn(emptyCompiledWorkflow());
        doAnswer(invocation -> {
            ObjectNode merged = (ObjectNode) step.getVariableSpace().deepCopy();
            merge(merged, invocation.getArgument(1));
            step.setVariableSpace(merged);
            return null;
        }).when(runtime).mergeVariableSpace(eq(step), org.mockito.ArgumentMatchers.any());

        engine.processTask(task);

        assertThat(executionOrder).containsExactly("same-port-value");
        verify(runtime).acknowledgeWorkflowEvent(step, "port-source-1-exec-2");
    }

    @Test
    void stateMachineEventPersistsInputWithoutExecutingTriggerActions() {
        Task task = pollingTask();
        TaskStep step = pollingStep("RUNNING");
        FlowNode node = pollingNode(List.of(deviceStateInputInterface()));
        node.setDeviceModelId(21L);
        step.setInterfaceInSnapshot(WorkflowInterfaceSnapshots.initialize(node.getInterfaces(), "IN"));
        WorkflowDetailResponse definition = new WorkflowDetailResponse();
        ObjectNode connection = JsonNodeSupport.objectNode().put("connectionType", "DEVICE_TO_NODE");
        connection.set("source", JsonNodeSupport.objectNode()
                .put("deviceModelId", 21L).put("interfaceName", "Interface_state_out"));
        connection.set("target", JsonNodeSupport.objectNode()
                .put("nodeName", "device").put("interfaceName", "state-in"));
        definition.setInterfaceConnections(JsonNodeSupport.arrayNode().add(connection));
        ObjectNode signal = JsonNodeSupport.objectNode().put("signalName", "CMD_STATE");
        signal.set("payload", JsonNodeSupport.objectNode()
                .put("deviceModelId", 21L).put("deviceInstanceId", 99L).put("messageId", "m-1")
                .put("stateName", "RUNNING").put("timestamp", 1L));
        StateMachineInterfaceSignalEvent event = new StateMachineInterfaceSignalEvent(
                99L, "Interface_state_out", "STATE", signal,
                Map.of("messageId", "m-1"));
        when(runtime.step(step.getId())).thenReturn(step);
        when(runtime.task(task.getId())).thenReturn(task);
        when(runtime.runningDeviceSteps()).thenReturn(List.of(step));
        when(flowNodes.getById(step.getFlowNodeId())).thenReturn(node);
        when(operations.resolveDeviceInstance(task, step, node)).thenReturn(99L);
        when(operations.ensureMessageId(step, 99L, "")).thenReturn("m-1");
        when(runtime.pendingWorkflowEvents(step)).thenReturn(List.of(workflowEvent(
                "m-1:CMD_STATE:1", "state-in", "CMD_STATE",
                JsonNodeSupport.objectNode().put("stateName", "RUNNING"))));
        when(workflows.getDefinition(node.getFlowModelId())).thenReturn(definition);
        when(workflows.compileDefinition(node.getFlowModelId())).thenReturn(new WorkflowDefinitionCompiler.CompiledWorkflow(
                Map.of(), Map.of(), Map.of(), Map.of("device", node.getNodeIdRef()), 1L, 2L));
        doAnswer(invocation -> {
            step.setInterfaceInSnapshot(invocation.getArgument(1));
            return null;
        }).when(runtime).receiveWorkflowEvent(eq(step), org.mockito.ArgumentMatchers.any(),
                eq("state-in"), eq("CMD_STATE"), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());

        engine.handleStateMachineSignal(event);

        ArgumentCaptor<com.fasterxml.jackson.databind.JsonNode> snapshot =
                ArgumentCaptor.forClass(com.fasterxml.jackson.databind.JsonNode.class);
        verify(runtime).receiveWorkflowEvent(eq(step), snapshot.capture(), eq("state-in"),
                eq("CMD_STATE"), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        assertThat(snapshot.getValue().isArray()).isTrue();
        assertThat(WorkflowInterfaceSnapshots.find(snapshot.getValue(), "state-in")
                .path("signalName").asText()).isEqualTo("CMD_STATE");
        assertThat(WorkflowInterfaceSnapshots.find(snapshot.getValue(), "state-in")
                .path("payload").path("stateName").asText()).isEqualTo("RUNNING");
        assertThat(executionOrder).isEmpty();
        verify(runtime, never()).failStep(eq(step), org.mockito.ArgumentMatchers.anyString());

        when(runtime.pollableSteps(task.getId())).thenReturn(List.of(step));
        when(runtime.steps(task.getId())).thenReturn(List.of(step));
        when(operations.resolveMappedVariables(task, step, node)).thenReturn(JsonNodeSupport.objectNode());
        engine.processTask(task);

        assertThat(executionOrder).containsExactly("UPDATE");
    }

    @Test
    void stateEmitWritesOutSnapshotBeforeNotifyingConnection() {
        Task task = pollingTask();
        TaskStep step = pollingStep("RUNNING");
        ObjectNode stateOut = JsonNodeSupport.objectNode();
        stateOut.put("name", "Interface_state_out");
        stateOut.put("direction", "OUT");
        stateOut.put("interfaceType", "STATE");
        stateOut.putArray("allowedSignals").add("WF_EXECUTE_START");
        ObjectNode trigger = stateOut.putArray("bindingTriggers").addObject();
        trigger.putObject("condition").put("object", "nodeLifecycleState")
                .put("operator", "=").put("threshold", "RUNNING");
        trigger.putObject("action").put("actionName", "EMIT").putObject("payload")
                .put("targetInterfaceName", "Interface_state_out").put("signalName", "WF_EXECUTE_START");
        FlowNode node = pollingNode(List.of(stateOut));
        node.setCapability(JsonNodeSupport.objectNode().put("capabilityName", "HEAT")
                .set("capabilityParameters", JsonNodeSupport.objectNode().put("temperature", 80)));
        node.setActions(JsonNodeSupport.arrayNode().add("EMIT"));
        step.setInterfaceOutSnapshot(WorkflowInterfaceSnapshots.initialize(node.getInterfaces(), "OUT"));
        WorkflowEngine emitEngine = new WorkflowEngine(runtime, workflows, flowNodes,
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator(),
                new WorkflowActionRegistry(List.of(
                        new EmitSignalWorkflowActionExecutor(),
                        new UpdateWorkflowActionExecutor(new ConstraintExpressionEvaluator(),
                                new WorkflowExpressionHistoryResolver(workflows, flowNodes, runtime, operations,
                                        mock(com.smartlab.engine.observation.ObservableSnapshotReader.class),
                                        new ConstraintExpressionEvaluator())))),
                operations);
        stubPoll(task, step, node);
        stubPendingEvents(step, lifecycleEvent("life-running", "PENDING", "RUNNING"));
        when(operations.resolveDeviceInstance(task, step, node)).thenReturn(99L);
        when(operations.ensureMessageId(step, 99L, "HEAT")).thenReturn("m-1");
        when(operations.dispatchDeviceSignal(eq(task), eq(step), eq(node), eq(99L), eq("m-1"),
                eq("Interface_state_out"), eq("WF_EXECUTE_START"), org.mockito.ArgumentMatchers.any()))
                .thenAnswer(invocation -> {
                    assertThat(WorkflowInterfaceSnapshots.find(step.getInterfaceOutSnapshot(), "Interface_state_out")
                            .path("signalName").asText()).isEqualTo("WF_EXECUTE_START");
                    return WorkflowExecutionOperations.DeviceDispatchResult.ACCEPTED;
                });
        doAnswer(invocation -> {
            step.setInterfaceOutSnapshot(invocation.getArgument(1));
            return null;
        }).when(runtime).updateOutputSnapshot(eq(step), org.mockito.ArgumentMatchers.any());

        emitEngine.processTask(task);

        verify(operations).dispatchDeviceSignal(eq(task), eq(step), eq(node), eq(99L), eq("m-1"),
                eq("Interface_state_out"), eq("WF_EXECUTE_START"), org.mockito.ArgumentMatchers.any());
        assertThat(WorkflowInterfaceSnapshots.find(step.getInterfaceOutSnapshot(), "Interface_state_out")
                .path("signalName").asText()).isEqualTo("WF_EXECUTE_START");
        assertThat(WorkflowInterfaceSnapshots.find(step.getInterfaceOutSnapshot(), "Interface_state_out")
                .path("payload").path("messageId").asText()).isEqualTo("m-1");
        assertThat(WorkflowInterfaceSnapshots.find(step.getInterfaceOutSnapshot(), "Interface_state_out")
                .path("payload").path("capabilityName").asText()).isEqualTo("HEAT");
    }

    @Test
    void deviceBusyDoesNotLogEmissionOrMarkRoundDirtyAndLogsOnceWhenAccepted() {
        Task task = pollingTask();
        TaskStep step = pollingStep("RUNNING");
        ObjectNode stateOut = JsonNodeSupport.objectNode();
        stateOut.put("name", "Interface_state_out");
        stateOut.put("direction", "OUT");
        stateOut.put("interfaceType", "STATE");
        stateOut.putArray("allowedSignals").add("WF_EXECUTE_START");
        ObjectNode trigger = stateOut.putArray("bindingTriggers").addObject();
        trigger.putObject("condition").put("object", "nodeLifecycleState")
                .put("operator", "=").put("threshold", "RUNNING");
        trigger.putObject("action").put("actionName", "EMIT").putObject("payload")
                .put("targetInterfaceName", "Interface_state_out").put("signalName", "WF_EXECUTE_START");
        FlowNode node = pollingNode(List.of(stateOut));
        node.setCapability(JsonNodeSupport.objectNode().put("capabilityName", "HEAT")
                .set("capabilityParameters", JsonNodeSupport.objectNode().put("temperature", 80)));
        node.setActions(JsonNodeSupport.arrayNode().add("EMIT"));
        step.setInterfaceOutSnapshot(WorkflowInterfaceSnapshots.initialize(node.getInterfaces(), "OUT"));
        ObjectNode lifecycleEvent = JsonNodeSupport.objectNode()
                .put("eventId", "evt-running")
                .put("eventType", "NODE_LIFECYCLE_CHANGED");
        lifecycleEvent.putObject("payload").put("beforeState", "PENDING").put("afterState", "RUNNING");
        step.setVariableSpace(JsonNodeSupport.objectNode());
        WorkflowEngine emitEngine = new WorkflowEngine(runtime, workflows, flowNodes,
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator(),
                new WorkflowActionRegistry(List.of(
                        new EmitSignalWorkflowActionExecutor(),
                        new UpdateWorkflowActionExecutor(new ConstraintExpressionEvaluator(),
                                new WorkflowExpressionHistoryResolver(workflows, flowNodes, runtime, operations,
                                        mock(com.smartlab.engine.observation.ObservableSnapshotReader.class),
                                        new ConstraintExpressionEvaluator())))),
                operations);
        stubPoll(task, step, node);
        when(runtime.pendingWorkflowEvents(step)).thenReturn(
                List.of(lifecycleEvent),
                List.of(lifecycleEvent),
                List.of(lifecycleEvent),
                List.of());
        when(operations.resolveDeviceInstance(task, step, node)).thenReturn(99L);
        when(operations.ensureMessageId(step, 99L, "HEAT")).thenReturn("m-1");
        when(operations.dispatchDeviceSignal(eq(task), eq(step), eq(node), eq(99L), eq("m-1"),
                eq("Interface_state_out"), eq("WF_EXECUTE_START"), org.mockito.ArgumentMatchers.any()))
                .thenReturn(WorkflowExecutionOperations.DeviceDispatchResult.DEVICE_BUSY,
                        WorkflowExecutionOperations.DeviceDispatchResult.DEVICE_BUSY,
                        WorkflowExecutionOperations.DeviceDispatchResult.ACCEPTED);
        doAnswer(invocation -> {
            step.setInterfaceOutSnapshot(invocation.getArgument(1));
            return null;
        }).when(runtime).updateOutputSnapshot(eq(step), org.mockito.ArgumentMatchers.any());

        assertThat(emitEngine.processTask(task)).isFalse();
        assertThat(emitEngine.processTask(task)).isFalse();
        verify(runtime, never()).appendStepLog(eq(task), eq(step), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString());
        verify(runtime, never()).acknowledgeWorkflowEvent(eq(step), eq("evt-running"));
        verify(runtime, org.mockito.Mockito.times(1)).updateOutputSnapshot(eq(step), org.mockito.ArgumentMatchers.any());

        assertThat(emitEngine.processTask(task)).isTrue();
        verify(runtime, org.mockito.Mockito.times(1)).appendStepLog(eq(task), eq(step), eq("INFO"),
                org.mockito.ArgumentMatchers.contains("WF_EXECUTE_START"));
        verify(runtime, org.mockito.Mockito.times(1)).acknowledgeWorkflowEvent(eq(step), eq("evt-running"));
    }

    @Test
    void evaluatesEachTriggerAgainstItsOwnInterfaceCurrentValue() {
        Task task = pollingTask();
        TaskStep step = pollingStep("RUNNING");
        FlowNode node = pollingNode(List.of(
                signalTriggerInterface("workflow-in", "ACTIVE", "workflow-action"),
                signalTriggerInterface("state-in", "CMD_STATE", "state-action")));
        ArrayNode input = WorkflowInterfaceSnapshots.initialize(node.getInterfaces(), "IN");
        input = WorkflowInterfaceSnapshots.withSignal(
                input, node.getInterfaces(), "IN", "workflow-in", "ACTIVE", null);
        input = WorkflowInterfaceSnapshots.withSignal(
                input, node.getInterfaces(), "IN", "state-in", "CMD_STATE",
                JsonNodeSupport.objectNode().put("stateName", "COMPLETED"));
        step.setInterfaceInSnapshot(input);
        stubPoll(task, step, node);
        when(runtime.pendingWorkflowEvents(step)).thenReturn(List.of(
                workflowEvent("evt-workflow", "workflow-in", "ACTIVE", null),
                workflowEvent("evt-state", "state-in", "CMD_STATE",
                        JsonNodeSupport.objectNode().put("stateName", "COMPLETED"))));

        engine.processTask(task);

        assertThat(executionOrder).containsExactly("workflow-action", "state-action");
    }

    @Test
    void onlyANewActiveEventReentersASucceededNode() {
        Task task = pollingTask();
        TaskStep step = pollingStep("SUCCEEDED");
        step.setVariableSpace(JsonNodeSupport.objectNode().put("_executionNo", 1)
                .set("_triggerStates", JsonNodeSupport.objectNode()
                        .put(WorkflowTriggerState.TERMINAL_OBSERVED_KEY, true)));
        FlowNode node = pollingNode(List.of(reentryInputInterface()));
        ObjectNode lifecycle = JsonNodeSupport.objectNode();
        lifecycle.putArray("states").add("PENDING").add("RUNNING").add("SUCCEEDED");
        lifecycle.putArray("transitions").addObject()
                .put("fromStateName", "SUCCEEDED").put("toStateName", "RUNNING");
        node.setLifecycle(lifecycle);
        WorkflowActionExecutor lifecycleUpdater = new WorkflowActionExecutor() {
            @Override public String actionName() { return "UPDATE"; }
            @Override public WorkflowActionResult execute(WorkflowActionDefinition action,
                                                          WorkflowActionContext context) {
                operations.transitionNodeLifecycle(task, step, node,
                        action.payload().path("targetName").asText());
                return WorkflowActionResult.continueExecution();
            }
        };
        WorkflowEngine reentryEngine = new WorkflowEngine(runtime, workflows, flowNodes,
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator(),
                new WorkflowActionRegistry(List.of(lifecycleUpdater,
                        executor("EMIT", WorkflowActionResult.continueExecution()))), operations);
        stubPoll(task, step, node);
        when(runtime.pendingWorkflowEvents(step)).thenReturn(List.of(
                workflowEvent("active-1", "workflow-in", "ACTIVE", null)));
        doAnswer(invocation -> {
            step.setNodeStatus("RUNNING");
            return null;
        }).when(operations).transitionNodeLifecycle(eq(task), eq(step), eq(node), eq("RUNNING"));

        reentryEngine.processTask(task);

        assertThat(step.getNodeStatus()).isEqualTo("RUNNING");
        verify(operations).transitionNodeLifecycle(eq(task), eq(step), eq(node), eq("RUNNING"));
    }

    @Test
    void oldActiveSnapshotDoesNotReenterASettledSucceededNode() {
        Task task = pollingTask();
        TaskStep step = pollingStep("SUCCEEDED");
        step.setVariableSpace(JsonNodeSupport.objectNode().put("_executionNo", 1)
                .set("_triggerStates", JsonNodeSupport.objectNode()
                        .put(WorkflowTriggerState.TERMINAL_OBSERVED_KEY, true)));
        FlowNode node = pollingNode(List.of(reentryInputInterface()));
        step.setInterfaceInSnapshot(JsonNodeSupport.arrayNode().add(JsonNodeSupport.objectNode()
                .put("interfaceName", "workflow-in").put("signalName", "ACTIVE")));
        stubPoll(task, step, node);
        when(runtime.pendingWorkflowEvents(step)).thenReturn(List.of());

        engine.processTask(task);

        assertThat(step.getNodeStatus()).isEqualTo("SUCCEEDED");
        verify(operations, never()).transitionNodeLifecycle(eq(task), eq(step), eq(node), eq("RUNNING"));
    }

    @Test
    void emittedWorkflowSignalUpdatesCanonicalSourceAndTargetInterfaceSlots() {
        Task task = pollingTask();
        TaskStep sourceStep = pollingStep("RUNNING");
        FlowNode sourceNode = pollingNode(List.of(
                lifecycleTriggerInterface("Interface_workflow_out", "OUT", "RUNNING", "EMIT")));
        sourceStep.setInterfaceOutSnapshot(WorkflowInterfaceSnapshots.initialize(sourceNode.getInterfaces(), "OUT"));
        FlowNode targetNode = pollingNode(List.of(
                signalTriggerInterface("Interface_workflow_in", "ACTIVE", "target")));
        targetNode.setId(8L);
        targetNode.setNodeIdRef(3L);
        TaskStep targetStep = pollingStep("PENDING");
        targetStep.setId(13L);
        targetStep.setFlowNodeId(8L);
        targetStep.setNodeIdRef(3L);
        targetStep.setInterfaceInSnapshot(WorkflowInterfaceSnapshots.initialize(targetNode.getInterfaces(), "IN"));
        WorkflowDefinitionCompiler.Connection connection = new WorkflowDefinitionCompiler.Connection(
                2L, "Interface_workflow_out", 3L, "Interface_workflow_in");
        WorkflowDefinitionCompiler.CompiledWorkflow compiled = new WorkflowDefinitionCompiler.CompiledWorkflow(
                Map.of(), Map.of(2L, List.of(connection)), Map.of(3L, List.of(connection)),
                Map.of("source", 2L, "target", 3L), 2L, 3L);
        stubPoll(task, sourceStep, sourceNode);
        stubPendingEvents(sourceStep, lifecycleEvent("life-running", "PENDING", "RUNNING"));
        when(workflows.compileDefinition(3L)).thenReturn(compiled);
        when(workflows.nodes(3L)).thenReturn(List.of(sourceNode, targetNode));
        when(runtime.createStep(eq(task), eq(targetNode), eq(null), eq(0),
                org.mockito.ArgumentMatchers.any())).thenReturn(targetStep);
        doAnswer(invocation -> {
            sourceStep.setInterfaceOutSnapshot(invocation.getArgument(1));
            return null;
        }).when(runtime).updateOutputSnapshot(eq(sourceStep), org.mockito.ArgumentMatchers.any());
        doAnswer(invocation -> {
            targetStep.setInterfaceInSnapshot(invocation.getArgument(1));
            return null;
        }).when(runtime).receiveWorkflowEvent(eq(targetStep), org.mockito.ArgumentMatchers.any(),
                eq("Interface_workflow_in"), eq("ACTIVE"), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.isNull());

        engine.processTask(task);

        assertThat(sourceStep.getInterfaceOutSnapshot().isArray()).isTrue();
        assertThat(WorkflowInterfaceSnapshots.find(sourceStep.getInterfaceOutSnapshot(), "Interface_workflow_out")
                .path("signalName").asText()).isEqualTo("ACTIVE");
        assertThat(WorkflowInterfaceSnapshots.find(sourceStep.getInterfaceOutSnapshot(), "Interface_workflow_out")
                .has("payload")).isFalse();
        assertThat(targetStep.getInterfaceInSnapshot().isArray()).isTrue();
        assertThat(WorkflowInterfaceSnapshots.find(targetStep.getInterfaceInSnapshot(), "Interface_workflow_in")
                .path("signalName").asText()).isEqualTo("ACTIVE");
        assertThat(targetStep.getInterfaceInSnapshot().toString())
                .doesNotContain("sourceNodeIdRef", "sourceInterface", "targetInterfaceName",
                        "inputSignalName", "inputPayload", "sourceOutput");
        verify(runtime).updateOutputSnapshot(eq(sourceStep), org.mockito.ArgumentMatchers.any());
        verify(runtime).receiveWorkflowEvent(eq(targetStep), org.mockito.ArgumentMatchers.any(),
                eq("Interface_workflow_in"), eq("ACTIVE"), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.isNull());
        verify(runtime).appendStepLog(eq(task), eq(sourceStep), eq("INFO"),
                eq("节点 #2 接口 Interface_workflow_out 发出信号 ACTIVE"));
        verify(runtime).appendStepLog(eq(task), eq(targetStep), eq("INFO"),
                eq("节点 #3 接口 Interface_workflow_in 收到信号 ACTIVE"));
    }

    @Test
    void workflowEmissionDoesNotWriteInputSnapshotOfTerminalTarget() {
        Task task = pollingTask();
        TaskStep sourceStep = pollingStep("RUNNING");
        FlowNode sourceNode = pollingNode(List.of(
                lifecycleTriggerInterface("Interface_workflow_out", "OUT", "RUNNING", "EMIT")));
        sourceStep.setInterfaceOutSnapshot(WorkflowInterfaceSnapshots.initialize(sourceNode.getInterfaces(), "OUT"));
        FlowNode targetNode = pollingNode(List.of(
                signalTriggerInterface("Interface_workflow_in", "ACTIVE", "target")));
        targetNode.setId(8L);
        targetNode.setNodeIdRef(3L);
        TaskStep targetStep = pollingStep("SUCCEEDED");
        targetStep.setId(13L);
        targetStep.setFlowNodeId(8L);
        targetStep.setNodeIdRef(3L);
        targetStep.setInterfaceInSnapshot(WorkflowInterfaceSnapshots.initialize(targetNode.getInterfaces(), "IN"));
        WorkflowDefinitionCompiler.Connection connection = new WorkflowDefinitionCompiler.Connection(
                2L, "Interface_workflow_out", 3L, "Interface_workflow_in");
        WorkflowDefinitionCompiler.CompiledWorkflow compiled = new WorkflowDefinitionCompiler.CompiledWorkflow(
                Map.of(), Map.of(2L, List.of(connection)), Map.of(3L, List.of(connection)),
                Map.of("source", 2L, "target", 3L), 2L, 3L);
        stubPoll(task, sourceStep, sourceNode);
        stubPendingEvents(sourceStep, lifecycleEvent("life-running", "PENDING", "RUNNING"));
        when(workflows.compileDefinition(3L)).thenReturn(compiled);
        when(workflows.nodes(3L)).thenReturn(List.of(sourceNode, targetNode));
        when(runtime.createStep(eq(task), eq(targetNode), eq(null), eq(0),
                org.mockito.ArgumentMatchers.any())).thenReturn(targetStep);
        doAnswer(invocation -> {
            sourceStep.setInterfaceOutSnapshot(invocation.getArgument(1));
            return null;
        }).when(runtime).updateOutputSnapshot(eq(sourceStep), org.mockito.ArgumentMatchers.any());

        engine.processTask(task);

        assertThat(WorkflowInterfaceSnapshots.find(targetStep.getInterfaceInSnapshot(), "Interface_workflow_in")
                .path("signalName").isNull()).isTrue();
        verify(runtime, never()).updateInputSnapshot(eq(targetStep), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void workflowSignalRejectedByTargetInterfaceIsSilentlySkipped() {
        Task task = pollingTask();
        TaskStep sourceStep = pollingStep("RUNNING");
        FlowNode sourceNode = pollingNode(List.of(
                lifecycleTriggerInterface("Interface_workflow_out", "OUT", "RUNNING", "EMIT")));
        sourceStep.setInterfaceOutSnapshot(WorkflowInterfaceSnapshots.initialize(sourceNode.getInterfaces(), "OUT"));
        FlowNode targetNode = pollingNode(List.of(
                signalTriggerInterface("Interface_workflow_in", "SUBFLOW_COMPLETED", "target")));
        targetNode.setId(8L);
        targetNode.setNodeIdRef(3L);
        WorkflowDefinitionCompiler.Connection connection = new WorkflowDefinitionCompiler.Connection(
                2L, "Interface_workflow_out", 3L, "Interface_workflow_in");
        WorkflowDefinitionCompiler.CompiledWorkflow compiled = new WorkflowDefinitionCompiler.CompiledWorkflow(
                Map.of(), Map.of(2L, List.of(connection)), Map.of(3L, List.of(connection)),
                Map.of("source", 2L, "target", 3L), 2L, 3L);
        stubPoll(task, sourceStep, sourceNode);
        stubPendingEvents(sourceStep, lifecycleEvent("life-running", "PENDING", "RUNNING"));
        when(workflows.compileDefinition(3L)).thenReturn(compiled);
        when(workflows.nodes(3L)).thenReturn(List.of(sourceNode, targetNode));
        doAnswer(invocation -> {
            sourceStep.setInterfaceOutSnapshot(invocation.getArgument(1));
            return null;
        }).when(runtime).updateOutputSnapshot(eq(sourceStep), org.mockito.ArgumentMatchers.any());

        engine.processTask(task);

        assertThat(WorkflowInterfaceSnapshots.find(sourceStep.getInterfaceOutSnapshot(), "Interface_workflow_out")
                .path("signalName").asText()).isEqualTo("ACTIVE");
        verify(runtime, never()).createStep(eq(task), eq(targetNode), eq(null), eq(0),
                org.mockito.ArgumentMatchers.any());
        verify(runtime, never()).failStep(eq(sourceStep), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void operationStateRejectedByTargetInterfaceDoesNotOverwriteCommandSnapshot() {
        Task task = pollingTask();
        TaskStep step = pollingStep("RUNNING");
        FlowNode node = pollingNode(List.of(deviceStateInputInterface()));
        node.setDeviceModelId(21L);
        ArrayNode existing = WorkflowInterfaceSnapshots.initialize(node.getInterfaces(), "IN");
        existing = WorkflowInterfaceSnapshots.withSignal(existing, node.getInterfaces(), "IN", "state-in",
                "CMD_STATE", JsonNodeSupport.objectNode().put("stateName", "RUNNING"));
        step.setInterfaceInSnapshot(existing);
        WorkflowDetailResponse definition = new WorkflowDetailResponse();
        ObjectNode connection = JsonNodeSupport.objectNode().put("connectionType", "DEVICE_TO_NODE");
        connection.set("source", JsonNodeSupport.objectNode()
                .put("deviceModelId", 21L).put("interfaceName", "Interface_state_out"));
        connection.set("target", JsonNodeSupport.objectNode()
                .put("nodeName", "device").put("interfaceName", "state-in"));
        definition.setInterfaceConnections(JsonNodeSupport.arrayNode().add(connection));
        ObjectNode signal = JsonNodeSupport.objectNode().put("signalName", "OP_STATE");
        signal.set("payload", JsonNodeSupport.objectNode()
                .put("deviceModelId", 21L).put("deviceInstanceId", 99L)
                .put("stateName", "RUNNING").put("timestamp", 1L));
        StateMachineInterfaceSignalEvent event = new StateMachineInterfaceSignalEvent(
                99L, "Interface_state_out", "STATE", signal, Map.of());
        when(runtime.runningDeviceSteps()).thenReturn(List.of(step));
        when(runtime.step(step.getId())).thenReturn(step);
        when(runtime.task(task.getId())).thenReturn(task);
        when(flowNodes.getById(step.getFlowNodeId())).thenReturn(node);
        when(operations.resolveDeviceInstance(task, step, node)).thenReturn(99L);
        when(workflows.getDefinition(node.getFlowModelId())).thenReturn(definition);
        when(workflows.compileDefinition(node.getFlowModelId())).thenReturn(new WorkflowDefinitionCompiler.CompiledWorkflow(
                Map.of(), Map.of(), Map.of(), Map.of("device", node.getNodeIdRef()), 1L, 2L));

        engine.handleStateMachineSignal(event);

        verify(runtime, never()).updateInputSnapshot(eq(step), org.mockito.ArgumentMatchers.any());
        verify(runtime).runningDeviceSteps();
        assertThat(WorkflowInterfaceSnapshots.find(step.getInterfaceInSnapshot(), "state-in")
                .path("signalName").asText()).isEqualTo("CMD_STATE");
    }

    @Test
    void runningSubflowCreatesNestedStartStepInTheSameTask() {
        Task task = pollingTask();
        TaskStep parent = pollingStep("RUNNING");
        parent.setStepDepth(1);
        FlowNode subflow = pollingNode(List.of());
        subflow.setNodeType("SUBFLOW_NODE");
        subflow.setSubFlowModelId(4L);
        FlowNode childStart = pollingNode(List.of());
        childStart.setId(40L);
        childStart.setFlowModelId(4L);
        childStart.setNodeIdRef(1L);
        childStart.setNodeType("FUNC_NODE");
        childStart.setCapability(JsonNodeSupport.objectNode().put("functionType", "START"));
        stubPoll(task, parent, subflow);
        when(workflows.compileDefinition(4L)).thenReturn(new WorkflowDefinitionCompiler.CompiledWorkflow(
                Map.of(), Map.of(), Map.of(), Map.of("start", 1L), 1L, 2L));
        when(workflows.nodes(4L)).thenReturn(List.of(childStart));

        engine.processTask(task);

        verify(runtime).createStep(eq(task), eq(childStart), eq(parent.getId()), eq(2),
                org.mockito.ArgumentMatchers.isNull());
        assertThat(parent.getTaskId()).isEqualTo(task.getId());
    }

    @Test
    void pendingSubflowDoesNotStartNestedFlowInTheActivationPoll() {
        Task task = pollingTask();
        TaskStep parent = pollingStep("PENDING");
        FlowNode subflow = pollingNode(List.of(triggerInterface("workflow-in", "IN", "activate")));
        subflow.setNodeType("SUBFLOW_NODE");
        subflow.setSubFlowModelId(4L);
        stubPoll(task, parent, subflow);

        engine.processTask(task);

        verify(workflows, never()).compileDefinition(4L);
        verify(runtime, never()).createStep(eq(task), org.mockito.ArgumentMatchers.any(), eq(parent.getId()),
                eq(1), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void successfulRootEndCompletesTaskAfterTerminalTriggerEvaluation() {
        Task task = pollingTask();
        TaskStep endStep = pollingStep("SUCCEEDED");
        FlowNode endNode = functionNode("END", 3L, 2L);
        stubPoll(task, endStep, endNode);

        engine.processTask(task);

        verify(runtime).completeTask(task);
    }

    @Test
    void nestedSuccessfulEndNotifiesParentWithoutCompletingTaskOrChangingParentLifecycle() {
        Task task = pollingTask();
        TaskStep childEnd = pollingStep("SUCCEEDED");
        childEnd.setId(31L);
        childEnd.setParentStepId(20L);
        childEnd.setStepDepth(1);
        FlowNode endNode = functionNode("END", 4L, 2L);
        childEnd.setFlowNodeId(endNode.getId());
        TaskStep parent = pollingStep("RUNNING");
        parent.setId(20L);
        parent.setFlowNodeId(70L);
        FlowNode parentNode = pollingNode(List.of(subflowInputInterface()));
        parentNode.setId(70L);
        parentNode.setNodeType("SUBFLOW_NODE");
        parent.setInterfaceInSnapshot(WorkflowInterfaceSnapshots.initialize(parentNode.getInterfaces(), "IN"));
        stubPoll(task, childEnd, endNode);
        when(runtime.step(parent.getId())).thenReturn(parent);
        when(flowNodes.getById(parent.getFlowNodeId())).thenReturn(parentNode);
        when(runtime.pendingWorkflowEvents(parent)).thenReturn(List.of());
        doAnswer(invocation -> {
            parent.setInterfaceInSnapshot(invocation.getArgument(1));
            return null;
        }).when(runtime).receiveWorkflowEvent(eq(parent), org.mockito.ArgumentMatchers.any(),
                eq("Interface_workflow_in"), eq("SUBFLOW_COMPLETED"), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.isNull());

        engine.processTask(task);

        assertThat(WorkflowInterfaceSnapshots.find(parent.getInterfaceInSnapshot(), "Interface_workflow_in")
                .path("signalName").asText()).isEqualTo("SUBFLOW_COMPLETED");
        assertThat(WorkflowInterfaceSnapshots.find(parent.getInterfaceInSnapshot(), "Interface_workflow_in")
                .has("payload")).isFalse();
        assertThat(parent.getNodeStatus()).isEqualTo("RUNNING");
        verify(runtime, never()).completeTask(task);
        verify(operations, never()).transitionNodeLifecycle(eq(task), eq(parent), eq(parentNode), eq("SUCCEEDED"));
    }

    @Test
    void nestedSuccessfulEndDoesNotNotifyTerminalParentInput() {
        Task task = pollingTask();
        TaskStep childEnd = pollingStep("SUCCEEDED");
        childEnd.setId(31L);
        childEnd.setParentStepId(20L);
        childEnd.setStepDepth(1);
        FlowNode endNode = functionNode("END", 4L, 2L);
        childEnd.setFlowNodeId(endNode.getId());
        TaskStep parent = pollingStep("TERMINATED");
        parent.setId(20L);
        parent.setFlowNodeId(70L);
        FlowNode parentNode = pollingNode(List.of(subflowInputInterface()));
        parentNode.setId(70L);
        parentNode.setNodeType("SUBFLOW_NODE");
        parent.setInterfaceInSnapshot(WorkflowInterfaceSnapshots.initialize(parentNode.getInterfaces(), "IN"));
        stubPoll(task, childEnd, endNode);
        when(runtime.step(parent.getId())).thenReturn(parent);
        when(flowNodes.getById(parent.getFlowNodeId())).thenReturn(parentNode);

        engine.processTask(task);

        assertThat(WorkflowInterfaceSnapshots.find(parent.getInterfaceInSnapshot(), "Interface_workflow_in")
                .path("signalName").isNull()).isTrue();
        verify(runtime, never()).updateInputSnapshot(eq(parent), org.mockito.ArgumentMatchers.any());
    }

    private final WorkflowRuntimeService runtime = mock(WorkflowRuntimeService.class);
    private final WorkflowExecutionOperations operations = mock(WorkflowExecutionOperations.class);
    private final WorkflowService workflows = mock(WorkflowService.class);
    private final FlowNodeService flowNodes = mock(FlowNodeService.class);

    @org.junit.jupiter.api.BeforeEach
    void stubBatchDefinitions() {
        when(flowNodes.listByIds(org.mockito.ArgumentMatchers.any())).thenAnswer(call ->
                call.<java.util.Collection<Long>>getArgument(0).stream()
                        .map(flowNodes::getById).filter(java.util.Objects::nonNull).toList());
    }

    private final List<String> executionOrder = new ArrayList<>();
    private final WorkflowActionRegistry registry = new WorkflowActionRegistry(List.of(
            executor("UPDATE", WorkflowActionResult.continueWith(JsonNodeSupport.objectNode().put("temperature", 28))),
            executor("EMIT", WorkflowActionResult.emitWorkflowSignal("Interface_workflow_out", "ACTIVE"))));
    private final WorkflowEngine engine = new WorkflowEngine(runtime, workflows,
            flowNodes, new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator(),
            registry, operations);

    @Test
    void pendingStepIsPolledWithoutEngineAutoStart() {
        Task task = pollingTask();
        TaskStep step = pollingStep("PENDING");
        FlowNode node = pollingNode(List.of(triggerInterface("out", "OUT", "out")));
        stubPoll(task, step, node);
        when(runtime.pendingWorkflowEvents(step)).thenReturn(
                List.of(variableChangedEvent("var-ready", "ready", false, true)), List.of());

        engine.processTask(task);

        verify(runtime, never()).startStep(task, step);
        assertThat(executionOrder).containsExactly("out");
    }

    @Test
    void pollsAllOutputInterfacesBeforeAllInputInterfacesInStableOrder() {
        Task task = pollingTask();
        TaskStep step = pollingStep("RUNNING");
        FlowNode node = pollingNode(List.of(
                triggerInterface("in-a", "IN", "in-a"),
                triggerInterface("out-a", "OUT", "out-a"),
                triggerInterface("in-b", "IN", "in-b"),
                triggerInterface("out-b", "OUT", "out-b")));
        stubPoll(task, step, node);
        when(runtime.pendingWorkflowEvents(step)).thenReturn(
                List.of(variableChangedEvent("var-ready", "ready", false, true)), List.of());

        engine.processTask(task);

        assertThat(executionOrder).containsExactly("out-a", "out-b", "in-a", "in-b");
    }

    @Test
    void insertingUnrelatedTriggerDoesNotRetriggerExistingTrueCondition() {
        Task task = pollingTask();
        TaskStep step = pollingStep("RUNNING");
        ObjectNode output = triggerInterface("out", "OUT", "original");
        FlowNode node = pollingNode(List.of(output));
        ObjectNode readyEvent = variableChangedEvent("var-ready-1", "ready", false, true);
        stubPoll(task, step, node);
        when(runtime.pendingWorkflowEvents(step)).thenReturn(List.of(readyEvent), List.of());
        doAnswer(invocation -> {
            ObjectNode merged = step.getVariableSpace() == null
                    ? JsonNodeSupport.objectNode() : (ObjectNode) step.getVariableSpace().deepCopy();
            merge(merged, invocation.getArgument(1));
            step.setVariableSpace(merged);
            return null;
        }).when(runtime).mergeVariableSpace(eq(step), org.mockito.ArgumentMatchers.any());

        engine.processTask(task);

        ObjectNode inserted = triggerInterface("unused", "OUT", "inserted")
                .withArray("bindingTriggers").get(0).deepCopy();
        ((ObjectNode) inserted.path("condition")).put("object", "missing");
        ((ArrayNode) output.path("bindingTriggers")).insert(0, inserted);
        executionOrder.clear();
        clearInvocations(runtime);
        stubPoll(task, step, node);
        when(runtime.pendingWorkflowEvents(step)).thenReturn(List.of(readyEvent), List.of());

        engine.processTask(task);

        assertThat(executionOrder).isEmpty();
    }

    @Test
    void persistsFiredFlagsAlignedWithBindingTriggerOrder() {
        Task task = pollingTask();
        TaskStep step = pollingStep("RUNNING");
        ObjectNode output = JsonNodeSupport.objectNode();
        output.put("name", "out");
        output.put("direction", "OUT");
        output.put("interfaceType", "WORKFLOW");
        ArrayNode triggers = output.putArray("bindingTriggers");
        ObjectNode terminating = triggers.addObject();
        terminating.putObject("condition").put("object", "nodeLifecycleState")
                .put("operator", "=").put("threshold", "TERMINATING");
        terminating.putObject("action").put("actionName", "UPDATE").putObject("payload")
                .put("updateType", "INTERNAL_VARIABLE").put("targetName", "ready").put("value", true);
        ObjectNode running = triggers.addObject();
        running.putObject("condition").put("object", "ready").put("operator", "=").put("threshold", true);
        running.putObject("action").put("actionName", "UPDATE").putObject("payload")
                .put("updateType", "INTERNAL_VARIABLE").put("targetName", "ready").put("value", true);
        FlowNode node = pollingNode(List.of(output));
        stubPoll(task, step, node);
        when(runtime.pendingWorkflowEvents(step)).thenReturn(
                List.of(variableChangedEvent("var-ready", "ready", false, true)), List.of());
        doAnswer(invocation -> {
            ObjectNode merged = step.getVariableSpace() == null
                    ? JsonNodeSupport.objectNode() : (ObjectNode) step.getVariableSpace().deepCopy();
            merge(merged, invocation.getArgument(1));
            step.setVariableSpace(merged);
            return null;
        }).when(runtime).mergeVariableSpace(eq(step), org.mockito.ArgumentMatchers.any());

        engine.processTask(task);

        com.fasterxml.jackson.databind.JsonNode states = step.getVariableSpace().path("_triggerStates");
        assertThat(states.path(WorkflowTriggerState.indexKey("out", 0)).asBoolean()).isFalse();
        assertThat(states.path(WorkflowTriggerState.indexKey("out", 1)).asBoolean()).isTrue();
    }

    @Test
    void executesActionsImmediatelyInTriggerOrderWithoutReordering() {
        Task task = new Task();
        TaskStep step = new TaskStep();
        FlowNode node = new FlowNode();
        ArrayNode actions = JsonNodeSupport.arrayNode();
        actions.add(action("EMIT"));
        actions.add(action("UPDATE"));

        engine.executeActions(task, step, node, actions, JsonNodeSupport.objectNode());

        assertThat(executionOrder).containsExactly("EMIT", "UPDATE");
        verify(runtime).mergeVariableSpace(eq(step), eq(JsonNodeSupport.objectNode().put("temperature", 28)));
    }

    @Test
    void executesEveryEmitActionThatWasTriggered() {
        Task task = new Task();
        TaskStep step = new TaskStep();
        FlowNode node = new FlowNode();
        ArrayNode actions = JsonNodeSupport.arrayNode();
        actions.add(action("EMIT"));
        actions.add(action("EMIT"));

        engine.executeActions(task, step, node, actions, JsonNodeSupport.objectNode());

        assertThat(executionOrder).containsExactly("EMIT", "EMIT");
    }

    @Test
    void copiesStrictlyTypedSourcePortValueIntoTargetVariable() {
        WorkflowService workflows = mock(WorkflowService.class);
        WorkflowEngine portEngine = engine(workflows);
        FlowNode source = nodeWithPort(1L, 1L, "measured", "DOUBLE", "temperatureOut", "OUT");
        FlowNode target = nodeWithPort(1L, 2L, "target", "DOUBLE", "temperatureIn", "IN");
        TaskStep step = new TaskStep();
        step.setTaskId(9L);
        step.setVariableSpace(JsonNodeSupport.objectNode().put("measured", 26.5));
        stubPortConnection(workflows);

        ObjectNode values = portEngine.mapPortValues(source, target, step);

        assertThat(values.path("target").decimalValue()).isEqualByComparingTo("26.5");
    }

    @Test
    void logsAndSkipsUnsetSourcePortValue() {
        WorkflowService workflows = mock(WorkflowService.class);
        WorkflowEngine portEngine = engine(workflows);
        FlowNode source = nodeWithPort(1L, 1L, "measured", "DOUBLE", "temperatureOut", "OUT");
        FlowNode target = nodeWithPort(1L, 2L, "target", "DOUBLE", "temperatureIn", "IN");
        TaskStep step = new TaskStep();
        step.setTaskId(9L);
        step.setId(12L);
        step.setVariableSpace(JsonNodeSupport.objectNode());
        Task task = new Task();
        task.setId(9L);
        when(runtime.task(9L)).thenReturn(task);
        stubPortConnection(workflows);

        assertThat(portEngine.mapPortValues(source, target, step)).isEmpty();
        verify(runtime).appendStepLog(eq(task), eq(step), eq("WARN"),
                eq("端口temperatureOut绑定变量measured尚无值"));
    }

    @Test
    void refreshesSucceededSourcePortsIntoActiveDownstreamEachPoll() {
        Task task = pollingTask();
        FlowNode sourceNode = nodeWithPort(1L, 1L, "measured", "DOUBLE", "temperatureOut", "OUT");
        sourceNode.setId(21L);
        sourceNode.setNodeType("DEV_NODE");
        FlowNode targetNode = nodeWithPort(1L, 2L, "target", "DOUBLE", "temperatureIn", "IN");
        targetNode.setId(22L);
        targetNode.setNodeType("FUNC_NODE");
        TaskStep sourceStep = pollingStep("SUCCEEDED");
        sourceStep.setId(31L);
        sourceStep.setFlowNodeId(21L);
        sourceStep.setNodeIdRef(1L);
        sourceStep.setVariableSpace(JsonNodeSupport.objectNode()
                .set("_triggerStates", JsonNodeSupport.objectNode()
                        .put(WorkflowTriggerState.TERMINAL_OBSERVED_KEY, true)));
        sourceStep.setPortOutSnapshot(WorkflowPortSnapshots.initialize(sourceNode.getPorts(), "OUT"));
        TaskStep targetStep = pollingStep("RUNNING");
        targetStep.setId(32L);
        targetStep.setFlowNodeId(22L);
        targetStep.setNodeIdRef(2L);
        targetStep.setVariableSpace(JsonNodeSupport.objectNode());
        targetStep.setPortInSnapshot(WorkflowPortSnapshots.initialize(targetNode.getPorts(), "IN"));
        targetStep.setInterfaceInSnapshot(WorkflowInterfaceSnapshots.initialize(targetNode.getInterfaces(), "IN"));
        targetStep.setInterfaceOutSnapshot(WorkflowInterfaceSnapshots.initialize(targetNode.getInterfaces(), "OUT"));
        stubPortConnection(workflows);
        when(runtime.steps(task.getId())).thenReturn(List.of(sourceStep, targetStep));
        when(runtime.pollableSteps(task.getId())).thenReturn(List.of(targetStep));
        when(runtime.task(task.getId())).thenReturn(task);
        when(flowNodes.getById(21L)).thenReturn(sourceNode);
        when(flowNodes.getById(22L)).thenReturn(targetNode);
        when(operations.resolveMappedVariables(task, sourceStep, sourceNode))
                .thenReturn(JsonNodeSupport.objectNode().put("measured", 600.5));
        when(operations.resolveMappedVariables(task, targetStep, targetNode))
                .thenReturn(JsonNodeSupport.objectNode());
        doAnswer(invocation -> {
            TaskStep step = invocation.getArgument(0);
            ObjectNode merged = step.getVariableSpace() == null
                    ? JsonNodeSupport.objectNode() : (ObjectNode) step.getVariableSpace().deepCopy();
            merge(merged, invocation.getArgument(1));
            step.setVariableSpace(merged);
            return null;
        }).when(runtime).mergeVariableSpace(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        doAnswer(invocation -> {
            invocation.<TaskStep>getArgument(0).setPortOutSnapshot(invocation.getArgument(1));
            return null;
        }).when(runtime).updatePortOutSnapshot(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        doAnswer(invocation -> {
            invocation.<TaskStep>getArgument(0).setPortInSnapshot(invocation.getArgument(1));
            return null;
        }).when(runtime).updatePortInSnapshot(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());

        engine.processTask(task);

        assertThat(sourceStep.getVariableSpace().has("measured")).isFalse();
        assertThat(WorkflowPortSnapshots.currentValue(sourceStep.getPortOutSnapshot(), "temperatureOut").isNull()).isTrue();
        assertThat(WorkflowPortSnapshots.currentValue(targetStep.getPortInSnapshot(), "temperatureIn")
                .decimalValue()).isEqualByComparingTo("600.5");
        assertThat(targetStep.getVariableSpace().path("target").decimalValue()).isEqualByComparingTo("600.5");
        verify(operations).resolveMappedVariables(task, sourceStep, sourceNode);
        verify(runtime, never()).mergeVariableSpace(eq(sourceStep), org.mockito.ArgumentMatchers.any());
        verify(runtime, never()).updatePortOutSnapshot(eq(sourceStep), org.mockito.ArgumentMatchers.any());
        verify(runtime, never()).createStep(eq(task), eq(sourceNode), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any());

        when(runtime.stepsForRound(eq(task.getId()), org.mockito.ArgumentMatchers.any())).thenReturn(List.of(targetStep));
        engine.processTask(task);
        verify(runtime, org.mockito.Mockito.times(1)).steps(task.getId());
        verify(operations, org.mockito.Mockito.times(2)).resolveMappedVariables(task, sourceStep, sourceNode);
    }

    @Test
    void doesNotRefreshPortsWhenDownstreamStepHasAlreadyFinished() {
        Task task = pollingTask();
        FlowNode sourceNode = nodeWithPort(1L, 1L, "measured", "DOUBLE", "temperatureOut", "OUT");
        sourceNode.setId(21L);
        FlowNode targetNode = nodeWithPort(1L, 2L, "target", "DOUBLE", "temperatureIn", "IN");
        targetNode.setId(22L);
        TaskStep sourceStep = pollingStep("SUCCEEDED");
        sourceStep.setId(31L);
        sourceStep.setFlowNodeId(21L);
        sourceStep.setNodeIdRef(1L);
        sourceStep.setVariableSpace(JsonNodeSupport.objectNode()
                .set("_triggerStates", JsonNodeSupport.objectNode()
                        .put(WorkflowTriggerState.TERMINAL_OBSERVED_KEY, true)));
        TaskStep targetStep = pollingStep("SUCCEEDED");
        targetStep.setId(32L);
        targetStep.setFlowNodeId(22L);
        targetStep.setNodeIdRef(2L);
        targetStep.setVariableSpace(JsonNodeSupport.objectNode()
                .set("_triggerStates", JsonNodeSupport.objectNode()
                        .put(WorkflowTriggerState.TERMINAL_OBSERVED_KEY, true)));
        stubPortConnection(workflows);
        when(runtime.steps(task.getId())).thenReturn(List.of(sourceStep, targetStep));
        when(runtime.pollableSteps(task.getId())).thenReturn(List.of());
        when(runtime.task(task.getId())).thenReturn(task);
        when(flowNodes.getById(21L)).thenReturn(sourceNode);
        when(flowNodes.getById(22L)).thenReturn(targetNode);

        engine.processTask(task);

        verify(operations, never()).resolveMappedVariables(eq(task), eq(sourceStep), eq(sourceNode));
        verify(runtime, never()).updatePortOutSnapshot(eq(sourceStep), org.mockito.ArgumentMatchers.any());
        verify(runtime, never()).updatePortInSnapshot(eq(targetStep), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void lifecycleTransitionDuringPendingEventSkipsStaleRoundTriggersInSameRound() {
        Task task = pollingTask();
        TaskStep step = pollingStep("RUNNING");
        ObjectNode stateIn = JsonNodeSupport.objectNode();
        stateIn.put("name", "Interface_state_in");
        stateIn.put("direction", "IN");
        stateIn.put("interfaceType", "STATE");
        stateIn.putArray("allowedSignals").add("CMD_STATE");
        ObjectNode completedTrigger = stateIn.putArray("bindingTriggers").addObject();
        completedTrigger.putObject("condition").put("object", "signalName")
                .put("operator", "=").put("threshold", "CMD_STATE");
        completedTrigger.putObject("action").put("actionName", "UPDATE").putObject("payload")
                .put("updateType", "NODE_LIFECYCLE").put("targetName", "SUCCEEDED");

        ObjectNode runningOut = lifecycleTriggerInterface("Interface_state_out", "OUT", "RUNNING", "EMIT");
        FlowNode node = pollingNode(List.of(runningOut, stateIn));
        node.setActions(JsonNodeSupport.arrayNode().add("UPDATE").add("EMIT"));
        step.setInterfaceInSnapshot(WorkflowInterfaceSnapshots.initialize(node.getInterfaces(), "IN"));
        step.setInterfaceOutSnapshot(WorkflowInterfaceSnapshots.initialize(node.getInterfaces(), "OUT"));

        WorkflowActionRegistry testRegistry = new WorkflowActionRegistry(List.of(
                mutatingLifecycleExecutor(),
                executor("EMIT", WorkflowActionResult.continueExecution())));
        WorkflowEngine testEngine = new WorkflowEngine(runtime, workflows, flowNodes,
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator(), testRegistry,
                operations);

        ObjectNode completedEvent = workflowEvent("evt-completed-1", "Interface_state_in", "CMD_STATE",
                JsonNodeSupport.objectNode().put("stateName", "COMPLETED"));
        when(runtime.pendingWorkflowEvents(step)).thenReturn(List.of(completedEvent), List.of());
        when(runtime.pollableSteps(task.getId())).thenReturn(List.of(step));
        when(runtime.steps(task.getId())).thenReturn(List.of(step));
        when(runtime.stepsForRound(eq(task.getId()), org.mockito.ArgumentMatchers.any())).thenReturn(List.of(step));
        when(runtime.task(task.getId())).thenReturn(task);
        when(flowNodes.getById(step.getFlowNodeId())).thenReturn(node);
        when(operations.resolveMappedVariables(task, step, node)).thenReturn(JsonNodeSupport.objectNode());
        when(workflows.compileDefinition(node.getFlowModelId())).thenReturn(emptyCompiledWorkflow());

        testEngine.processTask(task);

        assertThat(step.getNodeStatus()).isEqualTo("SUCCEEDED");
        assertThat(executionOrder).containsExactly("UPDATE");
    }

    @Test
    void terminatingTaskDeliversTaskLifecycleEventToTerminateActiveStep() {
        Task task = pollingTask();
        task.setTaskStatus("TERMINATING");
        TaskStep step = pollingStep("RUNNING");
        ObjectNode workflowIn = JsonNodeSupport.objectNode();
        workflowIn.put("name", "Interface_workflow_in");
        workflowIn.put("direction", "IN");
        workflowIn.put("interfaceType", "WORKFLOW");
        workflowIn.putArray("allowedSignals").add("ACTIVE");
        ObjectNode terminateTrigger = workflowIn.putArray("bindingTriggers").addObject();
        ObjectNode condition = terminateTrigger.putObject("condition").put("logic", "AND");
        ArrayNode predicates = condition.putArray("conditions");
        predicates.addObject().put("object", "taskLifecycleState").put("operator", "=").put("threshold", "TERMINATING");
        predicates.addObject().put("object", "nodeLifecycleState").put("operator", "=").put("threshold", "RUNNING");
        terminateTrigger.putObject("action").put("actionName", "UPDATE").putObject("payload")
                .put("updateType", "NODE_LIFECYCLE").put("targetName", "TERMINATING");

        FlowNode node = pollingNode(List.of(workflowIn));
        node.setActions(JsonNodeSupport.arrayNode().add("UPDATE"));
        WorkflowActionExecutor terminatingExecutor = new WorkflowActionExecutor() {
            @Override
            public String actionName() {
                return "UPDATE";
            }

            @Override
            public WorkflowActionResult execute(WorkflowActionDefinition action, WorkflowActionContext context) {
                executionOrder.add("TERMINATE_NODE");
                context.step().setNodeStatus("TERMINATING");
                return WorkflowActionResult.continueExecution();
            }
        };
        WorkflowEngine termEngine = new WorkflowEngine(runtime, workflows, flowNodes,
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator(),
                new WorkflowActionRegistry(List.of(
                        terminatingExecutor,
                        executor("EMIT", WorkflowActionResult.continueExecution()))), operations);

        ObjectNode taskLifecycleEvent = JsonNodeSupport.objectNode()
                .put("eventId", "task-lifecycle:9:TERMINATING")
                .put("eventType", "TASK_LIFECYCLE_CHANGED");
        taskLifecycleEvent.putObject("payload").put("afterState", "TERMINATING");
        stubPoll(task, step, node);
        stubPendingEvents(step, taskLifecycleEvent);
        when(workflows.compileDefinition(node.getFlowModelId())).thenReturn(emptyCompiledWorkflow());

        termEngine.processTask(task);

        verify(runtime).ensureTaskLifecycleEvent(step, 9L, "TERMINATING");
        assertThat(step.getNodeStatus()).isEqualTo("TERMINATING");
        assertThat(executionOrder).containsExactly("TERMINATE_NODE");
        verify(runtime).acknowledgeWorkflowEvent(step, "task-lifecycle:9:TERMINATING");
    }

    @Test
    void lifecycleChangeDuringEventLoopDefersRemainingEventsToFreshSnapshotRound() {
        Task task = pollingTask();
        task.setTaskStatus("TERMINATING");
        TaskStep step = pollingStep("PENDING");
        ObjectNode workflowIn = JsonNodeSupport.objectNode();
        workflowIn.put("name", "Interface_workflow_in");
        workflowIn.put("direction", "IN");
        workflowIn.put("interfaceType", "WORKFLOW");
        workflowIn.putArray("allowedSignals").add("ACTIVE");
        ArrayNode triggers = workflowIn.putArray("bindingTriggers");

        ObjectNode pendingTerminate = triggers.addObject();
        ArrayNode pendingConds = pendingTerminate.putObject("condition").put("logic", "AND").putArray("conditions");
        pendingConds.addObject().put("object", "taskLifecycleState").put("operator", "=").put("threshold", "TERMINATING");
        pendingConds.addObject().put("object", "nodeLifecycleState").put("operator", "=").put("threshold", "PENDING");
        pendingTerminate.putObject("action").put("actionName", "UPDATE").putObject("payload")
                .put("updateType", "NODE_LIFECYCLE").put("targetName", "TERMINATED");

        ObjectNode runningTerminate = triggers.addObject();
        ArrayNode runningConds = runningTerminate.putObject("condition").put("logic", "AND").putArray("conditions");
        runningConds.addObject().put("object", "taskLifecycleState").put("operator", "=").put("threshold", "TERMINATING");
        runningConds.addObject().put("object", "nodeLifecycleState").put("operator", "=").put("threshold", "RUNNING");
        runningTerminate.putObject("action").put("actionName", "UPDATE").putObject("payload")
                .put("updateType", "NODE_LIFECYCLE").put("targetName", "TERMINATING");

        ObjectNode activate = triggers.addObject();
        activate.putObject("condition").put("object", "signalName").put("operator", "=").put("threshold", "ACTIVE");
        activate.putObject("action").put("actionName", "UPDATE").putObject("payload")
                .put("updateType", "NODE_LIFECYCLE").put("targetName", "RUNNING");

        FlowNode node = pollingNode(List.of(workflowIn));
        node.setActions(JsonNodeSupport.arrayNode().add("UPDATE"));
        WorkflowActionExecutor lifecycleExecutor = new WorkflowActionExecutor() {
            @Override
            public String actionName() {
                return "UPDATE";
            }

            @Override
            public WorkflowActionResult execute(WorkflowActionDefinition action, WorkflowActionContext context) {
                String target = action.payload().path("targetName").asText();
                executionOrder.add(context.step().getNodeStatus() + "->" + target);
                context.step().setNodeStatus(target);
                return WorkflowActionResult.continueExecution();
            }
        };
        WorkflowEngine raceEngine = new WorkflowEngine(runtime, workflows, flowNodes,
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator(),
                new WorkflowActionRegistry(List.of(
                        lifecycleExecutor,
                        executor("EMIT", WorkflowActionResult.continueExecution()))), operations);

        ObjectNode activeEvent = workflowEvent("evt-active-1", "Interface_workflow_in", "ACTIVE", null);
        ObjectNode taskTermEvent = JsonNodeSupport.objectNode()
                .put("eventId", "task-lifecycle:9:TERMINATING")
                .put("eventType", "TASK_LIFECYCLE_CHANGED");
        taskTermEvent.putObject("payload").put("afterState", "TERMINATING");
        stubPoll(task, step, node);
        stubPendingEvents(step, activeEvent, taskTermEvent);
        when(workflows.compileDefinition(node.getFlowModelId())).thenReturn(emptyCompiledWorkflow());

        assertThat(raceEngine.processTask(task)).isTrue();
        assertThat(step.getNodeStatus()).isEqualTo("RUNNING");
        assertThat(executionOrder).containsExactly("PENDING->RUNNING");

        raceEngine.processTask(task);
        assertThat(step.getNodeStatus()).isEqualTo("TERMINATING");
        assertThat(executionOrder).containsExactly("PENDING->RUNNING", "RUNNING->TERMINATING");
    }

    private void stubPendingEvents(TaskStep step, JsonNode... initialEvents) {
        List<JsonNode> queue = new ArrayList<>(List.of(initialEvents));
        when(runtime.pendingWorkflowEvents(step)).thenAnswer(invocation -> List.copyOf(queue));
        doAnswer(invocation -> {
            String id = invocation.getArgument(1);
            queue.removeIf(item -> id.equals(item.path("eventId").asText()));
            return null;
        }).when(runtime).acknowledgeWorkflowEvent(eq(step), org.mockito.ArgumentMatchers.anyString());
    }

    private ObjectNode lifecycleEvent(String eventId, String beforeState, String afterState) {
        ObjectNode event = JsonNodeSupport.objectNode()
                .put("eventId", eventId)
                .put("eventType", "NODE_LIFECYCLE_CHANGED");
        ObjectNode payload = event.putObject("payload");
        if (beforeState != null) payload.put("beforeState", beforeState);
        payload.put("afterState", afterState);
        return event;
    }

    private ObjectNode variableChangedEvent(String eventId, String name, Object before, Object after) {
        ObjectNode event = JsonNodeSupport.objectNode()
                .put("eventId", eventId)
                .put("eventType", "VARIABLES_CHANGED");
        ObjectNode payload = event.putObject("payload");
        payload.putObject("before").set(name, JsonNodeSupport.MAPPER.valueToTree(before));
        payload.putObject("after").set(name, JsonNodeSupport.MAPPER.valueToTree(after));
        payload.putArray("changedPaths").add(name);
        return event;
    }

    private WorkflowActionExecutor executor(String actionName, WorkflowActionResult result) {
        return new WorkflowActionExecutor() {
            @Override
            public String actionName() {
                return actionName;
            }

            @Override
            public WorkflowActionResult execute(WorkflowActionDefinition action, WorkflowActionContext context) {
                executionOrder.add(action.payload().path("trace").asText(action.actionName()));
                return result;
            }
        };
    }

    private WorkflowActionExecutor mutatingLifecycleExecutor() {
        return new WorkflowActionExecutor() {
            @Override
            public String actionName() {
                return "UPDATE";
            }

            @Override
            public WorkflowActionResult execute(WorkflowActionDefinition action, WorkflowActionContext context) {
                executionOrder.add("UPDATE");
                context.step().setNodeStatus("SUCCEEDED");
                return WorkflowActionResult.continueExecution();
            }
        };
    }

    private ObjectNode action(String type) {
        ObjectNode action = JsonNodeSupport.objectNode();
        action.put("actionName", type);
        ObjectNode payload = action.putObject("payload");
        if ("EMIT".equals(type)) {
            payload.put("targetInterfaceName", "Interface_workflow_out");
            payload.put("signalName", "ACTIVE");
        } else {
            payload.put("updateType", "INTERNAL_VARIABLE");
            payload.put("targetName", "temperature");
            payload.put("value", 28);
        }
        return action;
    }

    private Task pollingTask() {
        Task task = new Task();
        task.setId(9L);
        task.setTaskStatus("RUNNING");
        return task;
    }

    private TaskStep pollingStep(String status) {
        TaskStep step = new TaskStep();
        step.setId(12L);
        step.setTaskId(9L);
        step.setFlowNodeId(7L);
        step.setNodeIdRef(2L);
        step.setStepDepth(0);
        step.setNodeStatus(status);
        step.setVariableSpace(JsonNodeSupport.objectNode().put("ready", true));
        step.setInterfaceInSnapshot(JsonNodeSupport.arrayNode());
        step.setInterfaceOutSnapshot(JsonNodeSupport.arrayNode());
        return step;
    }

    private FlowNode pollingNode(List<ObjectNode> interfaces) {
        FlowNode node = new FlowNode();
        node.setId(7L);
        node.setFlowModelId(3L);
        node.setNodeIdRef(2L);
        node.setNodeType("DEV_NODE");
        ArrayNode definitions = JsonNodeSupport.arrayNode();
        interfaces.forEach(definitions::add);
        node.setInterfaces(definitions);
        node.setActions(JsonNodeSupport.arrayNode().add("UPDATE"));
        node.setInVariables(JsonNodeSupport.arrayNode()
                .add(JsonNodeSupport.objectNode().put("name", "ready").put("dataType", "BOOLEAN")));
        return node;
    }

    private ObjectNode triggerInterface(String name, String direction, String trace) {
        ObjectNode item = JsonNodeSupport.objectNode();
        item.put("name", name);
        item.put("direction", direction);
        item.put("interfaceType", "WORKFLOW");
        item.putArray("allowedSignals").add("ACTIVE");
        ObjectNode trigger = item.putArray("bindingTriggers").addObject();
        trigger.putObject("condition").put("object", "ready").put("operator", "=").put("threshold", true);
        trigger.putObject("action").put("actionName", "UPDATE").putObject("payload")
                .put("updateType", "INTERNAL_VARIABLE").put("targetName", "ready")
                .put("value", true).put("trace", trace);
        return item;
    }

    private ObjectNode lifecycleTriggerInterface(String name, String direction, String state, String actionName) {
        ObjectNode item = JsonNodeSupport.objectNode();
        item.put("name", name);
        item.put("direction", direction);
        item.put("interfaceType", "WORKFLOW");
        item.putArray("allowedSignals").add("ACTIVE");
        ObjectNode trigger = item.putArray("bindingTriggers").addObject();
        trigger.putObject("condition").put("object", "nodeLifecycleState")
                .put("operator", "=").put("threshold", state);
        trigger.putObject("action").put("actionName", actionName).putObject("payload")
                .put("targetInterfaceName", name).put("signalName", "ACTIVE");
        return item;
    }

    private ObjectNode deviceStateInputInterface() {
        ObjectNode item = JsonNodeSupport.objectNode();
        item.put("name", "state-in");
        item.put("direction", "IN");
        item.put("interfaceType", "STATE");
        item.putArray("allowedSignals").add("CMD_STATE");
        ObjectNode trigger = item.putArray("bindingTriggers").addObject();
        ArrayNode conditions = trigger.putObject("condition").put("logic", "AND").putArray("conditions");
        conditions.addObject().put("object", "nodeLifecycleState").put("operator", "=").put("threshold", "RUNNING");
        conditions.addObject().put("object", "signalName").put("operator", "=").put("threshold", "CMD_STATE");
        conditions.addObject().put("object", "payload.stateName").put("operator", "=").put("threshold", "RUNNING");
        trigger.set("action", action("UPDATE"));
        return item;
    }

    private ObjectNode signalTriggerInterface(String name, String signalName, String trace) {
        ObjectNode item = JsonNodeSupport.objectNode();
        item.put("name", name);
        item.put("direction", "IN");
        item.put("interfaceType", "WORKFLOW");
        item.putArray("allowedSignals").add(signalName);
        ObjectNode trigger = item.putArray("bindingTriggers").addObject();
        trigger.putObject("condition").put("object", "signalName")
                .put("operator", "=").put("threshold", signalName);
        trigger.putObject("action").put("actionName", "UPDATE").putObject("payload")
                .put("updateType", "INTERNAL_VARIABLE").put("targetName", "ready")
                .put("value", true).put("trace", trace);
        return item;
    }

    private ObjectNode incrementTriggerInterface(String name) {
        ObjectNode item = JsonNodeSupport.objectNode();
        item.put("name", name);
        item.put("direction", "IN");
        item.put("interfaceType", "WORKFLOW");
        item.putArray("allowedSignals").add("ACTIVE");
        ObjectNode trigger = item.putArray("bindingTriggers").addObject();
        trigger.putObject("condition").put("object", "signalName")
                .put("operator", "=").put("threshold", "ACTIVE");
        trigger.putObject("action").put("actionName", "UPDATE").putObject("payload")
                .put("updateType", "INTERNAL_VARIABLE").put("targetName", "aggregateCount")
                .put("valueExpression", "aggregateCount + 1");
        return item;
    }

    private ObjectNode subflowInputInterface() {
        ObjectNode item = JsonNodeSupport.objectNode();
        item.put("name", "Interface_workflow_in");
        item.put("direction", "IN");
        item.put("interfaceType", "WORKFLOW");
        item.putArray("allowedSignals").add("ACTIVE").add("SUBFLOW_COMPLETED");
        item.putArray("bindingTriggers");
        return item;
    }

    private ObjectNode workflowEvent(String eventId, String interfaceName, String signalName, JsonNode payload) {
        ObjectNode event = JsonNodeSupport.objectNode().put("eventId", eventId)
                .put("interfaceName", interfaceName).put("signalName", signalName);
        if (payload != null) event.set("payload", payload);
        return event;
    }

    private ObjectNode reentryInputInterface() {
        ObjectNode item = JsonNodeSupport.objectNode();
        item.put("name", "workflow-in");
        item.put("direction", "IN");
        item.put("interfaceType", "WORKFLOW");
        item.putArray("allowedSignals").add("ACTIVE");
        ObjectNode trigger = item.putArray("bindingTriggers").addObject();
        trigger.putObject("condition").put("object", "signalName")
                .put("operator", "=").put("threshold", "ACTIVE");
        trigger.putObject("action").put("actionName", "UPDATE").putObject("payload")
                .put("updateType", "NODE_LIFECYCLE").put("targetName", "RUNNING");
        return item;
    }

    private FlowNode functionNode(String functionType, long flowModelId, long nodeRef) {
        FlowNode node = pollingNode(List.of());
        node.setNodeType("FUNC_NODE");
        node.setFlowModelId(flowModelId);
        node.setNodeIdRef(nodeRef);
        node.setCapability(JsonNodeSupport.objectNode().put("functionType", functionType));
        return node;
    }

    private WorkflowDefinitionCompiler.CompiledWorkflow emptyCompiledWorkflow() {
        return new WorkflowDefinitionCompiler.CompiledWorkflow(
                java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), 1L, 2L);
    }

    private void merge(ObjectNode target, com.fasterxml.jackson.databind.JsonNode updates) {
        updates.fields().forEachRemaining(entry -> {
            if (target.path(entry.getKey()).isObject() && entry.getValue().isObject()) {
                merge((ObjectNode) target.path(entry.getKey()), entry.getValue());
            } else {
                target.set(entry.getKey(), entry.getValue().deepCopy());
            }
        });
    }

    private void stubPoll(Task task, TaskStep step, FlowNode node) {
        if (step.getInterfaceInSnapshot() == null || step.getInterfaceInSnapshot().isEmpty()) {
            step.setInterfaceInSnapshot(WorkflowInterfaceSnapshots.initialize(node.getInterfaces(), "IN"));
        }
        if (step.getInterfaceOutSnapshot() == null || step.getInterfaceOutSnapshot().isEmpty()) {
            step.setInterfaceOutSnapshot(WorkflowInterfaceSnapshots.initialize(node.getInterfaces(), "OUT"));
        }
        when(runtime.pollableSteps(task.getId())).thenReturn(List.of(step));
        when(runtime.steps(task.getId())).thenReturn(List.of(step));
        when(runtime.stepsForRound(eq(task.getId()), org.mockito.ArgumentMatchers.any())).thenReturn(List.of(step));
        when(runtime.task(task.getId())).thenReturn(task);
        when(flowNodes.getById(step.getFlowNodeId())).thenReturn(node);
        when(operations.resolveMappedVariables(task, step, node)).thenReturn(JsonNodeSupport.objectNode());
    }

    private WorkflowEngine engine(WorkflowService workflows) {
        return new WorkflowEngine(runtime, workflows, mock(FlowNodeService.class),
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator(), registry, operations);
    }

    private FlowNode nodeWithPort(long flowModelId, long nodeRef, String variableName, String dataType,
                                  String portName, String direction) {
        FlowNode node = new FlowNode();
        node.setFlowModelId(flowModelId);
        node.setNodeIdRef(nodeRef);
        ArrayNode variables = JsonNodeSupport.arrayNode();
        variables.addObject().put("name", variableName).put("dataType", dataType);
        node.setInVariables(variables);
        ArrayNode ports = JsonNodeSupport.arrayNode();
        ports.addObject().put("name", portName).put("direction", direction)
                .put("internalVariableName", variableName);
        node.setPorts(ports);
        return node;
    }

    private void stubPortConnection(WorkflowService workflows) {
        ObjectNode connection = JsonNodeSupport.objectNode();
        connection.set("source", JsonNodeSupport.objectNode()
                .put("nodeName", "source").put("portName", "temperatureOut"));
        connection.set("target", JsonNodeSupport.objectNode()
                .put("nodeName", "target").put("portName", "temperatureIn"));
        WorkflowDetailResponse definition = new WorkflowDetailResponse();
        definition.setPortConnections(JsonNodeSupport.arrayNode().add(connection));
        when(workflows.getDefinition(1L)).thenReturn(definition);
        when(workflows.compileDefinition(1L)).thenReturn(new WorkflowDefinitionCompiler.CompiledWorkflow(
                java.util.Map.of(), java.util.Map.of(), java.util.Map.of(),
                java.util.Map.of("source", 1L, "target", 2L), 1L, 2L));
    }
}
