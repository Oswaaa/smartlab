package com.smartlab.engine.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartlab.engine.connection.InterfaceConnectionForwarder;
import com.smartlab.engine.connection.PortConnectionPuller;
import com.smartlab.engine.constraint.ConstraintExpressionEvaluator;
import com.smartlab.engine.observation.ObservableKey;
import com.smartlab.engine.observation.ObservableSnapshotReader;
import com.smartlab.engine.statemachine.StateMachineInterfaceSignalEvent;
import com.smartlab.engine.workflow.action.WorkflowActionContext;
import com.smartlab.engine.workflow.action.WorkflowActionDefinition;
import com.smartlab.engine.workflow.action.WorkflowActionRegistry;
import com.smartlab.engine.workflow.action.WorkflowActionResult;
import com.smartlab.engine.workflow.action.WorkflowActionStatus;
import com.smartlab.global.contract.WorkflowNodeSignal;
import com.smartlab.global.util.JsonNodeSupport;
import com.smartlab.management.entity.workflow.FlowNode;
import com.smartlab.management.entity.workflow.Task;
import com.smartlab.management.entity.workflow.TaskStep;
import com.smartlab.management.service.db.workflow.FlowNodeService;
import com.smartlab.management.service.db.workflow.WorkflowRuntimeService;
import com.smartlab.management.service.db.workflow.WorkflowService;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 工作流运行时按节点轮询接口触发器；设备事件只持久化输入，由下一轮统一求值。 */
@Service
public class WorkflowEngine implements WorkflowTaskPollScheduler {
    private static final Logger log = LoggerFactory.getLogger(WorkflowEngine.class);
    private static final int MAX_SUB_FLOW_DEPTH = 32;
    private static final int MAX_CONSECUTIVE_DIRTY_ROUNDS = 64;
    private static final Set<String> TERMINAL_NODE_STATES = Set.of("SUCCEEDED", "FAILED", "TERMINATED");
    private static final Set<String> ACTIVE_NODE_STATES = Set.of("PENDING", "RUNNING", "TERMINATING");

    private final WorkflowRuntimeService runtime;
    private final WorkflowService workflowService;
    private final FlowNodeService flowNodeService;
    private final WorkflowConditionEvaluator conditionEvaluator;
    private final WorkflowTriggerSemantics triggerSemantics = new WorkflowTriggerSemantics();
    private final ConstraintExpressionEvaluator expressionEvaluator;
    private final WorkflowActionRegistry actionRegistry;
    private final WorkflowExecutionOperations executionOperations;
    private final WorkflowExpressionHistoryResolver expressionHistoryResolver;
    private final Executor workflowExecutor;
    private final PortConnectionPuller portConnectionPuller;
    private final InterfaceConnectionForwarder interfaceConnections;
    private final WorkflowTaskRounds rounds = new WorkflowTaskRounds();
    private final Set<Long> inFlightTaskIds = ConcurrentHashMap.newKeySet();
    private final Set<Long> pendingTaskIds = ConcurrentHashMap.newKeySet();
    private final ThreadLocal<Boolean> roundDirty = ThreadLocal.withInitial(() -> Boolean.FALSE);

    @Autowired
    public WorkflowEngine(WorkflowRuntimeService runtime, WorkflowService workflowService,
            FlowNodeService flowNodeService, WorkflowConditionEvaluator conditionEvaluator,
            ConstraintExpressionEvaluator expressionEvaluator, WorkflowActionRegistry actionRegistry,
            WorkflowExecutionOperations executionOperations, ObservableSnapshotReader observationReader,
            @Qualifier("workflowEngineExecutor") Executor workflowExecutor,
            PortConnectionPuller portConnectionPuller, InterfaceConnectionForwarder interfaceConnections) {
        this.runtime = runtime;
        this.workflowService = workflowService;
        this.flowNodeService = flowNodeService;
        this.conditionEvaluator = conditionEvaluator;
        this.expressionEvaluator = expressionEvaluator;
        this.actionRegistry = actionRegistry;
        this.executionOperations = executionOperations;
        this.expressionHistoryResolver = new WorkflowExpressionHistoryResolver(
                workflowService, flowNodeService, runtime, executionOperations, observationReader, expressionEvaluator);
        this.workflowExecutor = workflowExecutor;
        this.portConnectionPuller = portConnectionPuller != null
                ? portConnectionPuller
                : new PortConnectionPuller(runtime, workflowService, flowNodeService, executionOperations);
        this.interfaceConnections = interfaceConnections != null
                ? interfaceConnections
                : new InterfaceConnectionForwarder(runtime, workflowService, flowNodeService, executionOperations,
                        this.portConnectionPuller);
    }

    public WorkflowEngine(WorkflowRuntimeService runtime, WorkflowService workflowService,
            FlowNodeService flowNodeService, WorkflowConditionEvaluator conditionEvaluator,
            ConstraintExpressionEvaluator expressionEvaluator, WorkflowActionRegistry actionRegistry,
            WorkflowExecutionOperations executionOperations) {
        this(runtime, workflowService, flowNodeService, conditionEvaluator, expressionEvaluator,
                actionRegistry, executionOperations, emptyObservationReader(), Runnable::run, null, null);
    }

