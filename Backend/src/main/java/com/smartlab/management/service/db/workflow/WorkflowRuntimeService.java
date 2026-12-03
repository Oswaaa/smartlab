package com.smartlab.management.service.db.workflow;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartlab.global.event.TaskLifecycleObservationEvent;
import com.smartlab.global.event.WorkflowNodeObservationEvent;
import com.smartlab.global.util.JsonNodeSupport;
import com.smartlab.engine.workflow.WorkflowExecutionLogs;
import com.smartlab.engine.workflow.WorkflowTriggerState;
import com.smartlab.engine.workflow.WorkflowInterfaceSnapshots;
import com.smartlab.engine.workflow.WorkflowPortSnapshots;
import com.smartlab.management.entity.workflow.FlowNode;
import com.smartlab.management.entity.workflow.Task;
import com.smartlab.management.entity.workflow.TaskExecutionKind;
import com.smartlab.management.entity.workflow.TaskStep;
import com.smartlab.management.mapper.workflow.FlowNodeMapper;
import com.smartlab.management.mapper.workflow.TaskMapper;
import com.smartlab.management.mapper.workflow.TaskStepMapper;
import com.smartlab.management.service.db.resource.adapter.VirtualLeaseService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
public class WorkflowRuntimeService {
    private static final Logger log = LoggerFactory.getLogger(WorkflowRuntimeService.class);
    private static final Set<String> ACTIVE_NODE_STATES = Set.of("PENDING", "RUNNING", "TERMINATING");
    private static final Set<String> TERMINAL_NODE_STATES = Set.of("SUCCEEDED", "FAILED", "TERMINATED");

    private final TaskMapper taskMapper;
    private final TaskStepMapper stepMapper;
    private final FlowNodeMapper flowNodeMapper;
    private final ExecutionLogService logService;
    private final ApplicationEventPublisher eventPublisher;
    private final WorkflowService workflowService;
    private final VirtualLeaseService virtualLeaseService;

    public WorkflowRuntimeService(TaskMapper taskMapper, TaskStepMapper stepMapper, FlowNodeMapper flowNodeMapper,
                                  ExecutionLogService logService, ApplicationEventPublisher eventPublisher) {
        this(taskMapper, stepMapper, flowNodeMapper, logService, eventPublisher, null, null);
    }

    public WorkflowRuntimeService(TaskMapper taskMapper, TaskStepMapper stepMapper, FlowNodeMapper flowNodeMapper,
                                  ExecutionLogService logService, ApplicationEventPublisher eventPublisher,
                                  WorkflowService workflowService) {
        this(taskMapper, stepMapper, flowNodeMapper, logService, eventPublisher, workflowService, null);
    }

    @Autowired
    public WorkflowRuntimeService(TaskMapper taskMapper, TaskStepMapper stepMapper, FlowNodeMapper flowNodeMapper,
                                  ExecutionLogService logService, ApplicationEventPublisher eventPublisher,
                                  WorkflowService workflowService, VirtualLeaseService virtualLeaseService) {
        this.taskMapper = taskMapper;
        this.stepMapper = stepMapper;
        this.flowNodeMapper = flowNodeMapper;
        this.logService = logService;
        this.eventPublisher = eventPublisher;
        this.workflowService = workflowService;
        this.virtualLeaseService = virtualLeaseService;
    }

    public List<Task> runningTasks() {
        return taskMapper.selectList(Wrappers.<Task>lambdaQuery()
                .in(Task::getTaskStatus, List.of("RUNNING", "TERMINATING"))
                .orderByAsc(Task::getId));
    }

    @Transactional(rollbackFor = Exception.class)
    public Task completeTerminationIfSettled(Long taskId) {
        Task task = taskMapper.selectById(taskId);
        if (task == null || !"TERMINATING".equals(task.getTaskStatus())) return task;
        Long activeCount = stepMapper.selectCount(Wrappers.<TaskStep>lambdaQuery()
                .eq(TaskStep::getTaskId, taskId).in(TaskStep::getNodeStatus, ACTIVE_NODE_STATES));
        if (activeCount != null && activeCount > 0) return task;
        task.setTaskStatus("TERMINATED");
        task.setEndTime(OffsetDateTime.now());
        task.setCurrentFlowNodeId(null);
        task.setCurrentNodeIdRef(null);
        taskMapper.updateById(task);
        logService.append("TASK", taskId, null, null, "WARN", "任务终止完成");
        publishTask(task);
        releaseSimulationLeases(task);
        return task;
    }

    public Task task(Long id) {
        return taskMapper.selectById(id);
    }

    public TaskStep step(Long id) {
        return stepMapper.selectById(id);
    }

    static String taskLifecycleEventId(Long taskId, String taskStatus) {
        return "task-lifecycle:" + taskId + ":" + taskStatus;
    }