    public WorkflowEngine(WorkflowRuntimeService runtime, WorkflowService workflowService,
            FlowNodeService flowNodeService, WorkflowConditionEvaluator conditionEvaluator,
            ConstraintExpressionEvaluator expressionEvaluator, WorkflowActionRegistry actionRegistry,
            WorkflowExecutionOperations executionOperations, ObservableSnapshotReader observationReader) {
        this(runtime, workflowService, flowNodeService, conditionEvaluator, expressionEvaluator,
                actionRegistry, executionOperations, observationReader, Runnable::run, null, null);
    }

    public WorkflowEngine(WorkflowRuntimeService runtime, WorkflowService workflowService,
            FlowNodeService flowNodeService, WorkflowConditionEvaluator conditionEvaluator,
            ConstraintExpressionEvaluator expressionEvaluator, WorkflowActionRegistry actionRegistry,
            WorkflowExecutionOperations executionOperations, Executor workflowExecutor) {
        this(runtime, workflowService, flowNodeService, conditionEvaluator, expressionEvaluator,
                actionRegistry, executionOperations, emptyObservationReader(), workflowExecutor, null, null);
    }

    @Scheduled(fixedDelayString = "${smartlab.workflow.poll-interval-ms:100}")
    public void driveWorkflows() {
        for (Task task : runtime.runningTasks()) {
            requestPoll(task.getId());
        }
    }

    @Override
    public void requestPoll(Long taskId) {
        if (taskId == null) return;
        pendingTaskIds.add(taskId);
        trySchedule(taskId);
    }

    void dispatchTask(Long taskId) {
        requestPoll(taskId);
    }

    private void trySchedule(Long taskId) {
        if (!inFlightTaskIds.add(taskId)) return;
        try {
            workflowExecutor.execute(() -> runTaskRounds(taskId));
        } catch (RuntimeException error) {
            inFlightTaskIds.remove(taskId);
            log.warn("工作流任务{}本轮未进入执行线程池: {}", taskId, error.getMessage());
        }
    }

    private void runTaskRounds(Long taskId) {
        boolean yieldToScan = false;
        try {
            int consecutive = 0;
            while (pendingTaskIds.remove(taskId)) {
                if (++consecutive > MAX_CONSECUTIVE_DIRTY_ROUNDS) {
                    pendingTaskIds.add(taskId);
                    yieldToScan = true;
                    break;
                }
                try {
                    Task task = runtime.task(taskId);
                    if (task == null || !isPollableTask(task.getTaskStatus())) {
                        rounds.evict(taskId);
                        break;
                    }
                    if (processTask(task)) pendingTaskIds.add(taskId);
                    if (!isPollableTask(task.getTaskStatus())) rounds.evict(task.getId());
                } catch (Exception error) {
                    log.error("工作流任务{}调度失败", taskId, error);
                    Task task = runtime.task(taskId);
                    if (task != null) runtime.failTask(task, error.getMessage());
                    rounds.evict(taskId);
                    break;
                }
            }
        } finally {
            inFlightTaskIds.remove(taskId);
            if (!yieldToScan && pendingTaskIds.contains(taskId)) trySchedule(taskId);
        }
    }

    boolean processTask(Task task) {
        roundDirty.set(false);
        try {
            synchronized (WorkflowTaskLocks.of(task.getId())) {
                processTaskLocked(task);
            }
            return Boolean.TRUE.equals(roundDirty.get());
        } finally {
            roundDirty.remove();
        }
    }

    private void markRoundDirty() {
        roundDirty.set(true);
    }

    private void processTaskLocked(Task task) {
        List<TaskStep> steps = rounds.stepsFor(task, runtime, workflowService, flowNodeService);
        if (steps == null) steps = List.of();
        try {
        WorkflowRoundNodes round = WorkflowRoundNodes.of(steps, rounds.nodes(task.getId()));
        portConnectionPuller.pullForTask(task, round);
        interfaceConnections.refreshForTask(task, round);
        List<TaskStep> pollable = pollableSteps(steps);
        if (pollable.isEmpty()) {
            Task latest = runtime.task(task.getId());
            if (steps.isEmpty() && latest != null && "RUNNING".equals(latest.getTaskStatus())) {
                startFlow(task, task.getFlowModelId(), null, 0);
                markRoundDirty();
            } else if (latest != null && "TERMINATING".equals(latest.getTaskStatus())) {
                runtime.completeTerminationIfSettled(latest.getId());
            }
            return;
        }
        for (TaskStep step : pollable) {
            String taskStatus = runtime.task(task.getId()).getTaskStatus();
            if (!isPollableTask(taskStatus))
                return;
            try {
                boolean terminalAtPollStart = TERMINAL_NODE_STATES.contains(step.getNodeStatus());
                processStep(task, step, round.node(step));
                failTaskIfNodeFailed(task, step);
                if (terminalAtPollStart && TERMINAL_NODE_STATES.contains(step.getNodeStatus())) {
                    FlowNode node = round.node(step);
                    if (node != null && "SUCCEEDED".equals(step.getNodeStatus())
                            && "END".equals(functionType(node))) {
                        settleSuccessfulEnd(task, step);
                    }
                    markTerminalObserved(step);
                }
            } catch (Exception error) {
                runtime.failStep(step, error.getMessage());
            }
        }
        Task latest = runtime.task(task.getId());
        if (latest != null && "TERMINATING".equals(latest.getTaskStatus())) {
            runtime.completeTerminationIfSettled(latest.getId());
        }
        } finally {
            rounds.capture(task.getId(), steps);
        }
    }

    private void startFlow(Task task, Long flowModelId, Long parentStepId, int depth) {
        if (flowModelId == null)
            throw new IllegalArgumentException("子流程节点缺少流程模型引用");
        if (depth > MAX_SUB_FLOW_DEPTH)
            throw new IllegalStateException("子流程嵌套超过" + MAX_SUB_FLOW_DEPTH + "层");
        rounds.ensureModel(task.getId(), flowModelId, workflowService);
        var compiled = workflowService.compileDefinition(flowModelId);
        FlowNode start = rounds.findNode(task.getId(), flowModelId, compiled.startNodeIdRef());
        if (start == null) {
            start = nodeByRef(flowModelId, compiled.startNodeIdRef());
            rounds.rememberNode(task.getId(), start);
        }
        Long parentExecutionNo = null;
        if (parentStepId != null) {
            TaskStep parentStep = runtime.step(parentStepId);
            JsonNode parentVariables = parentStep == null ? null : parentStep.getVariableSpace();
            if (parentVariables != null && parentVariables.path("_executionNo").canConvertToLong()) {
                parentExecutionNo = parentVariables.path("_executionNo").asLong();
            }
        }
        if (parentExecutionNo == null) runtime.createStep(task, start, parentStepId, depth, null);
        else runtime.createStep(task, start, parentStepId, depth, null, parentExecutionNo);
    }

    private void processStep(Task task, TaskStep step, FlowNode node) {
        if (node == null)
            throw new IllegalArgumentException("找不到FLOW_NODE: " + step.getFlowNodeId());
        if ("SUBFLOW_NODE".equals(node.getNodeType()) && "RUNNING".equals(step.getNodeStatus())
                && "RUNNING".equals(task.getTaskStatus())) {
            int depth = step.getStepDepth() == null ? 0 : step.getStepDepth();
            startFlow(task, node.getSubFlowModelId(), step.getId(), depth + 1);
        }
        ObjectNode frozenSnapshot = actionVariables(task, step, null, node);
        portConnectionPuller.syncOutputMailbox(node, step);
        evaluatePendingWorkflowEvents(task, step, node, frozenSnapshot);
        evaluateNodeTriggers(task, step, node, frozenSnapshot);
    }

    private void settleSuccessfulEnd(Task task, TaskStep endStep) {
        if (endStep.getParentStepId() == null) {
            runtime.completeTask(task);
            return;
        }
        TaskStep parent = runtime.step(endStep.getParentStepId());
        if (parent == null || !java.util.Objects.equals(parent.getTaskId(), task.getId())) {
            throw new IllegalStateException("子流程END引用的父步骤不存在或不属于当前任务");
        }
        FlowNode parentNode = flowNodeService.getById(parent.getFlowNodeId());
        if (parentNode == null || !"SUBFLOW_NODE".equals(parentNode.getNodeType())) {
            throw new IllegalStateException("子流程END的父步骤不是SUBFLOW_NODE");
        }
        JsonNode childVariables = endStep.getVariableSpace();
        JsonNode parentVariables = parent.getVariableSpace();
        if (childVariables != null && childVariables.path("_parentExecutionNo").canConvertToLong()
                && (parentVariables == null || childVariables.path("_parentExecutionNo").asLong()
                != parentVariables.path("_executionNo").asLong())) return;
        if ("FAILED".equals(parent.getNodeStatus()) || "TERMINATED".equals(parent.getNodeStatus())) {
            return;
        }
        if ("SUCCEEDED".equals(parent.getNodeStatus())
                && !hasLifecycleTransition(parentNode, "SUCCEEDED", "RUNNING")) return;
        ArrayNode input = WorkflowInterfaceSnapshots.withSignal(
                parent.getInterfaceInSnapshot(), parentNode.getInterfaces(), "IN",
                "Interface_workflow_in", WorkflowNodeSignal.SUBFLOW_COMPLETED.name(), null);
        runtime.receiveWorkflowEvent(parent, input, "Interface_workflow_in",
                WorkflowNodeSignal.SUBFLOW_COMPLETED.name(), null, null);
        runtime.appendStepLog(task, parent, "INFO", WorkflowExecutionLogs.received(
                nodeName(parentNode), parentNode.getNodeIdRef(), "Interface_workflow_in",
                WorkflowNodeSignal.SUBFLOW_COMPLETED.name(), null));
        markRoundDirty();
    }