    @Transactional(rollbackFor = Exception.class)
    public void ensureTaskLifecycleEvent(TaskStep step, Long taskId, String taskStatus) {
        if (step == null || step.getId() == null || taskId == null || isBlank(taskStatus)) return;
        String eventId = taskLifecycleEventId(taskId, taskStatus);
        if (hasEventOrAck(step.getVariableSpace(), eventId)) return;
        enqueueTaskLifecycleEvent(step, eventId, null, taskStatus);
    }

    @Transactional(rollbackFor = Exception.class)
    public void enqueueTaskLifecycleEvent(TaskStep step, String eventId, String beforeState, String afterState) {
        if (step == null || step.getId() == null || isBlank(afterState)) return;
        String effectiveEventId = isBlank(eventId) ? UUID.randomUUID().toString() : eventId;
        TaskStep updated = appendTaskLifecycleEventToStep(stepMapper, step, effectiveEventId, beforeState, afterState);
        if (updated != null) publishNode(updated);
    }

    static TaskStep appendTaskLifecycleEventToStep(TaskStepMapper stepMapper, TaskStep step,
                                                   String eventId, String beforeState, String afterState) {
        if (stepMapper == null || step == null || step.getId() == null || afterState == null || afterState.isBlank()) {
            return null;
        }
        TaskStep current = stepMapper.selectByIdForUpdate(step.getId());
        if (current == null) current = stepMapper.selectById(step.getId());
        if (current == null) current = step;
        ObjectNode variables = current.getVariableSpace() != null && current.getVariableSpace().isObject()
                ? (ObjectNode) current.getVariableSpace().deepCopy() : JsonNodeSupport.objectNode();
        if (hasEventOrAck(variables, eventId)) return null;
        ArrayNode events = variables.path("_workflowEvents").isArray()
                ? (ArrayNode) variables.path("_workflowEvents") : JsonNodeSupport.arrayNode();
        ObjectNode payload = JsonNodeSupport.objectNode();
        if (beforeState != null && !beforeState.isBlank()) payload.put("beforeState", beforeState);
        payload.put("afterState", afterState);
        events.addObject()
                .put("eventId", eventId)
                .put("eventType", "TASK_LIFECYCLE_CHANGED")
                .set("payload", payload);
        variables.set("_workflowEvents", events);
        current.setVariableSpace(variables);
        step.setVariableSpace(variables.deepCopy());
        stepMapper.updateById(current);
        return current;
    }

    private static boolean hasEventOrAck(JsonNode variables, String eventId) {
        if (variables == null || !variables.isObject() || eventId == null || eventId.isBlank()) return false;
        if (variables.path("_workflowEventAcks").path(eventId).asBoolean(false)) return true;
        JsonNode events = variables.path("_workflowEvents");
        if (events.isArray()) {
            for (JsonNode item : events) {
                if (eventId.equals(item.path("eventId").asText())) return true;
            }
        }
        return false;
    }

    public List<TaskStep> steps(Long taskId) {
        return stepMapper.selectList(Wrappers.<TaskStep>lambdaQuery()
                .eq(TaskStep::getTaskId, taskId).orderByAsc(TaskStep::getId));
    }

    public List<TaskStep> activeSteps(Long taskId) {
        return stepMapper.selectList(Wrappers.<TaskStep>lambdaQuery()
                .eq(TaskStep::getTaskId, taskId).in(TaskStep::getNodeStatus, ACTIVE_NODE_STATES)
                .orderByAsc(TaskStep::getId));
    }

    /**
     * 本轮要刷新的步骤：仍在推进的步骤，以及调度轮次提供的已结算步骤ID。
     * 刷新已结算步骤用于发现新写入的持久化接口事件。
     */
    public List<TaskStep> stepsForRound(Long taskId, Collection<Long> unobservedTerminalIds) {
        List<TaskStep> active = activeSteps(taskId);
        if (active == null) active = List.of();
        if (taskId == null || unobservedTerminalIds == null || unobservedTerminalIds.isEmpty()) return active;
        List<Long> ids = unobservedTerminalIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return active;
        List<TaskStep> extra = stepMapper.selectBatchIds(ids);
        if (extra == null || extra.isEmpty()) return active;
        Map<Long, TaskStep> merged = new LinkedHashMap<>();
        for (TaskStep step : active) {
            if (step != null && step.getId() != null) merged.put(step.getId(), step);
        }
        for (TaskStep step : extra) {
            if (step == null || step.getId() == null || !taskId.equals(step.getTaskId())) continue;
            merged.putIfAbsent(step.getId(), step);
        }
        return merged.values().stream()
                .sorted(Comparator.comparing(TaskStep::getId))
                .toList();
    }

    @Transactional(rollbackFor = Exception.class)
    public TaskStep createStep(Task task, FlowNode node, Long parentStepId, int depth, JsonNode input) {
        return createStep(task, node, parentStepId, depth, input, null);
    }