    /** 各接口触发器对照本轮开始时的冻结快照求值；动作立即持久化，但不把生命周期写回本轮快照。 */
    private void evaluateNodeTriggers(Task task, TaskStep step, FlowNode node, ObjectNode frozenSnapshot) {
        ObjectNode triggerStates = triggerStates(step);
        boolean statesChanged = false;
        List<JsonNode> orderedInterfaces = new java.util.ArrayList<>();
        List<String> directions = TERMINAL_NODE_STATES.contains(step.getNodeStatus())
                ? List.of("OUT") : List.of("OUT", "IN");
        for (String direction : directions) {
            for (JsonNode item : iterable(node.getInterfaces())) {
                if (direction.equals(item.path("direction").asText())) orderedInterfaces.add(item);
            }
        }
        for (JsonNode interfaceNode : orderedInterfaces) {
            ObjectNode interfaceSnapshot = interfaceVariables(step, interfaceNode, frozenSnapshot);
            Map<String, Integer> duplicateOrdinals = new java.util.HashMap<>();
            String interfaceName = interfaceNode.path("name").asText("");
            int triggerIndex = 0;
            for (JsonNode trigger : iterable(interfaceNode.path("bindingTriggers"))) {
                if (!triggerSemantics.eligible(trigger.path("condition"), WorkflowTriggerSemantics.EventKind.ROUND,
                        runtime.isLifecycleEventDrivenStep(step), runtime.isVariableEventDrivenStep(step), List.of())) {
                    triggerIndex++;
                    continue;
                }
                String fingerprint = WorkflowTriggerState.fingerprint(trigger);
                int duplicateOrdinal = duplicateOrdinals.merge(fingerprint, 1, Integer::sum) - 1;
                String key = WorkflowTriggerState.key(interfaceName, fingerprint, duplicateOrdinal);
                boolean previous = triggerStates.path(key).asBoolean(false);
                boolean current = conditionEvaluator.evaluate(trigger.path("condition"), interfaceSnapshot);
                if (current && !previous) {
                    String lifecycleBefore = step.getNodeStatus();
                    WorkflowActionResult result = WorkflowActionResult.continueExecution();
                    for (JsonNode actionNode : WorkflowTriggerState.actions(trigger)) {
                        result = executeAction(task, step, node, interfaceSnapshot,
                                WorkflowActionDefinition.from(actionNode));
                        if (result.emittedInterfaceName() != null && !result.emittedInterfaceName().isBlank()) {
                            result = routeEmission(task, step, node, result);
                        }
                        if (result.status() == WorkflowActionStatus.WAIT_DEVICE_IDLE) break;
                    }
                    if (!java.util.Objects.equals(lifecycleBefore, step.getNodeStatus())) markRoundDirty();
                    if (result.status() != WorkflowActionStatus.WAIT_DEVICE_IDLE) {
                        triggerStates.put(key, true);
                        statesChanged = true;
                    }
                } else if (!current && previous) {
                    triggerStates.put(key, false);
                    statesChanged = true;
                }
                boolean stored = triggerStates.path(key).asBoolean(false);
                if (WorkflowTriggerState.rememberIndexFired(triggerStates, interfaceName, triggerIndex, stored)) {
                    statesChanged = true;
                }
                triggerIndex++;
            }
            if (WorkflowTriggerState.pruneIndexKeys(triggerStates, interfaceName, triggerIndex)) {
                statesChanged = true;
            }
        }
        if (statesChanged) persistTriggerStates(step, triggerStates);
    }