    @Transactional(rollbackFor = Exception.class)
    public TaskStep createStep(Task task, FlowNode node, Long parentStepId, int depth, JsonNode input,
                               Long parentExecutionNo) {
        var query = Wrappers.<TaskStep>lambdaQuery()
                .eq(TaskStep::getTaskId, task.getId())
                .eq(TaskStep::getFlowNodeId, node.getId())
                .eq(TaskStep::getStepDepth, depth);
        if (parentStepId == null) query.isNull(TaskStep::getParentStepId);
        else query.eq(TaskStep::getParentStepId, parentStepId);
        if (parentExecutionNo != null) {
            query.apply("variable_space ->> '_parentExecutionNo' = {0}", parentExecutionNo.toString());
        }
        TaskStep existing = stepMapper.selectOne(query);
        if (existing != null) return existing;
        TaskStep step = new TaskStep();
        step.setTaskId(task.getId());
        step.setFlowNodeId(node.getId());
        step.setNodeIdRef(node.getNodeIdRef());
        step.setParentStepId(parentStepId);
        step.setStepDepth(depth);
        step.setNodeStatus("PENDING");
        JsonNode inputSnapshot = WorkflowInterfaceSnapshots.initialize(node.getInterfaces(), "IN");
        if (input != null && !input.isNull()) {
            if (!input.isArray()) throw new IllegalArgumentException("节点输入接口快照必须是JSON数组");
            inputSnapshot = input.deepCopy();
        }
        step.setInterfaceInSnapshot(inputSnapshot);
        step.setInterfaceOutSnapshot(WorkflowInterfaceSnapshots.initialize(node.getInterfaces(), "OUT"));
        step.setPortInSnapshot(WorkflowPortSnapshots.initialize(node.getPorts(), "IN"));
        step.setPortOutSnapshot(WorkflowPortSnapshots.initialize(node.getPorts(), "OUT"));
        ObjectNode variableSpace = task.getTaskVariables() != null && task.getTaskVariables().isObject()
                ? (ObjectNode) task.getTaskVariables().deepCopy() : JsonNodeSupport.objectNode();
        if (parentExecutionNo != null) variableSpace.put("_parentExecutionNo", parentExecutionNo);
        if (node.getInVariables() != null && node.getInVariables().isArray()) {
            for (JsonNode declaration : node.getInVariables()) {
                String name = declaration.path("name").asText("").trim();
                if (!name.isBlank() && declaration.has("initialValue") && !variableSpace.has(name)) {
                    variableSpace.set(name, declaration.get("initialValue").deepCopy());
                }
            }
        }
        step.setVariableSpace(variableSpace);
        stepMapper.insert(step);
        enqueueLifecycleEvent(step, "NODE_CREATED", null, "PENDING");
        enqueueInitialVariablesEvent(step, node.getInVariables(), variableSpace);
        logService.append("TASK", task.getId(), step.getId(), null, "INFO",
                WorkflowExecutionLogs.nodeCreated(nodeName(node), node.getNodeIdRef()));
        publishNode(step);
        return step;
    }

    @Transactional(rollbackFor = Exception.class)
    public void startStep(Task task, TaskStep step) {
        if (!"PENDING".equals(step.getNodeStatus())) return;
        TaskStep target = loadStepForUpdate(step);
        if (!"PENDING".equals(target.getNodeStatus())) return;
        requireLifecycleTransition(target, "RUNNING");
        target.setNodeStatus("RUNNING");
        beginExecution(target, OffsetDateTime.now());
        stepMapper.updateById(target);
        enqueueLifecycleEvent(target, "NODE_LIFECYCLE_CHANGED", "PENDING", "RUNNING");
        if (target != step) copyLifecycleState(target, step);
        task.setCurrentFlowNodeId(target.getFlowNodeId());
        task.setCurrentNodeIdRef(rootNodeIdRef(target));
        taskMapper.updateById(task);
        logService.append("TASK", task.getId(), step.getId(), null, "INFO", "节点开始执行: " + step.getNodeIdRef());
        publishNode(step);
    }

    public List<TaskStep> pollableSteps(Long taskId) {
        return pollableSteps(steps(taskId));
    }