    private void evaluatePendingWorkflowEvents(Task task, TaskStep step, FlowNode node,
                                               ObjectNode frozenSnapshot) {
        for (JsonNode event : runtime.pendingWorkflowEvents(step)) {
            String eventId = event.path("eventId").asText("");
            String eventType = event.path("eventType").asText("SIGNAL_RECEIVED");
            String interfaceName = event.path("interfaceName").asText("");
            String signalName = event.path("signalName").asText("");
            boolean signalEvent = "SIGNAL_RECEIVED".equals(eventType);
            boolean lifecycleEvent = "NODE_CREATED".equals(eventType)
                    || "NODE_LIFECYCLE_CHANGED".equals(eventType);
            boolean variableEvent = "VARIABLES_CHANGED".equals(eventType)
                    || "PORT_VALUE_RECEIVED".equals(eventType);
            if (eventId.isBlank() || (signalEvent && (interfaceName.isBlank() || signalName.isBlank()))
                    || (!signalEvent && !lifecycleEvent && !variableEvent)) {
                runtime.acknowledgeWorkflowEvent(step, eventId);
                continue;
            }
            ObjectNode eventSnapshot = frozenSnapshot.deepCopy();
            ObjectNode payload = event.path("payload").isObject()
                    ? (ObjectNode) event.path("payload").deepCopy() : JsonNodeSupport.objectNode();
            if (signalEvent) {
                eventSnapshot.put("signalName", signalName);
                if (event.path("payload").isObject()) eventSnapshot.set("payload", event.path("payload").deepCopy());
                else eventSnapshot.remove("payload");
            } else {
                if (lifecycleEvent) {
                    String afterState = payload.path("afterState").asText("");
                    if (!afterState.isBlank()) eventSnapshot.put("nodeLifecycleState", afterState);
                }
                if (variableEvent && payload.path("after").isObject()) {
                    payload.path("after").fields().forEachRemaining(entry ->
                            eventSnapshot.set(entry.getKey(), entry.getValue().deepCopy()));
                }
            }
            ObjectNode eventContext = JsonNodeSupport.objectNode();
            eventContext.put("eventId", eventId);
            eventContext.put("eventType", eventType);
            if (payload.has("beforeState")) eventContext.putObject("before").put("nodeLifecycleState", payload.path("beforeState").asText());
            if (payload.has("afterState")) eventContext.putObject("after").put("nodeLifecycleState", payload.path("afterState").asText());
            if (variableEvent && payload.path("before").isObject()) eventContext.set("before", payload.path("before").deepCopy());
            if (variableEvent && payload.path("after").isObject()) eventContext.set("after", payload.path("after").deepCopy());
            if (variableEvent && payload.path("changedPaths").isArray()) eventContext.set("changedPaths", payload.path("changedPaths").deepCopy());
            eventContext.set("payload", payload.deepCopy());
            eventSnapshot.set("event", eventContext);
            boolean waiting = false;
            List<JsonNode> eventInterfaces = new java.util.ArrayList<>();
            for (JsonNode candidate : iterable(node.getInterfaces())) {
                if (signalEvent && !interfaceName.equals(candidate.path("name").asText())) continue;
                eventInterfaces.add(candidate);
            }
            for (JsonNode interfaceNode : eventInterfaces) {
                Map<String, Integer> duplicateOrdinals = new java.util.HashMap<>();
                String triggerInterfaceName = interfaceNode.path("name").asText("");
                for (JsonNode trigger : iterable(interfaceNode.path("bindingTriggers"))) {
                    WorkflowTriggerSemantics.EventKind eventKind = signalEvent
                            ? WorkflowTriggerSemantics.EventKind.SIGNAL
                            : lifecycleEvent ? WorkflowTriggerSemantics.EventKind.LIFECYCLE
                            : WorkflowTriggerSemantics.EventKind.VARIABLES;
                    List<String> changedPaths = new java.util.ArrayList<>();
                    if (payload.path("changedPaths").isArray()) {
                        payload.path("changedPaths").forEach(item -> changedPaths.add(item.asText("")));
                    }
                    boolean eligible = triggerSemantics.eligible(trigger.path("condition"), eventKind,
                            false, false, changedPaths);
                    if (!eligible) continue;
                    String fingerprint = WorkflowTriggerState.fingerprint(trigger);
                    int duplicateOrdinal = duplicateOrdinals.merge(fingerprint, 1, Integer::sum) - 1;
                    String receipt = eventId + "::" + triggerInterfaceName + "::" + fingerprint
                            + "::" + duplicateOrdinal;
                    JsonNode receipts = step.getVariableSpace() == null
                            ? null : step.getVariableSpace().path("_workflowEventReceipts");
                    if (receipts != null && receipts.path(receipt).asBoolean(false)) continue;
                    if (!conditionEvaluator.evaluate(trigger.path("condition"), eventSnapshot)) {
                        recordWorkflowEventReceipt(step, receipt);
                        continue;
                    }
                    ObjectNode triggerSnapshot = eventSnapshot.deepCopy();
                    if (lifecycleEvent) triggerSnapshot = interfaceVariables(step, interfaceNode, triggerSnapshot);
                    String lifecycleBefore = step.getNodeStatus();
                    WorkflowActionResult result = WorkflowActionResult.continueExecution();
                    for (JsonNode actionNode : WorkflowTriggerState.actions(trigger)) {
                        result = executeAction(task, step, node, triggerSnapshot,
                                WorkflowActionDefinition.from(actionNode));
                        if (result.emittedInterfaceName() != null && !result.emittedInterfaceName().isBlank()) {
                            result = routeEmission(task, step, node, result);
                        }
                        if (result.status() == WorkflowActionStatus.WAIT_DEVICE_IDLE) break;
                    }
                    if (!java.util.Objects.equals(lifecycleBefore, step.getNodeStatus())) markRoundDirty();
                    if (result.status() == WorkflowActionStatus.WAIT_DEVICE_IDLE) waiting = true;
                    else recordWorkflowEventReceipt(step, receipt);
                }
            }
            if (!waiting) runtime.acknowledgeWorkflowEvent(step, eventId);
        }
    }

    private void recordWorkflowEventReceipt(TaskStep step, String receipt) {
        ObjectNode update = JsonNodeSupport.objectNode();
        update.putObject("_workflowEventReceipts").put(receipt, true);
        runtime.mergeVariableSpace(step, update);
    }

    private boolean hasLifecycleTransition(FlowNode node, String from, String to) {
        if (node == null || node.getLifecycle() == null) return false;
        for (JsonNode transition : iterable(node.getLifecycle().path("transitions"))) {
            if (from.equals(transition.path("fromStateName").asText())
                    && to.equals(transition.path("toStateName").asText())) return true;
        }
        return false;
    }

    private ObjectNode interfaceVariables(TaskStep step, JsonNode interfaceNode, ObjectNode frozenSnapshot) {
        ObjectNode result = frozenSnapshot.deepCopy();
        String direction = interfaceNode.path("direction").asText("");
        JsonNode snapshot = "OUT".equals(direction)
                ? step.getInterfaceOutSnapshot() : step.getInterfaceInSnapshot();
        JsonNode current = WorkflowInterfaceSnapshots.find(snapshot, interfaceNode.path("name").asText(""));
        if (current.path("signalName").isTextual()) {
            result.set("signalName", current.path("signalName").deepCopy());
        } else {
            result.putNull("signalName");
        }
        if (current.path("payload").isObject()) {
            result.set("payload", current.path("payload").deepCopy());
        } else {
            result.remove("payload");
        }
        return result;
    }

    private ObjectNode triggerStates(TaskStep step) {
        JsonNode variableSpace = step.getVariableSpace();
        return variableSpace != null && variableSpace.path("_triggerStates").isObject()
                ? (ObjectNode) variableSpace.path("_triggerStates").deepCopy()
                : JsonNodeSupport.objectNode();
    }

    private void persistTriggerStates(TaskStep step, ObjectNode triggerStates) {
        ObjectNode update = JsonNodeSupport.objectNode();
        update.set("_triggerStates", triggerStates.deepCopy());
        runtime.mergeVariableSpace(step, update);
    }

    private void markTerminalObserved(TaskStep step) {
        ObjectNode states = triggerStates(step);
        states.put(WorkflowTriggerState.TERMINAL_OBSERVED_KEY, true);
        persistTriggerStates(step, states);
    }

    private WorkflowActionResult routeEmission(Task task, TaskStep step, FlowNode node, WorkflowActionResult result) {
        JsonNode target = interfaceByName(node, result.emittedInterfaceName());
        JsonNode payload = "STATE".equals(target.path("interfaceType").asText())
                ? stateEmissionPayload(task, step, node) : null;
        ArrayNode output = WorkflowInterfaceSnapshots.withSignal(
                step.getInterfaceOutSnapshot(), node.getInterfaces(), "OUT",
                result.emittedInterfaceName(), result.emittedSignalName(), payload);
        runtime.updateOutputSnapshot(step, output);
        runtime.appendStepLog(task, step, "INFO", WorkflowExecutionLogs.emitted(
                nodeName(node), node.getNodeIdRef(), result.emittedInterfaceName(), result.emittedSignalName(), payload));
        markRoundDirty();
        if ("STATE".equals(target.path("interfaceType").asText())) {
            long instanceId = executionOperations.resolveDeviceInstance(task, step, node);
            String messageId = payload.path("messageId").asText();
            JsonNode parameters = payload.path("parameters");
            return executionOperations.dispatchDeviceSignal(task, step, node, instanceId, messageId,
                    result.emittedInterfaceName(), result.emittedSignalName(), parameters)
                    == WorkflowExecutionOperations.DeviceDispatchResult.DEVICE_BUSY
                    ? WorkflowActionResult.waitDeviceIdle(messageId)
                    : WorkflowActionResult.awaitExternalSignal(messageId);
        }
        interfaceConnections.forwardFromNode(task, step, node, result.emittedInterfaceName(), result.emittedSignalName());
        return result;
    }

    private ObjectNode stateEmissionPayload(Task task, TaskStep step, FlowNode node) {
        long instanceId = executionOperations.resolveDeviceInstance(task, step, node);
        String capabilityName = node.getCapability() == null ? "" : node.getCapability().path("capabilityName").asText("");
        ObjectNode payload = JsonNodeSupport.objectNode();
        payload.put("messageId", executionOperations.ensureMessageId(step, instanceId, capabilityName));
        payload.put("capabilityName", capabilityName);
        JsonNode parameters = executionOperations.resolveCapabilityParameters(task, step, node);
        payload.set("parameters", parameters != null && parameters.isObject()
                ? parameters.deepCopy() : JsonNodeSupport.objectNode());
        return payload;
    }

    private JsonNode interfaceByName(FlowNode node, String name) {
        if (node != null && node.getInterfaces() != null) {
            for (JsonNode item : node.getInterfaces()) {
                if (name.equals(item.path("name").asText())) return item;
            }
        }
        throw new IllegalArgumentException("节点接口不存在: " + name);
    }

    private ObjectNode actionVariables(Task task, TaskStep step, JsonNode inputInterface, FlowNode node) {
        ObjectNode variables = (ObjectNode) mergeVariables(task, step);
        ObjectNode mapped = executionOperations.resolveMappedVariables(task, step, node);
        if (mapped != null && !mapped.isEmpty()) {
            runtime.mergeVariableSpace(step, mapped);
            mergeObject(variables, mapped);
        }
        applyNodeExpression(task, step, node, variables);
        variables.put("nodeLifecycleState", step.getNodeStatus());
        variables.put("taskLifecycleState", task.getTaskStatus());
        if (inputInterface != null)
            variables.put("inputInterfaceName", inputInterface.path("name").asText(""));
        return variables;
    }

    private void applyNodeExpression(Task task, TaskStep step, FlowNode node, ObjectNode variables) {
        String type = functionType(node);
        String source = "FUNC_NODE".equals(node.getNodeType())
                && ("BRANCH".equals(type) || "AGGREGATE".equals(type))
                && node.getCapability() != null
                ? node.getCapability().path("expression").asText("").trim() : "";
        if (source.isBlank()) return;
        WorkflowAssignmentExpression assignment = WorkflowAssignmentExpression.parse(source);
        Instant now = Instant.now();
        Map<String, JsonNode> values = new LinkedHashMap<>();
        variables.fields().forEachRemaining(entry -> values.put(entry.getKey(), entry.getValue()));
        Map<String, List<ConstraintExpressionEvaluator.TimedValue>> histories = expressionHistoryResolver.histories(
                task, step, node, assignment.valueExpression(), values, now);
        try {
            JsonNode result = expressionEvaluator.evaluateWorkflowValue(
                    assignment.valueExpression(), values, histories, now);
            result = normalizeExpressionResult(node, assignment.targetName(), result);
            ObjectNode update = JsonNodeSupport.objectNode();
            update.set(assignment.targetName(), result.deepCopy());
            runtime.mergeVariableSpace(step, update);
            variables.set(assignment.targetName(), result.deepCopy());
        } catch (ConstraintExpressionEvaluator.TemporalDataUnavailableException unavailable) {
            variables.remove(assignment.targetName());
        }
    }

    private JsonNode normalizeExpressionResult(FlowNode node, String targetName, JsonNode value) {
        JsonNode definition = requiredNamed(node.getInVariables(), targetName, "表达式目标内部变量");
        String type = definition.path("dataType").asText("");
        if ("DOUBLE".equals(type) && value.isNumber()) return value;
        if ("INTEGER".equals(type) && value.isNumber()) {
            try {
                return JsonNodeSupport.toNode(value.decimalValue().longValueExact());
            } catch (ArithmeticException ignored) {
                // Fall through to the uniform type error below.
            }
        }
        throw new IllegalStateException("表达式结果与目标内部变量类型不一致: " + targetName);
    }