    public List<TaskStep> pollableSteps(List<TaskStep> steps) {
        if (steps == null || steps.isEmpty()) return List.of();
        return steps.stream()
                .filter(step -> ACTIVE_NODE_STATES.contains(step.getNodeStatus())
                        || (step.getVariableSpace() != null
                        && step.getVariableSpace().path("_workflowEvents").isArray()
                        && !step.getVariableSpace().path("_workflowEvents").isEmpty())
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

    @Transactional(rollbackFor = Exception.class)
    public void transitionNodeLifecycle(Task task, TaskStep step, FlowNode node, String targetState) {
        if (task == null || step == null || node == null || targetState == null || targetState.isBlank()) {
            throw new IllegalArgumentException("节点生命周期更新上下文不完整");
        }
        TaskStep target = loadStepForUpdate(step);
        if (!node.getId().equals(target.getFlowNodeId())) {
            throw new IllegalArgumentException("任务步骤与生命周期节点不匹配");
        }
        if (targetState.equals(target.getNodeStatus())) return;
        String fromState = target.getNodeStatus();
        requireLifecycleTransition(target, node, targetState);
        OffsetDateTime now = OffsetDateTime.now();
        target.setNodeStatus(targetState);
        if ("RUNNING".equals(targetState)) {
            beginExecution(target, now);
        } else if (TERMINAL_NODE_STATES.contains(targetState)) {
            target.setEndTime(now);
            if (target.getStartTime() != null) {
                target.setDurationMs(now.toInstant().toEpochMilli()
                        - target.getStartTime().toInstant().toEpochMilli());
            }
        }
        stepMapper.updateById(target);
        enqueueLifecycleEvent(target, "NODE_LIFECYCLE_CHANGED", fromState, targetState);
        if (target != step) copyLifecycleState(target, step);
        if ("RUNNING".equals(targetState)) {
            task.setCurrentFlowNodeId(target.getFlowNodeId());
            task.setCurrentNodeIdRef(rootNodeIdRef(target));
            taskMapper.updateById(task);
        }
        logService.append("TASK", task.getId(), target.getId(), null, "INFO",
                WorkflowExecutionLogs.lifecycleChanged(nodeName(node), node.getNodeIdRef(), fromState, target.getNodeStatus()));
        publishNode(target);
    }

    public void updateInputSnapshot(TaskStep step, JsonNode snapshot) {
        step.setInterfaceInSnapshot(snapshot);
        stepMapper.updateById(step);
        publishNode(step);
    }

    /** Persists the observational snapshot and a separate durable delivery event. */
    @Transactional(rollbackFor = Exception.class)
    public String receiveWorkflowEvent(TaskStep step, JsonNode snapshot, String interfaceName,
                                       String signalName, JsonNode payload, String eventId) {
        return receiveWorkflowEvent(step, snapshot, interfaceName, signalName, payload, eventId, null, 0);
    }

    @Transactional(rollbackFor = Exception.class)
    public String receiveWorkflowEvent(TaskStep step, JsonNode snapshot, String interfaceName,
                                       String signalName, JsonNode payload, String eventId,
                                       String loopId, int maxTraversals) {
        if (step == null || step.getId() == null || interfaceName == null || signalName == null) {
            throw new IllegalArgumentException("工作流接口事件上下文不完整");
        }
        TaskStep current = stepMapper.selectByIdForUpdate(step.getId());
        if (current == null) current = stepMapper.selectById(step.getId());
        if (current == null) current = step;
        String effectiveEventId = eventId == null || eventId.isBlank() ? UUID.randomUUID().toString() : eventId;
        ObjectNode variables = current.getVariableSpace() != null && current.getVariableSpace().isObject()
                ? (ObjectNode) current.getVariableSpace().deepCopy() : JsonNodeSupport.objectNode();
        ArrayNode events = variables.path("_workflowEvents").isArray()
                ? (ArrayNode) variables.path("_workflowEvents") : JsonNodeSupport.arrayNode();
        boolean duplicate = variables.path("_workflowEventAcks").path(effectiveEventId).asBoolean(false);
        for (JsonNode item : events) {
            if (effectiveEventId.equals(item.path("eventId").asText())) { duplicate = true; break; }
        }
        if (!duplicate) {
            if (loopId != null && !loopId.isBlank()
                    && !incrementLoopTraversal(variables, loopId, maxTraversals)) return null;
            ObjectNode event = events.addObject();
            event.put("eventId", effectiveEventId);
            event.put("eventType", "SIGNAL_RECEIVED");
            event.put("interfaceName", interfaceName);
            event.put("signalName", signalName);
            if (payload != null && payload.isObject()) event.set("payload", payload.deepCopy());
            if (loopId != null && !loopId.isBlank()) event.put("loopId", loopId);
            variables.set("_workflowEvents", events);
        }
        current.setInterfaceInSnapshot(snapshot);
        current.setVariableSpace(variables);
        stepMapper.updateById(current);
        step.setInterfaceInSnapshot(snapshot);
        step.setVariableSpace(variables.deepCopy());
        publishNode(current);
        return effectiveEventId;
    }

    public List<JsonNode> pendingWorkflowEvents(TaskStep step) {
        JsonNode events = step == null || step.getVariableSpace() == null
                ? null : step.getVariableSpace().path("_workflowEvents");
        if (events == null || !events.isArray()) return List.of();
        List<JsonNode> result = new java.util.ArrayList<>();
        events.forEach(event -> result.add(event.deepCopy()));
        return List.copyOf(result);
    }

    @Transactional(rollbackFor = Exception.class)
    public void acknowledgeWorkflowEvent(TaskStep step, String eventId) {
        if (step == null || step.getId() == null || eventId == null) return;
        TaskStep current = stepMapper.selectByIdForUpdate(step.getId());
        if (current == null) current = stepMapper.selectById(step.getId());
        if (current == null) return;
        ObjectNode variables = current.getVariableSpace() != null && current.getVariableSpace().isObject()
                ? (ObjectNode) current.getVariableSpace().deepCopy() : JsonNodeSupport.objectNode();
        JsonNode existing = variables.path("_workflowEvents");
        if (!existing.isArray()) return;
        ArrayNode remaining = JsonNodeSupport.arrayNode();
        existing.forEach(event -> {
            if (!eventId.equals(event.path("eventId").asText())) remaining.add(event.deepCopy());
        });
        variables.set("_workflowEvents", remaining);
        variables.with("_workflowEventAcks").put(eventId, true);
        if (variables.path("_workflowEventReceipts").isObject()) {
            ObjectNode receipts = (ObjectNode) variables.path("_workflowEventReceipts");
            String prefix = eventId + "::";
            List<String> staleKeys = new java.util.ArrayList<>();
            receipts.fieldNames().forEachRemaining(key -> {
                if (key.startsWith(prefix)) staleKeys.add(key);
            });
            staleKeys.forEach(receipts::remove);
            if (receipts.isEmpty()) variables.remove("_workflowEventReceipts");
        }
        current.setVariableSpace(variables);
        step.setVariableSpace(variables.deepCopy());
        stepMapper.updateById(current);
        publishNode(current);
    }

    /** Persists a new port-data arrival even when its value equals the prior execution's value. */
    @Transactional(rollbackFor = Exception.class)
    public void receivePortValueEvent(TaskStep step, String portName, String variableName,
                                      JsonNode value, String eventId) {
        if (step == null || step.getId() == null || isBlank(portName) || isBlank(variableName)
                || isBlank(eventId)) {
            throw new IllegalArgumentException("工作流端口数据事件上下文不完整");
        }
        TaskStep current = loadStepForUpdate(step);
        ObjectNode variables = current.getVariableSpace() != null && current.getVariableSpace().isObject()
                ? (ObjectNode) current.getVariableSpace().deepCopy() : JsonNodeSupport.objectNode();
        ArrayNode events = variables.path("_workflowEvents").isArray()
                ? (ArrayNode) variables.path("_workflowEvents") : JsonNodeSupport.arrayNode();
        boolean duplicate = variables.path("_workflowEventAcks").path(eventId).asBoolean(false);
        for (JsonNode item : events) {
            if (eventId.equals(item.path("eventId").asText())) {
                duplicate = true;
                break;
            }
        }
        if (!duplicate) {
            ObjectNode after = JsonNodeSupport.objectNode();
            if (value == null || value.isNull()) after.putNull(variableName);
            else after.set(variableName, value.deepCopy());
            ObjectNode payload = JsonNodeSupport.objectNode();
            payload.put("portName", portName);
            payload.put("variableName", variableName);
            payload.set("after", after);
            payload.putArray("changedPaths").add(variableName);
            events.addObject().put("eventId", eventId)
                    .put("eventType", "PORT_VALUE_RECEIVED")
                    .set("payload", payload);
            variables.set("_workflowEvents", events);
            current.setVariableSpace(variables);
            step.setVariableSpace(variables.deepCopy());
            stepMapper.updateById(current);
            publishNode(current);
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private boolean incrementLoopTraversal(ObjectNode variables, String loopId, int maxTraversals) {
        if (maxTraversals < 1) throw new IllegalArgumentException("循环返回次数必须是正整数");
        ObjectNode loopCounts = variables.with("_loopTraversalCounts");
        int traversals = loopCounts.path(loopId).asInt(0);
        if (traversals >= maxTraversals) return false;
        loopCounts.put(loopId, traversals + 1);
        return true;
    }


    private void enqueueLifecycleEvent(TaskStep step, String eventType, String beforeState, String afterState) {
        if (step == null || step.getId() == null) return;
        ObjectNode payload = JsonNodeSupport.objectNode();
        if (beforeState != null) payload.put("beforeState", beforeState);
        payload.put("afterState", afterState);
        appendWorkflowEvent(step, eventType, payload);
    }

    private void enqueueInitialVariablesEvent(TaskStep step, JsonNode declarations, ObjectNode variables) {
        if (declarations == null || !declarations.isArray()) return;
        ObjectNode after = JsonNodeSupport.objectNode();
        ArrayNode changedPaths = JsonNodeSupport.arrayNode();
        declarations.forEach(declaration -> {
            String name = declaration.path("name").asText("").trim();
            if (name.isBlank() || name.startsWith("_") || !variables.has(name)) return;
            after.set(name, variables.get(name).deepCopy());
            changedPaths.add(name);
        });
        if (changedPaths.isEmpty()) return;
        ObjectNode payload = JsonNodeSupport.objectNode();
        ObjectNode before = JsonNodeSupport.objectNode();
        changedPaths.forEach(path -> before.putNull(path.asText()));
        payload.set("before", before);
        payload.set("after", after);
        payload.set("changedPaths", changedPaths);
        appendWorkflowEvent(step, "VARIABLES_CHANGED", payload);
    }

    private void appendWorkflowEvent(TaskStep step, String eventType, JsonNode payload) {
        if (step == null || step.getId() == null) return;
        TaskStep current = stepMapper.selectByIdForUpdate(step.getId());
        if (current == null) current = step;
        ObjectNode variables = current.getVariableSpace() != null && current.getVariableSpace().isObject()
                ? (ObjectNode) current.getVariableSpace().deepCopy() : JsonNodeSupport.objectNode();
        ArrayNode events = variables.path("_workflowEvents").isArray()
                ? (ArrayNode) variables.path("_workflowEvents") : JsonNodeSupport.arrayNode();
        events.addObject().put("eventId", UUID.randomUUID().toString())
                .put("eventType", eventType).set("payload", payload == null
                        ? JsonNodeSupport.objectNode() : payload.deepCopy());
        variables.set("_workflowEvents", events);
        current.setVariableSpace(variables);
        step.setVariableSpace(variables.deepCopy());
        stepMapper.updateById(current);
    }

    @Transactional(rollbackFor = Exception.class)
    public void updateOutputSnapshot(TaskStep step, JsonNode snapshot) {
        TaskStep target = loadStepForUpdate(step);
        target.setInterfaceOutSnapshot(snapshot);
        stepMapper.updateById(target);
        if (target != step) {
            step.setInterfaceOutSnapshot(snapshot);
            if (target.getVariableSpace() != null) {
                step.setVariableSpace(target.getVariableSpace().deepCopy());
            }
        }
        publishNode(target);
    }

    public void updatePortInSnapshot(TaskStep step, JsonNode snapshot) {
        step.setPortInSnapshot(snapshot);
        stepMapper.updateById(step);
        publishNode(step);
    }

    public void updatePortOutSnapshot(TaskStep step, JsonNode snapshot) {
        step.setPortOutSnapshot(snapshot);
        stepMapper.updateById(step);
        publishNode(step);
    }

    @Transactional(rollbackFor = Exception.class)
    public void mergeVariableSpace(TaskStep step, JsonNode values) {
        if (values == null || !values.isObject() || values.isEmpty()) return;
        TaskStep current = loadStepForUpdate(step);
        ObjectNode merged = current.getVariableSpace() != null && current.getVariableSpace().isObject()
                ? (ObjectNode) current.getVariableSpace().deepCopy() : JsonNodeSupport.objectNode();
        if (alreadyContains(merged, values)) {
            step.setVariableSpace(merged.deepCopy());
            return;
        }
        ObjectNode before = merged.deepCopy();
        deepMerge(merged, values);
        ObjectNode beforeChanges = JsonNodeSupport.objectNode();
        ObjectNode afterChanges = JsonNodeSupport.objectNode();
        ArrayNode changedPaths = JsonNodeSupport.arrayNode();
        values.fieldNames().forEachRemaining(name -> {
            if (name.startsWith("_")) return;
            JsonNode oldValue = before.get(name);
            JsonNode newValue = merged.get(name);
            if (Objects.equals(oldValue, newValue)) return;
            if (oldValue == null) beforeChanges.putNull(name);
            else beforeChanges.set(name, oldValue.deepCopy());
            if (newValue == null) afterChanges.putNull(name);
            else afterChanges.set(name, newValue.deepCopy());
            changedPaths.add(name);
        });
        current.setVariableSpace(merged);
        step.setVariableSpace(merged.deepCopy());
        if (current.getId() != null) stepMapper.updateById(current);
        if (!changedPaths.isEmpty()) {
            ObjectNode payload = JsonNodeSupport.objectNode();
            payload.set("before", beforeChanges);
            payload.set("after", afterChanges);
            payload.set("changedPaths", changedPaths);
            appendWorkflowEvent(current, "VARIABLES_CHANGED", payload);
            if (current != step && current.getVariableSpace() != null) {
                step.setVariableSpace(current.getVariableSpace().deepCopy());
            }
        }
        publishNode(current);
    }

    public void appendStepLog(Task task, TaskStep step, String level, String message) {
        if (task == null || step == null) throw new IllegalArgumentException("任务步骤日志上下文不完整");
        logService.append("TASK", task.getId(), step.getId(), null, level, message);
    }

    @Transactional(rollbackFor = Exception.class)
    public void beginTerminationStep(TaskStep step) {
        TaskStep target = loadStepForUpdate(step);
        if ("TERMINATING".equals(target.getNodeStatus()) || TERMINAL_NODE_STATES.contains(target.getNodeStatus())) return;
        requireLifecycleTransition(target, "TERMINATING");
        String fromState = target.getNodeStatus();
        target.setNodeStatus("TERMINATING");
        stepMapper.updateById(target);
        enqueueLifecycleEvent(target, "NODE_LIFECYCLE_CHANGED", fromState, "TERMINATING");
        if (target != step) step.setNodeStatus(target.getNodeStatus());
        publishNode(target);
    }
    @Transactional(rollbackFor = Exception.class)
    public void completeStep(TaskStep step, JsonNode output) {
        if (finishStep(step, "SUCCEEDED", output)) {
            logService.append("TASK", step.getTaskId(), step.getId(), null, "INFO", "节点执行完成: " + step.getNodeIdRef());
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void failStep(TaskStep step, String reason) {
        if (finishStep(step, "FAILED", JsonNodeSupport.objectNode().put("reason", reason))) {
            logService.append("TASK", step.getTaskId(), step.getId(), null, "ERROR", "节点执行失败: " + step.getNodeIdRef() + ", " + reason);
            failTask(task(step.getTaskId()), reason);
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void terminateStep(TaskStep step, JsonNode output) {
        if (finishStep(step, "TERMINATED", output)) {
            logService.append("TASK", step.getTaskId(), step.getId(), null, "WARN", "节点终止完成: " + step.getNodeIdRef());
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void completeTask(Task task) {
        if (!"RUNNING".equals(task.getTaskStatus())) return;
        task.setTaskStatus("SUCCEEDED");
        task.setEndTime(OffsetDateTime.now());
        task.setCurrentFlowNodeId(null);
        task.setCurrentNodeIdRef(null);
        taskMapper.updateById(task);
        logService.append("TASK", task.getId(), null, null, "INFO", "任务执行成功");
        publishTask(task);
        releaseSimulationLeases(task);
    }

    @Transactional(rollbackFor = Exception.class)
    public void failTask(Task task, String reason) {
        if (task == null || !("RUNNING".equals(task.getTaskStatus())
                || "PAUSED".equals(task.getTaskStatus()))) return;
        task.setTaskStatus("FAILED");
        task.setEndTime(OffsetDateTime.now());
        task.setCurrentFlowNodeId(null);
        task.setCurrentNodeIdRef(null);
        taskMapper.updateById(task);
        logService.append("TASK", task.getId(), null, null, "ERROR", "任务执行失败: " + reason);
        publishTask(task);
        releaseSimulationLeases(task);
    }

    public List<TaskStep> runningDeviceSteps() {
        return stepMapper.selectList(Wrappers.<TaskStep>lambdaQuery()
                .in(TaskStep::getNodeStatus, "RUNNING", "TERMINATING")
                .orderByAsc(TaskStep::getId));
    }

    private void deepMerge(ObjectNode target, JsonNode values) {
        values.fields().forEachRemaining(entry -> {
            JsonNode existing = target.get(entry.getKey());
            if (existing != null && existing.isObject() && entry.getValue().isObject()) {
                deepMerge((ObjectNode) existing, entry.getValue());
            } else {
                target.set(entry.getKey(), entry.getValue().deepCopy());
            }
        });
    }

    private Long rootNodeIdRef(TaskStep step) {
        TaskStep current = step;
        while (current.getParentStepId() != null) {
            TaskStep parent = stepMapper.selectById(current.getParentStepId());
            if (parent == null) throw new IllegalStateException("子流程父步骤不存在: " + current.getParentStepId());
            current = parent;
        }
        return current.getNodeIdRef();
    }

    private TaskStep loadStepForUpdate(TaskStep fallback) {
        if (fallback == null || fallback.getId() == null) return fallback;
        TaskStep current = stepMapper.selectByIdForUpdate(fallback.getId());
        if (current == null) current = stepMapper.selectById(fallback.getId());
        return current == null ? fallback : current;
    }

    private boolean finishStep(TaskStep step, String status, JsonNode output) {
        TaskStep target = loadStepForUpdate(step);
        if (TERMINAL_NODE_STATES.contains(target.getNodeStatus())) return false;
        requireLifecycleTransition(target, status);
        String fromState = target.getNodeStatus();
        target.setNodeStatus(status);
        target.setEndTime(OffsetDateTime.now());
        if (output != null && output.isArray()) {
            target.setInterfaceOutSnapshot(output);
        } else if (target.getInterfaceOutSnapshot() == null || !target.getInterfaceOutSnapshot().isArray()) {
            target.setInterfaceOutSnapshot(JsonNodeSupport.arrayNode());
        }
        if (target.getStartTime() != null) {
            target.setDurationMs(target.getEndTime().toInstant().toEpochMilli() - target.getStartTime().toInstant().toEpochMilli());
        }
        stepMapper.updateById(target);
        enqueueLifecycleEvent(target, "NODE_LIFECYCLE_CHANGED", fromState, status);
        if (target != step) copyTerminalState(target, step);
        publishNode(target);
        return true;
    }

    private void requireLifecycleTransition(TaskStep step, String toState) {
        FlowNode node = flowNodeMapper.selectById(step.getFlowNodeId());
        if (node == null) throw new IllegalStateException("任务步骤引用的FLOW_NODE不存在: " + step.getFlowNodeId());
        requireLifecycleTransition(step, node, toState);
    }

    private void requireLifecycleTransition(TaskStep step, FlowNode node, String toState) {
        JsonNode lifecycle = node.getLifecycle();
        if (lifecycle == null || !lifecycle.isObject() || lifecycle.isEmpty()) return;
        String fromState = step.getNodeStatus();
        boolean sourceDeclared = false;
        for (JsonNode state : lifecycle.path("states")) if (fromState.equals(state.asText())) sourceDeclared = true;
        if (!sourceDeclared) throw new IllegalStateException("节点生命周期未声明当前状态: " + fromState);
        for (JsonNode transition : lifecycle.path("transitions")) {
            if (fromState.equals(transition.path("fromStateName").asText())
                    && toState.equals(transition.path("toStateName").asText())) return;
        }
        throw new IllegalStateException("节点生命周期不允许状态转移: " + fromState + "→" + toState);
    }
    private void copyLifecycleState(TaskStep source, TaskStep target) {
        target.setNodeStatus(source.getNodeStatus());
        target.setVariableSpace(source.getVariableSpace() == null ? null : source.getVariableSpace().deepCopy());
        target.setStartTime(source.getStartTime());
        target.setEndTime(source.getEndTime());
        target.setDurationMs(source.getDurationMs());
    }

    private void beginExecution(TaskStep step, OffsetDateTime now) {
        ObjectNode variables = step.getVariableSpace() != null && step.getVariableSpace().isObject()
                ? (ObjectNode) step.getVariableSpace().deepCopy() : JsonNodeSupport.objectNode();
        variables.put("_executionNo", variables.path("_executionNo").asLong(0L) + 1L);
        step.setVariableSpace(variables);
        step.setStartTime(now);
        step.setEndTime(null);
        step.setDurationMs(null);
    }
    private void copyTerminalState(TaskStep source, TaskStep target) {
        target.setNodeStatus(source.getNodeStatus());
        target.setEndTime(source.getEndTime());
        target.setDurationMs(source.getDurationMs());
        target.setInterfaceOutSnapshot(source.getInterfaceOutSnapshot());
    }

    private String nodeName(FlowNode node) {
        if (node == null) return null;
        if (workflowService != null && node.getFlowModelId() != null && node.getNodeIdRef() != null) {
            try {
                return workflowService.nodeName(node.getFlowModelId(), node.getNodeIdRef());
            } catch (RuntimeException ignored) {
                // Fall through to the capability / ref label.
            }
        }
        JsonNode capability = node.getCapability();
        if (capability != null && capability.path("nodeName").isTextual()) {
            String name = capability.path("nodeName").asText("");
            if (!name.isBlank()) return name;
        }
        return null;
    }

    private boolean alreadyContains(JsonNode existing, JsonNode values) {
        if (existing == null || !existing.isObject() || values == null || !values.isObject()) return false;
        var fields = values.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            JsonNode current = existing.get(entry.getKey());
            if (current == null) return false;
            if (current.isObject() && entry.getValue().isObject()) {
                if (!alreadyContains(current, entry.getValue())) return false;
            } else if (!current.equals(entry.getValue())) {
                return false;
            }
        }
        return true;
    }

    private void publishNode(TaskStep step) {
        FlowNode node = flowNodeMapper.selectById(step.getFlowNodeId());
        if (node == null) return;
        eventPublisher.publishEvent(new WorkflowNodeObservationEvent(step.getTaskId(), node.getFlowModelId(),
                step.getNodeIdRef(), step.getId(), step.getNodeStatus(),
                step.getVariableSpace() == null ? JsonNodeSupport.objectNode() : step.getVariableSpace().deepCopy(), Instant.now()));
    }

    private void publishTask(Task task) {
        eventPublisher.publishEvent(new TaskLifecycleObservationEvent(task.getId(), task.getTaskStatus(), Instant.now()));
    }

    private void releaseSimulationLeases(Task task) {
        if (virtualLeaseService == null || task == null || task.getId() == null) {
            return;
        }
        if (!TaskExecutionKind.isSimulation(task)) {
            return;
        }
        try {
            virtualLeaseService.releaseForTask(task.getId());
        } catch (RuntimeException error) {
            log.warn("模拟任务释放虚拟点租约失败: taskId={}", task.getId(), error);
        }
    }
}