    private static ObservableSnapshotReader emptyObservationReader() {
        return new ObservableSnapshotReader() {
            public com.smartlab.engine.observation.ObservationSnapshot read(ObservableKey key) { return null; }
            public Map<ObservableKey, com.smartlab.engine.observation.ObservationSnapshot> readBatch(java.util.Collection<ObservableKey> keys) { return Map.of(); }
            public List<com.smartlab.engine.observation.ObservationSample> readHistory(ObservableKey key, Instant since) { return List.of(); }
            public Map<ObservableKey, List<com.smartlab.engine.observation.ObservationSample>> readHistoryBatch(java.util.Collection<ObservableKey> keys, Instant since) { return Map.of(); }
        };
    }

    ActionRunResult executeActions(Task task, TaskStep step, FlowNode node, Iterable<JsonNode> actions,
            ObjectNode variables) {
        ActionRunResult aggregate = ActionRunResult.continueWithoutEmission();
        for (JsonNode actionNode : actions) {
            WorkflowActionDefinition action = WorkflowActionDefinition.from(actionNode);
            WorkflowActionResult result = executeAction(task, step, node, variables, action);
            if (result.status() != WorkflowActionStatus.CONTINUE) {
                aggregate = ActionRunResult.awaitingExternalSignal();
                continue;
            }
            if (result.emittedInterfaceName() != null && !result.emittedInterfaceName().isBlank()) {
                aggregate = ActionRunResult.emitted(
                        result.emittedInterfaceName(), result.emittedSignalName(), variables);
            }
        }
        return aggregate;
    }

    private WorkflowActionResult executeAction(Task task, TaskStep step, FlowNode node, ObjectNode variables,
            WorkflowActionDefinition action) {
        ObjectNode currentVariables = latestActionVariables(step, variables);
        WorkflowActionResult result = actionRegistry.required(action.actionName()).execute(
                action, new WorkflowActionContext(task, step, node, currentVariables, Instant.now(), executionOperations));
        if (!result.variableUpdates().isEmpty()) {
            runtime.mergeVariableSpace(step, result.variableUpdates());
        }
        return result;
    }

    private ObjectNode latestActionVariables(TaskStep step, ObjectNode frozenVariables) {
        ObjectNode current = frozenVariables.deepCopy();
        JsonNode latest = step.getVariableSpace();
        if (latest == null || !latest.isObject()) return current;
        latest.fields().forEachRemaining(entry -> {
            if (!"_triggerStates".equals(entry.getKey())
                    && !"nodeLifecycleState".equals(entry.getKey())
                    && !"taskLifecycleState".equals(entry.getKey())
                    && !"inputInterfaceName".equals(entry.getKey())
                    && !"signalName".equals(entry.getKey())
                    && !"payload".equals(entry.getKey())) {
                current.set(entry.getKey(), entry.getValue().deepCopy());
            }
        });
        return current;
    }

    private void mergeObject(ObjectNode target, JsonNode updates) {
        updates.fields().forEachRemaining(entry -> {
            JsonNode existing = target.get(entry.getKey());
            if (existing != null && existing.isObject() && entry.getValue().isObject())
                mergeObject((ObjectNode) existing, entry.getValue());
            else
                target.set(entry.getKey(), entry.getValue().deepCopy());
        });
    }

    ObjectNode mapPortValues(FlowNode sourceNode, FlowNode targetNode, TaskStep sourceStep) {
        ObjectNode values = JsonNodeSupport.objectNode();
        if (sourceNode.getPorts() == null || sourceNode.getPorts().isEmpty() || targetNode.getPorts() == null
                || targetNode.getPorts().isEmpty()) return values;
        var definition = workflowService.getDefinition(sourceNode.getFlowModelId());
        JsonNode connections = definition == null ? null : definition.getPortConnections();
        if (connections == null || !connections.isArray()) return values;
        var compiled = workflowService.compileDefinition(sourceNode.getFlowModelId());
        for (JsonNode connection : connections) {
            JsonNode source = connection.path("source");
            JsonNode target = connection.path("target");
            Long sourceRef = compiled.refsByNodeName().get(source.path("nodeName").asText(""));
            Long targetRef = compiled.refsByNodeName().get(target.path("nodeName").asText(""));
            if (!java.util.Objects.equals(sourceRef, sourceNode.getNodeIdRef())
                    || !java.util.Objects.equals(targetRef, targetNode.getNodeIdRef())) continue;
            String sourcePortName = source.path("portName").asText("");
            String targetPortName = target.path("portName").asText("");
            JsonNode sourcePort = requiredNamed(sourceNode.getPorts(), sourcePortName, "源端口");
            JsonNode targetPort = requiredNamed(targetNode.getPorts(), targetPortName, "目标端口");
            if (!"OUT".equals(sourcePort.path("direction").asText())
                    || !"IN".equals(targetPort.path("direction").asText())) {
                throw new IllegalStateException("端口连接必须从OUT指向IN: " + sourcePortName + "→" + targetPortName);
            }
            String sourceVariableName = sourcePort.path("internalVariableName").asText("");
            String targetVariableName = targetPort.path("internalVariableName").asText("");
            JsonNode sourceVariable = requiredNamed(sourceNode.getInVariables(), sourceVariableName, "源变量");
            JsonNode targetVariable = requiredNamed(targetNode.getInVariables(), targetVariableName, "目标变量");
            String sourceType = sourceVariable.path("dataType").asText("");
            String targetType = targetVariable.path("dataType").asText("");
            if (!sourceType.equals(targetType)) {
                throw new IllegalStateException("端口连接变量数据类型不一致: " + sourceType + "→" + targetType);
            }
            JsonNode value = sourceStep.getVariableSpace() == null
                    ? null : sourceStep.getVariableSpace().get(sourceVariableName);
            if (value == null || value.isNull() || value.isMissingNode()) {
                Task task = runtime.task(sourceStep.getTaskId());
                runtime.appendStepLog(task, sourceStep, "WARN",
                        "端口" + sourcePortName + "绑定变量" + sourceVariableName + "尚无值");
                continue;
            }
            requireValueType(targetVariableName, targetType, value);
            values.set(targetVariableName, value.deepCopy());
        }
        return values;
    }

    private JsonNode requiredNamed(JsonNode definitions, String name, String label) {
        for (JsonNode definition : iterable(definitions)) {
            if (name.equals(definition.path("name").asText())) return definition;
        }
        throw new IllegalStateException(label + "不存在: " + name);
    }

    private void requireValueType(String variableName, String dataType, JsonNode value) {
        boolean valid = switch (dataType) {
            case "INTEGER" -> value.isIntegralNumber();
            case "DOUBLE" -> value.isNumber();
            case "STRING" -> value.isTextual();
            case "BOOLEAN" -> value.isBoolean();
            case "JSON" -> value.isObject() || value.isArray();
            default -> false;
        };
        if (!valid) throw new IllegalStateException("端口目标变量" + variableName + "要求" + dataType);
    }

    void handleStateMachineSignal(StateMachineInterfaceSignalEvent event) {
        interfaceConnections.onStateMachineSignal(event);
    }

    private String nodeName(FlowNode node) {
        if (node == null || node.getFlowModelId() == null || node.getNodeIdRef() == null) return null;
        try {
            return workflowService.nodeName(node.getFlowModelId(), node.getNodeIdRef());
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private boolean isPollableTask(String status) {
        return "RUNNING".equals(status) || "TERMINATING".equals(status);
    }

    private void failTaskIfNodeFailed(Task task, TaskStep step) {
        if (!"FAILED".equals(step.getNodeStatus())) return;
        Task current = runtime.task(task.getId());
        if (current != null && ("RUNNING".equals(current.getTaskStatus()) || "PAUSED".equals(current.getTaskStatus()))) {
            runtime.failTask(current, "节点失败: " + step.getNodeIdRef());
        }
    }

    private List<TaskStep> pollableSteps(List<TaskStep> steps) {
        if (steps == null || steps.isEmpty()) return List.of();
        return steps.stream()
                .filter(step -> ACTIVE_NODE_STATES.contains(step.getNodeStatus())
                        || !runtime.pendingWorkflowEvents(step).isEmpty()
                        || (TERMINAL_NODE_STATES.contains(step.getNodeStatus())
                        && !terminalObservationSettled(step)))
                .toList();
    }

    private boolean terminalObservationSettled(TaskStep step) {
        JsonNode variableSpace = step.getVariableSpace();
        return variableSpace != null
                && variableSpace.path("_triggerStates")
                        .path(WorkflowTriggerState.TERMINAL_OBSERVED_KEY).asBoolean(false);
    }

    private String functionType(FlowNode node) {
        return node.getCapability() == null ? "" : node.getCapability().path("functionType").asText("");
    }

    private FlowNode nodeByRef(Long flowModelId, long nodeIdRef) {
        return workflowService.nodes(flowModelId).stream().filter(node -> node.getNodeIdRef() == nodeIdRef).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("流程节点不存在: " + nodeIdRef));
    }

    private JsonNode mergeVariables(Task task, TaskStep step) {
        ObjectNode result = JsonNodeSupport.objectNode();
        if (task.getTaskVariables() != null && task.getTaskVariables().isObject())
            task.getTaskVariables().fields()
                    .forEachRemaining(entry -> result.set(entry.getKey(), entry.getValue().deepCopy()));
        if (step.getVariableSpace() != null && step.getVariableSpace().isObject())
            step.getVariableSpace().fields()
                    .forEachRemaining(entry -> {
                        if (!entry.getKey().startsWith("_")) {
                            result.set(entry.getKey(), entry.getValue().deepCopy());
                        }
                    });
        return result;
    }

    private Iterable<JsonNode> iterable(JsonNode node) {
        return node != null && node.isArray() ? node : List.of();
    }

    record ActionRunResult(boolean waiting, String interfaceName, String signalName, ObjectNode variables) {
        private static ActionRunResult awaitingExternalSignal() {
            return new ActionRunResult(true, null, null, null);
        }

        private static ActionRunResult continueWithoutEmission() {
            return new ActionRunResult(false, null, null, null);
        }

        private static ActionRunResult emitted(String interfaceName, String signalName, ObjectNode variables) {
            return new ActionRunResult(false, interfaceName, signalName,
                    variables == null ? JsonNodeSupport.objectNode() : variables.deepCopy());
        }

        private boolean hasEmission() {
            return interfaceName != null && !interfaceName.isBlank();
        }
    }
}
