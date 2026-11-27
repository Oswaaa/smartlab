package com.smartlab.management.service.db.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.smartlab.engine.constraint.ConstraintExpressionEvaluator;
import com.smartlab.engine.workflow.WorkflowAssignmentExpression;
import com.smartlab.engine.workflow.WorkflowConditionEvaluator;
import com.smartlab.engine.workflow.WorkflowDefinitionCompiler;
import com.smartlab.engine.workflow.WorkflowTriggerSemantics;
import com.smartlab.engine.workflow.WorkflowTriggerState;
import com.smartlab.engine.workflow.action.WorkflowActionDefinition;
import com.smartlab.global.contract.WorkflowNodeFunctionType;
import com.smartlab.global.contract.WorkflowNodeType;
import com.smartlab.global.util.JsonNodeSupport;
import com.smartlab.management.dto.workflow.WorkflowIssue;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Executes workflow trigger semantics over isolated in-memory path states. */
@Component
public class WorkflowTriggerPathSimulator {
    private static final int MAX_UNKNOWN_FORKS_PER_EVENT = 4096;

    private final WorkflowConditionEvaluator conditionEvaluator;
    private final WorkflowTriggerSemantics triggerSemantics = new WorkflowTriggerSemantics();
    private final ConstraintExpressionEvaluator expressionEvaluator;

    public WorkflowTriggerPathSimulator(WorkflowConditionEvaluator conditionEvaluator,
                                        ConstraintExpressionEvaluator expressionEvaluator) {
        this.conditionEvaluator = conditionEvaluator;
        this.expressionEvaluator = expressionEvaluator;
    }

    public SimulationResult simulate(WorkflowDefinitionCompiler.CompiledWorkflow workflow, int stateBudget) {
        return simulate(workflow, stateBudget, Map.of());
    }

    SimulationResult simulate(WorkflowDefinitionCompiler.CompiledWorkflow workflow, int stateBudget,
                              Map<Long, String> deviceOutcomes) {
        return simulate(workflow, stateBudget, deviceOutcomes, null);
    }

    SimulationResult simulate(WorkflowDefinitionCompiler.CompiledWorkflow workflow, int stateBudget,
                              Map<Long, String> deviceOutcomes, SimulationContext context) {
        if (workflow == null || stateBudget <= 0) {
            return new SimulationResult(false, false, List.of(), List.of(), List.of(), List.of(issue(
                    "SIM_TRIGGER_INPUT", "", "触发器路径校验缺少流程或有效的状态预算", "重新提交流程后重试")));
        }
        WorkflowPathState initial = initialState(workflow, deviceOutcomes, context);
        initial.pendingEvents.add(new WorkflowPathEvent(WorkflowPathEvent.Type.LIFECYCLE,
                workflow.startNodeIdRef(), null, null, null, null, "PENDING", List.of()));
        Deque<WorkflowPathState> pending = new ArrayDeque<>();
        pending.add(initial);
        List<List<String>> successfulPaths = new ArrayList<>();
        List<List<String>> expectedFailurePaths = new ArrayList<>();
        List<List<String>> paths = new ArrayList<>();
        List<WorkflowIssue> issues = new ArrayList<>();
        int exploredStates = 0;

        while (!pending.isEmpty()) {
            WorkflowPathState state = pending.removeFirst();
            if (state.pendingEvents.isEmpty()) {
                finishPath(workflow, state, successfulPaths, expectedFailurePaths, paths, issues);
                continue;
            }
            if (++exploredStates > stateBudget) {
                issues.add(pathIssue("SIM_TRIGGER_BUDGET", state, workflow,
                        "触发器路径探索超过状态预算 " + stateBudget,
                        "增加校验预算，或为循环配置可达的退出条件"));
                paths.add(List.copyOf(state.trace));
                continue;
            }

            WorkflowPathEvent event = state.pendingEvents.removeFirst();
            state.currentNodeIdRef = event.nodeIdRef();
            String fingerprint = state.fingerprint(event, workflow);
            if (!state.visited.add(fingerprint)) {
                issues.add(pathIssue("SIM_TRIGGER_CYCLE", state, workflow,
                        "完整节点状态、变量和待处理信号重复，路径可能无限循环",
                        "增加有效的退出触发条件或检查循环计数更新"));
                paths.add(List.copyOf(state.trace));
                continue;
            }

            ForkResult forks = forkUnknownInputs(workflow, state, event);
            if (forks.issue() != null) {
                issues.add(pathIssue(forks.issue().code(), state, workflow,
                        forks.issue().message(), forks.issue().suggestion()));
                paths.add(List.copyOf(state.trace));
                continue;
            }
            for (WorkflowPathState fork : forks.states()) {
                WorkflowIssue failure = processEvent(workflow, fork, event);
                if (failure != null) {
                    issues.add(pathIssue(failure.code(), fork, workflow,
                            failure.message(), failure.suggestion()));
                    paths.add(List.copyOf(fork.trace));
                } else {
                    SubflowExpansion expansion = expandSubflow(workflow, fork, event, stateBudget);
                    if (expansion.issue() != null) {
                        issues.add(pathIssue(expansion.issue().code(), fork, workflow,
                                expansion.issue().message(), expansion.issue().suggestion()));
                        paths.add(List.copyOf(fork.trace));
                    } else {
                        pending.addAll(expansion.states());
                        expectedFailurePaths.addAll(expansion.expectedFailurePaths());
                        paths.addAll(expansion.expectedFailurePaths());
                        issues.addAll(expansion.issues());
                    }
                }
            }
        }
        boolean walkable = issues.stream().noneMatch(WorkflowIssue::blocking)
                && (!successfulPaths.isEmpty() || !expectedFailurePaths.isEmpty());
        boolean complete = issues.stream().noneMatch(issue -> issue.code().equals("SIM_TRIGGER_BUDGET")
                || issue.code().equals("SIM_TRIGGER_UNKNOWN"));
        return new SimulationResult(complete, walkable, successfulPaths, expectedFailurePaths, paths, issues);
    }

    private SubflowExpansion expandSubflow(WorkflowDefinitionCompiler.CompiledWorkflow workflow,
                                            WorkflowPathState state, WorkflowPathEvent event, int stateBudget) {
        JsonNode node = workflow.nodes().get(event.nodeIdRef());
        if (node == null || !WorkflowNodeType.SUBFLOW_NODE.name().equals(node.path("nodeType").asText())
                || event.type() != WorkflowPathEvent.Type.SIGNAL || !"ACTIVE".equals(event.signalName())
                || !"RUNNING".equals(state.nodes.get(event.nodeIdRef()).lifecycle)) {
            return SubflowExpansion.success(List.of(state));
        }
        SimulationContext context = state.simulationContext;
        long subflowId = node.path("subFlowModelId").asLong(0);
        if (context == null || context.subflowResolver() == null || subflowId <= 0) {
            return SubflowExpansion.failed(issue("SIM_TRIGGER_SUBFLOW", String.valueOf(event.nodeIdRef()),
                    workflow.nodeName(event.nodeIdRef()) + " 无法解析子流程定义", "为子流程节点指定可模拟的已保存流程"));
        }
        if (context.subflowStack().contains(subflowId)) {
            return SubflowExpansion.failed(issue("SIM_TRIGGER_SUBFLOW_CYCLE", String.valueOf(event.nodeIdRef()),
                    workflow.nodeName(event.nodeIdRef()) + " 引用了递归子流程 " + subflowId,
                    "移除子流程之间的递归引用"));
        }
        SubflowDefinition child;
        try {
            child = context.subflowResolver().resolve(subflowId);
        } catch (RuntimeException error) {
            return SubflowExpansion.failed(issue("SIM_TRIGGER_SUBFLOW", String.valueOf(event.nodeIdRef()),
                    workflow.nodeName(event.nodeIdRef()) + " 子流程加载失败：" + error.getMessage(),
                    "检查子流程是否存在且定义有效"));
        }
        if (child == null || child.workflow() == null) {
            return SubflowExpansion.failed(issue("SIM_TRIGGER_SUBFLOW", String.valueOf(event.nodeIdRef()),
                    workflow.nodeName(event.nodeIdRef()) + " 子流程定义不存在", "检查子流程 ID 与保存状态"));
        }
        Set<Long> stack = new LinkedHashSet<>(context.subflowStack());
        stack.add(subflowId);
        SimulationContext childContext = new SimulationContext(child.flowModelId(), child.interfaceConnections(),
                context.deviceProbe(), context.subflowResolver(), stack);
        SimulationResult childResult = simulate(child.workflow(), stateBudget, Map.of(), childContext);
        if (!childResult.complete() || !childResult.issues().stream().noneMatch(WorkflowIssue::blocking)) {
            WorkflowIssue childIssue = childResult.issues().stream().filter(WorkflowIssue::blocking).findFirst()
                    .orElse(issue("SIM_TRIGGER_SUBFLOW", String.valueOf(event.nodeIdRef()),
                            "子流程路径无法完整推演", "检查子流程触发器、设备探测和退出路径"));
            return SubflowExpansion.failed(issue("SIM_TRIGGER_SUBFLOW", String.valueOf(event.nodeIdRef()),
                    workflow.nodeName(event.nodeIdRef()) + " 子流程推演失败：" + childIssue.message(),
                    childIssue.suggestion()));
        }
        List<WorkflowPathState> continuations = new ArrayList<>();
        List<List<String>> expectedFailures = new ArrayList<>();
        for (List<String> childPath : childResult.successfulPaths()) {
            WorkflowPathState continuation = new WorkflowPathState(state);
            continuation.trace.addAll(childPath);
            continuation.pendingEvents.addLast(new WorkflowPathEvent(WorkflowPathEvent.Type.SIGNAL,
                    event.nodeIdRef(), "Interface_workflow_in", "SUBFLOW_COMPLETED",
                    JsonNodeSupport.objectNode(), null, null, List.of()));
            continuations.add(continuation);
        }
        for (List<String> childPath : childResult.expectedFailurePaths()) {
            WorkflowPathState failed = new WorkflowPathState(state);
            failed.trace.addAll(childPath);
            failed.nodes.get(event.nodeIdRef()).lifecycle = "FAILED";
            failed.pendingEvents.clear();
            expectedFailures.add(List.copyOf(failed.trace));
        }
        if (continuations.isEmpty() && expectedFailures.isEmpty()) {
            return SubflowExpansion.failed(issue("SIM_TRIGGER_SUBFLOW", String.valueOf(event.nodeIdRef()),
                    workflow.nodeName(event.nodeIdRef()) + " 子流程没有成功或明确失败的终点",
                    "检查子流程是否有 END 或明确失败终点"));
        }
        return new SubflowExpansion(continuations, expectedFailures, childResult.issues(), null);
    }

    private WorkflowPathState initialState(WorkflowDefinitionCompiler.CompiledWorkflow workflow,
                                           Map<Long, String> deviceOutcomes, SimulationContext context) {
        WorkflowPathState state = new WorkflowPathState();
        if (deviceOutcomes != null) state.deviceOutcomes.putAll(deviceOutcomes);
        state.simulationContext = context;
        for (Map.Entry<Long, JsonNode> entry : new TreeMap<>(workflow.nodes()).entrySet()) {
            JsonNode node = entry.getValue();
            String initialLifecycle = node.path("lifecycle").path("initialStateName").asText("PENDING");
            WorkflowPathState.NodeState nodeState = new WorkflowPathState.NodeState(initialLifecycle);
            nodeState.initializeVariables(node.path("internalVariables"));
            state.nodes.put(entry.getKey(), nodeState);
        }
        state.trace.add(workflow.nodeName(workflow.startNodeIdRef()));
        return state;
    }

    private ForkResult forkUnknownInputs(WorkflowDefinitionCompiler.CompiledWorkflow workflow,
                                         WorkflowPathState state, WorkflowPathEvent event) {
        JsonNode node = workflow.nodes().get(event.nodeIdRef());
        WorkflowPathState.NodeState nodeState = state.nodes.get(event.nodeIdRef());
        if (node == null || nodeState == null) {
            return ForkResult.failed(issue("SIM_TRIGGER_NODE", String.valueOf(event.nodeIdRef()),
                    "事件引用了不存在的流程节点", "重新编译流程后重试"));
        }
        Map<String, List<JsonNode>> sampleDomains = new LinkedHashMap<>();
        Set<String> unsupportedUnknowns = new LinkedHashSet<>();
        for (JsonNode interfaceNode : interfacesFor(node, event, nodeState.lifecycle)) {
            for (JsonNode trigger : arrayItems(interfaceNode.path("bindingTriggers"))) {
                JsonNode condition = trigger.path("condition");
                for (String object : condition.findValuesAsText("object")) {
                    if (isSystemObject(object)) continue;
                    String variableName = rootVariable(object);
                    JsonNode declaration = variableDeclaration(node, variableName);
                    if (declaration == null || nodeState.variables.has(variableName)) continue;
                    if (sampleDomains.containsKey(variableName) || unsupportedUnknowns.contains(variableName)) continue;
                    if (object.contains(".")) {
                        unsupportedUnknowns.add(variableName);
                        continue;
                    }
                    List<JsonNode> candidates = sampleDomain(node, variableName, declaration.path("dataType").asText(""));
                    if (candidates.isEmpty()) {
                        unsupportedUnknowns.add(variableName);
                    } else {
                        sampleDomains.put(variableName, candidates);
                    }
                }
            }
        }
        if (!unsupportedUnknowns.isEmpty()) {
            return ForkResult.failed(issue("SIM_TRIGGER_UNKNOWN", String.valueOf(event.nodeIdRef()),
                    "触发条件依赖没有初值或模拟输入的变量: " + String.join(", ", unsupportedUnknowns),
                    "为变量设置初值，或为其输入配置可模拟的有限值域"));
        }
        if (sampleDomains.isEmpty()) return ForkResult.success(List.of(state));

        long totalForks = 1;
        for (List<JsonNode> domain : sampleDomains.values()) {
            totalForks *= domain.size();
            if (totalForks > MAX_UNKNOWN_FORKS_PER_EVENT) {
                return ForkResult.failed(issue("SIM_TRIGGER_UNKNOWN", String.valueOf(event.nodeIdRef()),
                        "单个事件依赖的未知变量组合过多，无法完整枚举", "减少同时未知的输入变量或收敛触发条件阈值"));
            }
        }

        List<WorkflowPathState> forks = new ArrayList<>();
        forks.add(state);
        for (Map.Entry<String, List<JsonNode>> entry : sampleDomains.entrySet()) {
            String variable = entry.getKey();
            List<JsonNode> domain = entry.getValue();
            List<WorkflowPathState> next = new ArrayList<>(forks.size() * domain.size());
            for (WorkflowPathState current : forks) {
                for (JsonNode candidate : domain) {
                    WorkflowPathState forked = new WorkflowPathState(current);
                    forked.nodes.get(event.nodeIdRef()).variables.set(variable, candidate.deepCopy());
                    next.add(forked);
                }
            }
            forks = next;
        }
        List<String> sampledVariables = List.copyOf(sampleDomains.keySet());
        for (WorkflowPathState fork : forks) {
            ObjectNode changed = JsonNodeSupport.objectNode();
            WorkflowPathState.NodeState forkNode = fork.nodes.get(event.nodeIdRef());
            for (String variable : sampledVariables) {
                changed.set(variable, forkNode.variables.get(variable).deepCopy());
            }
            fork.pendingEvents.addLast(new WorkflowPathEvent(WorkflowPathEvent.Type.VARIABLES,
                    event.nodeIdRef(), null, null, changed, null, null, sampledVariables));
        }
        return ForkResult.success(forks);
    }

    private List<JsonNode> sampleDomain(JsonNode node, String variableName, String dataType) {
        if ("BOOLEAN".equals(dataType)) {
            return List.of(BooleanNode.TRUE, BooleanNode.FALSE);
        }
        List<JsonNode> variablePredicates = collectVariablePredicates(node, variableName);
        if (variablePredicates.isEmpty()) {
            return List.of();
        }
        if ("INTEGER".equals(dataType)) {
            return sampleIntegerDomain(variableName, variablePredicates);
        }
        if ("DOUBLE".equals(dataType)) {
            return sampleDoubleDomain(variableName, variablePredicates);
        }
        if ("STRING".equals(dataType)) {
            return sampleStringDomain(variableName, variablePredicates);
        }
        return List.of();
    }

    private List<JsonNode> collectVariablePredicates(JsonNode node, String variableName) {
        List<JsonNode> result = new ArrayList<>();
        for (JsonNode interfaceNode : arrayItems(node.path("interfaces"))) {
            for (JsonNode trigger : arrayItems(interfaceNode.path("bindingTriggers"))) {
                for (JsonNode predicate : predicates(trigger.path("condition"))) {
                    if (variableName.equals(predicate.path("object").asText("").trim())) {
                        result.add(predicate);
                    }
                }
            }
        }
        return result;
    }

    private List<JsonNode> sampleIntegerDomain(String variableName, List<JsonNode> variablePredicates) {
        TreeSet<BigDecimal> thresholds = extractNumericThresholds(variablePredicates);
        if (thresholds.isEmpty()) return List.of();
        TreeSet<BigInteger> points = new TreeSet<>();
        for (BigDecimal threshold : thresholds) {
            BigInteger floor = threshold.setScale(0, RoundingMode.FLOOR).toBigInteger();
            BigInteger ceil = threshold.setScale(0, RoundingMode.CEILING).toBigInteger();
            points.add(floor.subtract(BigInteger.ONE));
            points.add(floor);
            points.add(ceil);
            points.add(ceil.add(BigInteger.ONE));
        }
        BigInteger previous = null;
        List<BigInteger> midpoints = new ArrayList<>();
        for (BigInteger current : points) {
            if (previous != null && current.subtract(previous).compareTo(BigInteger.ONE) > 0) {
                midpoints.add(previous.add(current).divide(BigInteger.TWO));
            }
            previous = current;
        }
        points.addAll(midpoints);
        List<JsonNode> candidates = new ArrayList<>(points.size());
        for (BigInteger point : points) {
            candidates.add(integerNode(point));
        }
        return deduplicateByPredicateSignature(variableName, variablePredicates, candidates);
    }

    private List<JsonNode> sampleDoubleDomain(String variableName, List<JsonNode> variablePredicates) {
        TreeSet<BigDecimal> thresholds = extractNumericThresholds(variablePredicates);
        if (thresholds.isEmpty()) return List.of();
        List<BigDecimal> sorted = new ArrayList<>(thresholds);
        List<BigDecimal> points = new ArrayList<>();
        points.add(sorted.get(0).subtract(BigDecimal.ONE));
        for (int i = 0; i < sorted.size(); i++) {
            BigDecimal current = sorted.get(i);
            points.add(current);
            if (i + 1 < sorted.size()) {
                points.add(current.add(sorted.get(i + 1)).divide(BigDecimal.valueOf(2)));
            }
        }
        points.add(sorted.get(sorted.size() - 1).add(BigDecimal.ONE));
        List<JsonNode> candidates = new ArrayList<>(points.size());
        for (BigDecimal point : points) {
            candidates.add(decimalNode(point));
        }
        return deduplicateByPredicateSignature(variableName, variablePredicates, candidates);
    }

    private TreeSet<BigDecimal> extractNumericThresholds(List<JsonNode> variablePredicates) {
        TreeSet<BigDecimal> thresholds = new TreeSet<>();
        for (JsonNode predicate : variablePredicates) {
            String operator = predicate.path("operator").asText("").trim();
            JsonNode threshold = predicate.get("threshold");
            if (threshold == null || threshold.isNull()) return new TreeSet<>();
            switch (operator) {
                case ">", "<", ">=", "<=", "=", "!=" -> {
                    if (!threshold.isNumber()) return new TreeSet<>();
                    thresholds.add(threshold.decimalValue());
                }
                case "BETWEEN" -> {
                    if (!threshold.isArray() || threshold.size() != 2
                            || !threshold.get(0).isNumber() || !threshold.get(1).isNumber()) {
                        return new TreeSet<>();
                    }
                    thresholds.add(threshold.get(0).decimalValue());
                    thresholds.add(threshold.get(1).decimalValue());
                }
                case "IN" -> {
                    if (!threshold.isArray() || threshold.isEmpty()) return new TreeSet<>();
                    for (JsonNode item : threshold) {
                        if (!item.isNumber()) return new TreeSet<>();
                        thresholds.add(item.decimalValue());
                    }
                }
                default -> {
                    return new TreeSet<>();
                }
            }
        }
        return thresholds;
    }

    private List<JsonNode> sampleStringDomain(String variableName, List<JsonNode> variablePredicates) {
        LinkedHashSet<String> literals = new LinkedHashSet<>();
        for (JsonNode predicate : variablePredicates) {
            String operator = predicate.path("operator").asText("").trim();
            JsonNode threshold = predicate.get("threshold");
            if (threshold == null || threshold.isNull()) return List.of();
            switch (operator) {
                case "=", "!=" -> {
                    if (!threshold.isTextual()) return List.of();
                    literals.add(threshold.asText());
                }
                case "IN" -> {
                    if (!threshold.isArray() || threshold.isEmpty()) return List.of();
                    for (JsonNode item : threshold) {
                        if (!item.isTextual()) return List.of();
                        literals.add(item.asText());
                    }
                }
                default -> {
                    return List.of();
                }
            }
        }
        if (literals.isEmpty()) return List.of();
        List<JsonNode> candidates = new ArrayList<>(literals.size() + 1);
        for (String literal : literals) {
            candidates.add(TextNode.valueOf(literal));
        }
        candidates.add(TextNode.valueOf(freshOtherString(literals)));
        return deduplicateByPredicateSignature(variableName, variablePredicates, candidates);
    }

    private String freshOtherString(Set<String> literals) {
        String candidate = "__OTHER__";
        int suffix = 1;
        while (literals.contains(candidate)) {
            candidate = "__OTHER_" + suffix++ + "__";
        }
        return candidate;
    }

    private List<JsonNode> deduplicateByPredicateSignature(String variableName, List<JsonNode> variablePredicates,
                                                           List<JsonNode> candidates) {
        Map<List<Boolean>, JsonNode> unique = new LinkedHashMap<>();
        for (JsonNode candidate : candidates) {
            ObjectNode probe = JsonNodeSupport.objectNode();
            probe.set(variableName, candidate);
            List<Boolean> signature = new ArrayList<>(variablePredicates.size());
            for (JsonNode predicate : variablePredicates) {
                signature.add(conditionEvaluator.evaluate(predicate, probe));
            }
            unique.putIfAbsent(signature, candidate);
        }
        return List.copyOf(unique.values());
    }

    private JsonNode integerNode(BigInteger value) {
        if (value.compareTo(BigInteger.valueOf(Long.MIN_VALUE)) >= 0
                && value.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) <= 0) {
            return JsonNodeSupport.MAPPER.getNodeFactory().numberNode(value.longValue());
        }
        return JsonNodeSupport.MAPPER.getNodeFactory().numberNode(value);
    }

    private JsonNode decimalNode(BigDecimal value) {
        BigDecimal normalized = value.compareTo(BigDecimal.ZERO) == 0
                ? BigDecimal.ZERO : value.stripTrailingZeros();
        if (normalized.scale() < 0) {
            normalized = normalized.setScale(0);
        }
        return JsonNodeSupport.MAPPER.getNodeFactory().numberNode(normalized);
    }

    private WorkflowIssue processEvent(WorkflowDefinitionCompiler.CompiledWorkflow workflow,
                                       WorkflowPathState state, WorkflowPathEvent event) {
        JsonNode node = workflow.nodes().get(event.nodeIdRef());
        WorkflowPathState.NodeState nodeState = state.nodes.get(event.nodeIdRef());
        if (node == null || nodeState == null) return issue("SIM_TRIGGER_NODE", String.valueOf(event.nodeIdRef()),
                "事件引用了不存在的流程节点", "重新编译流程后重试");

        if (event.type() == WorkflowPathEvent.Type.SIGNAL) {
            if ("ACTIVE".equals(event.signalName())) {
                String name = workflow.nodeName(event.nodeIdRef());
                state.trace.add(name);
            }
            ObjectNode signal = JsonNodeSupport.objectNode().put("signalName", event.signalName());
            if (event.payload() != null) signal.set("payload", event.payload());
            nodeState.interfaceSignals.put(event.interfaceName(), signal);
        }

        WorkflowIssue expressionIssue = applyNodeExpression(node, nodeState, event.nodeIdRef(), state);
        if (expressionIssue != null) return expressionIssue;
        ObjectNode eventVariables = nodeState.variables.deepCopy();
        String lifecycleAtEvent = event.afterState() == null ? nodeState.lifecycle : event.afterState();

        for (JsonNode interfaceNode : interfacesFor(node, event, nodeState.lifecycle)) {
            if (event.type() == WorkflowPathEvent.Type.ROUND) {
                WorkflowIssue roundIssue = runRoundTriggers(workflow, state, node, nodeState, interfaceNode,
                        eventVariables, lifecycleAtEvent);
                if (roundIssue != null) return roundIssue;
                continue;
            }
            ObjectNode snapshot = eventSnapshot(nodeState, event, interfaceNode, eventVariables, lifecycleAtEvent);
            List<JsonNode> matches = triggerSemantics.matchingTriggers(interfaceNode,
                    eventKind(event), true, true, event.changedPaths(), snapshot, conditionEvaluator);
            for (JsonNode trigger : matches) {
                WorkflowIssue actionIssue = runActions(workflow, state, node, nodeState, interfaceNode, trigger);
                if (actionIssue != null) return actionIssue;
            }
        }
        if (event.type() != WorkflowPathEvent.Type.ROUND
                && state.pendingEvents.stream().noneMatch(pending -> pending.type() == WorkflowPathEvent.Type.ROUND
                && pending.nodeIdRef() == event.nodeIdRef())) {
            state.pendingEvents.addLast(new WorkflowPathEvent(WorkflowPathEvent.Type.ROUND,
                    event.nodeIdRef(), null, null, null, null, null, List.of()));
        }
        return null;
    }

    private WorkflowIssue runRoundTriggers(WorkflowDefinitionCompiler.CompiledWorkflow workflow,
                                           WorkflowPathState state, JsonNode node,
                                           WorkflowPathState.NodeState nodeState, JsonNode interfaceNode,
                                           ObjectNode eventVariables, String lifecycleAtEvent) {
        String interfaceName = interfaceNode.path("name").asText("");
        ObjectNode snapshot = eventSnapshot(nodeState,
                new WorkflowPathEvent(WorkflowPathEvent.Type.ROUND, 0, null, null, null, null, null, List.of()),
                interfaceNode, eventVariables, lifecycleAtEvent);
        JsonNode triggers = interfaceNode.path("bindingTriggers");
        if (!triggers.isArray()) return null;
        for (int index = 0; index < triggers.size(); index++) {
            JsonNode trigger = triggers.get(index);
            JsonNode condition = trigger.path("condition");
            if (!triggerSemantics.eligible(condition, WorkflowTriggerSemantics.EventKind.ROUND,
                    true, true, List.of())) continue;
            String edgeKey = interfaceName + "::" + index;
            boolean previous = nodeState.triggerEdges.path(edgeKey).asBoolean(false);
            boolean current = conditionEvaluator.evaluate(condition, snapshot);
            if (current && !previous) {
                nodeState.triggerEdges.put(edgeKey, true);
                WorkflowIssue actionIssue = runActions(workflow, state, node, nodeState, interfaceNode, trigger);
                if (actionIssue != null) return actionIssue;
            } else if (!current && previous) {
                nodeState.triggerEdges.put(edgeKey, false);
            }
        }
        return null;
    }

    private WorkflowIssue runActions(WorkflowDefinitionCompiler.CompiledWorkflow workflow,
                                     WorkflowPathState state, JsonNode node,
                                     WorkflowPathState.NodeState nodeState, JsonNode interfaceNode,
                                     JsonNode trigger) {
        for (JsonNode actionNode : WorkflowTriggerState.actions(trigger)) {
            WorkflowActionDefinition action = WorkflowActionDefinition.from(actionNode);
            String updateType = action.payload().path("updateType").asText("");
            if ("UPDATE".equals(action.actionName())) {
                if ("NODE_LIFECYCLE".equals(updateType)) {
                    String target = action.payload().path("targetName").asText("");
                    WorkflowIssue transitionIssue = transitionLifecycle(workflow, state, node, nodeState, target);
                    if (transitionIssue != null) return transitionIssue;
                } else if ("INTERNAL_VARIABLE".equals(updateType)) {
                    WorkflowIssue updateIssue = updateVariable(workflow, state, node, nodeState, action.payload());
                    if (updateIssue != null) return updateIssue;
                } else {
                    return issue("SIM_TRIGGER_ACTION", String.valueOf(node.path("nodeIdRef").asLong()),
                            "不支持的UPDATE类型: " + updateType, "检查触发器动作配置");
                }
            } else if ("EMIT".equals(action.actionName())) {
                WorkflowIssue emitIssue = emit(workflow, state, node, nodeState, action.payload());
                if (emitIssue != null) return emitIssue;
            } else {
                return issue("SIM_TRIGGER_ACTION", String.valueOf(node.path("nodeIdRef").asLong()),
                        "不支持的触发器动作: " + action.actionName(), "检查触发器动作配置");
            }
        }
        return null;
    }

    private WorkflowIssue transitionLifecycle(WorkflowDefinitionCompiler.CompiledWorkflow workflow,
                                              WorkflowPathState state, JsonNode node,
                                              WorkflowPathState.NodeState nodeState, String target) {
        String from = nodeState.lifecycle;
        if (target.equals(from)) return null;
        boolean allowed = false;
        for (JsonNode transition : arrayItems(node.path("lifecycle").path("transitions"))) {
            if (from.equals(transition.path("fromStateName").asText())
                    && target.equals(transition.path("toStateName").asText())) {
                allowed = true;
                break;
            }
        }
        if (!allowed) return issue("SIM_TRIGGER_TRANSITION", String.valueOf(node.path("nodeIdRef").asLong()),
                workflow.nodeName(node.path("nodeIdRef").asLong()) + " 不允许生命周期转换 " + from + "→" + target,
                "为该节点声明对应生命周期转移");
        nodeState.lifecycle = target;
        state.pendingEvents.addLast(new WorkflowPathEvent(WorkflowPathEvent.Type.LIFECYCLE,
                node.path("nodeIdRef").asLong(), null, null, null, from, target, List.of()));
        return null;
    }

    private WorkflowIssue updateVariable(WorkflowDefinitionCompiler.CompiledWorkflow workflow,
                                        WorkflowPathState state, JsonNode node,
                                        WorkflowPathState.NodeState nodeState, JsonNode payload) {
        String name = payload.path("targetName").asText("");
        JsonNode before = nodeState.variables.get(name);
        JsonNode after;
        if (payload.has("value")) {
            after = payload.get("value").deepCopy();
        } else {
            String expression = payload.path("valueExpression").asText("");
            try {
                after = expressionEvaluator.evaluateWorkflowValue(expression, variables(nodeState), Map.of(), Instant.now());
            } catch (RuntimeException error) {
                return issue("SIM_TRIGGER_EXPRESSION", String.valueOf(node.path("nodeIdRef").asLong()),
                        workflow.nodeName(node.path("nodeIdRef").asLong()) + ": " + error.getMessage(),
                        "为表达式引用的变量提供可模拟值");
            }
        }
        if (after == null || after.isNull()) return issue("SIM_TRIGGER_VARIABLE", String.valueOf(node.path("nodeIdRef").asLong()),
                "UPDATE没有产生变量 " + name + " 的值", "检查UPDATE的value或valueExpression");
        if (before == null || !before.equals(after)) {
            nodeState.variables.set(name, after.deepCopy());
            ObjectNode payloadAfter = JsonNodeSupport.objectNode().set(name, after.deepCopy());
            state.pendingEvents.addLast(new WorkflowPathEvent(WorkflowPathEvent.Type.VARIABLES,
                    node.path("nodeIdRef").asLong(), null, null, payloadAfter, null, null, List.of(name)));
        }
        return null;
    }

    private WorkflowIssue emit(WorkflowDefinitionCompiler.CompiledWorkflow workflow,
                               WorkflowPathState state, JsonNode node,
                               WorkflowPathState.NodeState nodeState, JsonNode payload) {
        String interfaceName = payload.path("targetInterfaceName").asText("");
        String signalName = payload.path("signalName").asText("");
        JsonNode targetInterface = interfaceByName(node, interfaceName);
        if (targetInterface == null || !"OUT".equals(targetInterface.path("direction").asText())) {
            return issue("SIM_TRIGGER_EMIT", String.valueOf(node.path("nodeIdRef").asLong()),
                    "EMIT目标接口不存在或不是OUT: " + interfaceName, "检查触发器输出接口");
        }
        ObjectNode signal = JsonNodeSupport.objectNode().put("signalName", signalName);
        nodeState.interfaceSignals.put(interfaceName, signal.deepCopy());
        String interfaceType = targetInterface.path("interfaceType").asText("");
        if ("STATE".equals(interfaceType)) {
            if ("WF_EXECUTE_START".equals(signalName)) {
                enqueueCommandState(state, node.path("nodeIdRef").asLong(), "SENT");
                enqueueCommandState(state, node.path("nodeIdRef").asLong(), "RUNNING");
                String outcome = state.deviceOutcomes.get(node.path("nodeIdRef").asLong());
                if (outcome == null && WorkflowNodeType.DEV_NODE.name().equals(node.path("nodeType").asText())) {
                    SimulationContext context = state.simulationContext;
                    if (context == null || context.deviceProbe() == null) {
                        return issue("SIM_TRIGGER_DEVICE_PROBE_REQUIRED", String.valueOf(node.path("nodeIdRef").asLong()),
                                workflow.nodeName(node.path("nodeIdRef").asLong())
                                        + " 需要临时设备状态机与 Adapter 探测，不能假定指令完成",
                                "通过工作流模拟服务执行设备节点探测");
                    }
                    DeviceProbeResult probe = context.deviceProbe().probe(context.flowModelId(), workflow,
                            context.interfaceConnections(), node.path("nodeIdRef").asLong(), node.deepCopy());
                    if (probe == null || probe.issue() != null) {
                        return probe == null ? issue("SIM_TRIGGER_DEVICE_PROBE_FAILED",
                                String.valueOf(node.path("nodeIdRef").asLong()),
                                "设备节点没有返回探测结果", "检查临时设备状态机与 Adapter 模拟器") : probe.issue();
                    }
                    outcome = probe.commandState();
                }
                if (outcome == null && !WorkflowNodeType.DEV_NODE.name().equals(node.path("nodeType").asText())) {
                    outcome = "COMPLETED";
                }
                if (outcome == null || !Set.of("COMPLETED", "FAILED", "ABORTED").contains(outcome)) {
                    return issue("SIM_TRIGGER_UNKNOWN", String.valueOf(node.path("nodeIdRef").asLong()),
                            "设备模拟结果未知: " + outcome, "将设备模拟结果设为 COMPLETED、FAILED 或 ABORTED");
                }
                enqueueCommandState(state, node.path("nodeIdRef").asLong(), outcome);
            } else if ("WF_EXECUTE_ABORT".equals(signalName)) {
                enqueueCommandState(state, node.path("nodeIdRef").asLong(), "ABORTED");
            }
            return null;
        }
        boolean routed = false;
        for (WorkflowDefinitionCompiler.Connection connection : workflow.outgoing(node.path("nodeIdRef").asLong())) {
            if (!interfaceName.equals(connection.sourceInterface())) continue;
            routed = true;
            state.pendingEvents.addLast(new WorkflowPathEvent(WorkflowPathEvent.Type.SIGNAL,
                    connection.targetNodeIdRef(), connection.targetInterface(), signalName,
                    JsonNodeSupport.objectNode(), null, null, List.of()));
        }
        if (!routed) return issue("SIM_TRIGGER_NO_ROUTE", String.valueOf(node.path("nodeIdRef").asLong()),
                workflow.nodeName(node.path("nodeIdRef").asLong()) + "." + interfaceName
                        + " 发出了 " + signalName + "，但没有连接到下游节点",
                "将输出接口连接到下一节点的输入接口");
        return null;
    }

    private void enqueueCommandState(WorkflowPathState state, long nodeIdRef, String stateName) {
        ObjectNode payload = JsonNodeSupport.objectNode().put("stateName", stateName);
        state.pendingEvents.addLast(new WorkflowPathEvent(WorkflowPathEvent.Type.SIGNAL,
                nodeIdRef, "Interface_state_in", "CMD_STATE", payload, null, null, List.of()));
    }

    private WorkflowIssue applyNodeExpression(JsonNode node, WorkflowPathState.NodeState nodeState,
                                              long nodeIdRef, WorkflowPathState state) {
        if (!WorkflowNodeType.FUNC_NODE.name().equals(node.path("nodeType").asText())) return null;
        String functionType = node.path("functionType").asText();
        if (!WorkflowNodeFunctionType.BRANCH.name().equals(functionType)
                && !WorkflowNodeFunctionType.AGGREGATE.name().equals(functionType)) return null;
        String source = node.path("capability").path("expression").asText("").trim();
        if (source.isBlank()) return null;
        WorkflowAssignmentExpression assignment;
        JsonNode value;
        try {
            assignment = WorkflowAssignmentExpression.parse(source);
            value = expressionEvaluator.evaluateWorkflowValue(assignment.valueExpression(),
                    variables(nodeState), Map.of(), Instant.now());
        } catch (RuntimeException error) {
            return issue("SIM_TRIGGER_EXPRESSION", String.valueOf(nodeIdRef),
                    node.path("name").asText("节点") + ": " + error.getMessage(),
                    "为节点表达式提供可模拟输入值");
        }
        JsonNode previous = nodeState.variables.get(assignment.targetName());
        if (previous == null || !previous.equals(value)) {
            nodeState.variables.set(assignment.targetName(), value.deepCopy());
            state.pendingEvents.addLast(new WorkflowPathEvent(WorkflowPathEvent.Type.VARIABLES,
                    nodeIdRef, null, null, JsonNodeSupport.objectNode().set(assignment.targetName(), value.deepCopy()),
                    null, null, List.of(assignment.targetName())));
        }
        return null;
    }

    private ObjectNode eventSnapshot(WorkflowPathState.NodeState nodeState, WorkflowPathEvent event,
                                     JsonNode interfaceNode, ObjectNode eventVariables, String lifecycleAtEvent) {
        ObjectNode snapshot = eventVariables.deepCopy();
        if (event.type() == WorkflowPathEvent.Type.VARIABLES && event.payload() != null
                && event.payload().isObject()) {
            event.payload().fields().forEachRemaining(entry -> snapshot.set(entry.getKey(), entry.getValue().deepCopy()));
        }
        snapshot.put("nodeLifecycleState", lifecycleAtEvent);
        snapshot.put("taskLifecycleState", "RUNNING");
        if (event.type() == WorkflowPathEvent.Type.SIGNAL) {
            snapshot.put("signalName", event.signalName());
            if (event.payload() != null) snapshot.set("payload", event.payload());
        } else {
            snapshot.remove("signalName");
            snapshot.remove("payload");
            ObjectNode eventContext = snapshot.putObject("event");
            eventContext.put("eventType", switch (event.type()) {
                case LIFECYCLE -> "NODE_LIFECYCLE_CHANGED";
                case VARIABLES -> "VARIABLES_CHANGED";
                case ROUND -> "ROUND";
                case SIGNAL -> "SIGNAL_RECEIVED";
            });
            if (event.beforeState() != null) eventContext.putObject("before").put("nodeLifecycleState", event.beforeState());
            if (event.afterState() != null) eventContext.putObject("after").put("nodeLifecycleState", event.afterState());
            if (event.payload() != null) eventContext.set("payload", event.payload());
        }
        String interfaceName = interfaceNode.path("name").asText("");
        ObjectNode lastSignal = nodeState.interfaceSignals.get(interfaceName);
        if (lastSignal != null && (event.type() == WorkflowPathEvent.Type.LIFECYCLE
                || event.type() == WorkflowPathEvent.Type.ROUND)) {
            snapshot.set("signalName", lastSignal.path("signalName").deepCopy());
            if (lastSignal.path("payload").isObject()) snapshot.set("payload", lastSignal.path("payload").deepCopy());
        }
        return snapshot;
    }

    private List<JsonNode> interfacesFor(JsonNode node, WorkflowPathEvent event, String lifecycle) {
        List<JsonNode> interfaces = new ArrayList<>();
        boolean terminal = Set.of("SUCCEEDED", "FAILED", "TERMINATED").contains(lifecycle);
        JsonNode declared = node.path("interfaces");
        if (!declared.isArray()) return interfaces;
        for (JsonNode item : declared) {
            if (event.type() == WorkflowPathEvent.Type.SIGNAL
                    && !event.interfaceName().equals(item.path("name").asText())) continue;
            if (event.type() == WorkflowPathEvent.Type.ROUND
                    && !"OUT".equals(item.path("direction").asText())) continue;
            interfaces.add(item);
        }
        if (event.type() == WorkflowPathEvent.Type.ROUND && !terminal) {
            for (JsonNode item : declared) {
                if ("IN".equals(item.path("direction").asText())) interfaces.add(item);
            }
        }
        return interfaces;
    }

    private boolean eligible(JsonNode condition, WorkflowPathEvent event) {
        WorkflowTriggerSemantics.EventKind kind = eventKind(event);
        return triggerSemantics.eligible(condition, kind, true, true, event.changedPaths());
    }

    private WorkflowTriggerSemantics.EventKind eventKind(WorkflowPathEvent event) {
        return switch (event.type()) {
            case SIGNAL -> WorkflowTriggerSemantics.EventKind.SIGNAL;
            case LIFECYCLE -> WorkflowTriggerSemantics.EventKind.LIFECYCLE;
            case VARIABLES -> WorkflowTriggerSemantics.EventKind.VARIABLES;
            case ROUND -> WorkflowTriggerSemantics.EventKind.ROUND;
        };
    }

    private List<JsonNode> arrayItems(JsonNode array) {
        if (array == null || !array.isArray()) return List.of();
        List<JsonNode> items = new ArrayList<>(array.size());
        array.forEach(items::add);
        return items;
    }

    private JsonNode interfaceByName(JsonNode node, String name) {
        for (JsonNode interfaceNode : arrayItems(node.path("interfaces"))) {
            if (name.equals(interfaceNode.path("name").asText())) return interfaceNode;
        }
        return null;
    }

    private JsonNode variableDeclaration(JsonNode node, String name) {
        for (JsonNode declaration : arrayItems(node.path("internalVariables"))) {
            if (name.equals(declaration.path("name").asText())) return declaration;
        }
        return null;
    }

    private boolean isSystemObject(String object) {
        return object.equals("nodeLifecycleState") || object.equals("taskLifecycleState")
                || object.equals("signalName") || object.equals("payload") || object.startsWith("payload.")
                || object.startsWith("event.") || object.startsWith("_");
    }

    private String rootVariable(String object) {
        int dot = object.indexOf('.');
        return dot < 0 ? object : object.substring(0, dot);
    }

    private Map<String, JsonNode> variables(WorkflowPathState.NodeState nodeState) {
        Map<String, JsonNode> values = new TreeMap<>();
        nodeState.variables.fields().forEachRemaining(entry -> values.put(entry.getKey(), entry.getValue()));
        return values;
    }

    private void finishPath(WorkflowDefinitionCompiler.CompiledWorkflow workflow, WorkflowPathState state,
                            List<List<String>> successfulPaths, List<List<String>> expectedFailurePaths,
                            List<List<String>> paths,
                            List<WorkflowIssue> issues) {
        WorkflowPathState.NodeState end = state.nodes.get(workflow.endNodeIdRef());
        Long failedNode = state.nodes.entrySet().stream()
                .filter(entry -> "FAILED".equals(entry.getValue().lifecycle)
                        || "TERMINATED".equals(entry.getValue().lifecycle))
                .map(Map.Entry::getKey).findFirst().orElse(null);
        if (failedNode != null) {
            WorkflowIssue expectedFailure = pathIssue("SIM_TRIGGER_EXPECTED_FAILURE", state, workflow,
                    workflow.nodeName(failedNode) + " 进入 " + state.nodes.get(failedNode).lifecycle
                            + "，该路径没有到达 END",
                    "这是明确的失败终点；该路径按预期失败记录，不代表流程运行成功");
            issues.add(new WorkflowIssue(expectedFailure.code(), expectedFailure.stage(), expectedFailure.path(),
                    expectedFailure.elementType(), expectedFailure.elementId(), false,
                    expectedFailure.message(), expectedFailure.suggestion()));
            List<String> path = List.copyOf(state.trace);
            expectedFailurePaths.add(path);
            paths.add(path);
        } else if (end != null && "SUCCEEDED".equals(end.lifecycle)) {
            List<String> path = List.copyOf(state.trace);
            successfulPaths.add(path);
            paths.add(path);
        } else {
            String[] diagnosis = diagnoseStall(workflow, state);
            issues.add(pathIssue("SIM_TRIGGER_STALLED", state, workflow, diagnosis[0], diagnosis[1]));
            paths.add(List.copyOf(state.trace));
        }
    }

    /**
     * 路径停住时定位卡住的节点并报告它当时的状态。
     *
     * <p>只报事实（节点、条件、计数、变量值、入边来源），不给改法：怎么改由改稿方依据这些事实判断。
     * 卡住的节点没有专门的描述时，退回原来的通用报告。
     */
    private String[] diagnoseStall(WorkflowDefinitionCompiler.CompiledWorkflow workflow, WorkflowPathState state) {
        Long aggregate = null;
        Long branch = null;
        Long activatedButIdle = null;
        for (Map.Entry<Long, WorkflowPathState.NodeState> entry : state.nodes.entrySet()) {
            JsonNode node = workflow.nodes().get(entry.getKey());
            if (node == null) continue;
            WorkflowPathState.NodeState nodeState = entry.getValue();
            String functionType = node.path("functionType").asText("");
            if ("RUNNING".equals(nodeState.lifecycle)) {
                if (aggregate == null && WorkflowNodeFunctionType.AGGREGATE.name().equals(functionType)) {
                    aggregate = entry.getKey();
                } else if (branch == null && WorkflowNodeFunctionType.BRANCH.name().equals(functionType)) {
                    branch = entry.getKey();
                }
            } else if (activatedButIdle == null && "PENDING".equals(nodeState.lifecycle)
                    && receivedActive(node, nodeState)) {
                activatedButIdle = entry.getKey();
            }
        }
        if (aggregate != null) return diagnoseAggregate(workflow, state, aggregate);
        if (branch != null) return diagnoseBranch(workflow, state, branch);
        if (activatedButIdle != null) {
            return new String[]{
                    workflow.nodeName(activatedButIdle) + " 的 IN 控制接口收到了 ACTIVE，生命周期仍为 PENDING，路径未到达 END",
                    null};
        }
        long blocked = state.currentNodeIdRef == 0 ? workflow.startNodeIdRef() : state.currentNodeIdRef;
        return new String[]{
                workflow.nodeName(blocked) + " 没有可处理的触发器事件，路径未到达 END",
                "检查触发器条件、动作以及输出接口连线"};
    }

    private String[] diagnoseAggregate(WorkflowDefinitionCompiler.CompiledWorkflow workflow, WorkflowPathState state,
                                       long nodeIdRef) {
        JsonNode node = workflow.nodes().get(nodeIdRef);
        WorkflowPathState.NodeState nodeState = state.nodes.get(nodeIdRef);
        String name = workflow.nodeName(nodeIdRef);
        int arrivedCount = nodeState.variables.path("aggregateCount").asInt(0);
        Integer required = aggregateThreshold(node);
        List<String> arrived = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (WorkflowDefinitionCompiler.Connection edge : workflow.incoming(nodeIdRef)) {
            String source = workflow.nodeName(edge.sourceNodeIdRef());
            String origin = branchOrigin(workflow, edge.sourceNodeIdRef(), edge.sourceInterface());
            String label = origin == null ? source : source + "（上游分支出口 " + origin + "）";
            if (nodeState.interfaceSignals.containsKey(edge.targetInterface())) arrived.add(label);
            else missing.add(label);
        }
        StringBuilder message = new StringBuilder("AGGREGATE 节点 ").append(name)
                .append(" 停在 RUNNING：出口条件 aggregateCount ").append(required == null ? "未找到门槛" : ">= " + required)
                .append("，本路径 aggregateCount = ").append(arrivedCount)
                .append("，共 ").append(arrived.size() + missing.size()).append(" 条控制入边");
        if (!arrived.isEmpty()) message.append("；本路径已到达：").append(String.join("、", arrived));
        if (!missing.isEmpty()) message.append("；本路径未到达：").append(String.join("、", missing));
        return new String[]{message.toString(), null};
    }

    private String[] diagnoseBranch(WorkflowDefinitionCompiler.CompiledWorkflow workflow, WorkflowPathState state,
                                    long nodeIdRef) {
        JsonNode node = workflow.nodes().get(nodeIdRef);
        WorkflowPathState.NodeState nodeState = state.nodes.get(nodeIdRef);
        List<String> exits = new ArrayList<>();
        Set<String> variables = new LinkedHashSet<>();
        for (JsonNode interfaceNode : arrayItems(node.path("interfaces"))) {
            if (!"OUT".equals(interfaceNode.path("direction").asText())) continue;
            List<String> conditions = new ArrayList<>();
            for (JsonNode trigger : arrayItems(interfaceNode.path("bindingTriggers"))) {
                String text = describeCondition(trigger.path("condition"), variables);
                if (!text.isBlank()) conditions.add(text);
            }
            if (!conditions.isEmpty()) {
                exits.add(interfaceNode.path("name").asText("") + "：" + String.join(" 或 ", conditions));
            }
        }
        List<String> values = new ArrayList<>();
        for (String variable : variables) {
            JsonNode value = nodeState.variables.get(variable);
            values.add(variable + "=" + (value == null || value.isNull() ? "无值"
                    : value.isTextual() ? value.asText() : value.toString()));
        }
        StringBuilder message = new StringBuilder("BRANCH 节点 ").append(workflow.nodeName(nodeIdRef))
                .append(" 停在 RUNNING：没有出口条件成立");
        if (!exits.isEmpty()) message.append("。出口条件：").append(String.join("；", exits));
        if (!values.isEmpty()) message.append("。当前变量值：").append(String.join("，", values));
        return new String[]{message.toString(), null};
    }

    private boolean receivedActive(JsonNode node, WorkflowPathState.NodeState nodeState) {
        for (JsonNode interfaceNode : arrayItems(node.path("interfaces"))) {
            if (!"IN".equals(interfaceNode.path("direction").asText())) continue;
            ObjectNode signal = nodeState.interfaceSignals.get(interfaceNode.path("name").asText(""));
            if (signal != null && "ACTIVE".equals(signal.path("signalName").asText())) return true;
        }
        return false;
    }

    private Integer aggregateThreshold(JsonNode node) {
        JsonNode out = interfaceByName(node, "Interface_workflow_out");
        if (out == null) return null;
        for (JsonNode trigger : arrayItems(out.path("bindingTriggers"))) {
            for (JsonNode predicate : predicates(trigger.path("condition"))) {
                if (!"aggregateCount".equals(predicate.path("object").asText())) continue;
                JsonNode threshold = predicate.path("threshold");
                if (!threshold.canConvertToInt() && !threshold.isTextual()) continue;
                int value = threshold.isTextual() ? parseIntOr(threshold.asText(), -1) : threshold.asInt();
                if (value < 0) continue;
                return ">".equals(predicate.path("operator").asText()) ? value + 1 : value;
            }
        }
        return null;
    }

    /** 沿控制入边向上找最近的 BRANCH，返回 "分支名.出口名"；找不到返回 null。 */
    private String branchOrigin(WorkflowDefinitionCompiler.CompiledWorkflow workflow, long sourceNodeIdRef,
                                String sourceInterface) {
        Deque<Long> queue = new ArrayDeque<>();
        Set<Long> seen = new LinkedHashSet<>();
        Map<Long, String> outletBySource = new TreeMap<>();
        outletBySource.put(sourceNodeIdRef, sourceInterface);
        queue.add(sourceNodeIdRef);
        while (!queue.isEmpty()) {
            long current = queue.removeFirst();
            if (!seen.add(current)) continue;
            JsonNode node = workflow.nodes().get(current);
            if (node != null && WorkflowNodeFunctionType.BRANCH.name().equals(node.path("functionType").asText(""))) {
                return workflow.nodeName(current) + "." + outletBySource.get(current);
            }
            for (WorkflowDefinitionCompiler.Connection edge : workflow.incoming(current)) {
                outletBySource.putIfAbsent(edge.sourceNodeIdRef(), edge.sourceInterface());
                queue.addLast(edge.sourceNodeIdRef());
            }
        }
        return null;
    }

    private String describeCondition(JsonNode condition, Set<String> variables) {
        List<String> parts = new ArrayList<>();
        for (JsonNode predicate : predicates(condition)) {
            String object = predicate.path("object").asText("");
            if (object.isBlank() || "nodeLifecycleState".equals(object)) continue;
            if (!isSystemObject(object) && !"aggregateCount".equals(object)) variables.add(rootVariable(object));
            JsonNode threshold = predicate.path("threshold");
            parts.add(object + " " + predicate.path("operator").asText("") + " "
                    + (threshold.isTextual() ? threshold.asText() : threshold.toString()));
        }
        return String.join(" 且 ", parts);
    }

    private List<JsonNode> predicates(JsonNode condition) {
        if (condition == null || condition.isMissingNode() || condition.isNull()) return List.of();
        if (condition.path("conditions").isArray()) return arrayItems(condition.path("conditions"));
        return List.of(condition);
    }

    private static int parseIntOr(String text, int fallback) {
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException error) {
            return fallback;
        }
    }

    private WorkflowIssue pathIssue(String code, WorkflowPathState state,
                                    WorkflowDefinitionCompiler.CompiledWorkflow workflow,
                                    String message, String suggestion) {
        String element = String.valueOf(state.currentNodeIdRef);
        return issue(code, element, message + "；路径：" + String.join(" → ", state.trace), suggestion);
    }

    private WorkflowIssue issue(String code, String elementId, String message, String suggestion) {
        return new WorkflowIssue(code, "SIMULATION", "trigger-path", "workflow", elementId,
                true, message, suggestion);
    }

    public record SimulationResult(boolean complete, boolean walkable,
                                   List<List<String>> successfulPaths, List<List<String>> expectedFailurePaths,
                                   List<List<String>> paths,
                                   List<WorkflowIssue> issues) {
        public SimulationResult {
            successfulPaths = successfulPaths == null ? List.of() : successfulPaths.stream().map(List::copyOf).toList();
            expectedFailurePaths = expectedFailurePaths == null ? List.of()
                    : expectedFailurePaths.stream().map(List::copyOf).toList();
            paths = paths == null ? List.of() : paths.stream().map(List::copyOf).toList();
            issues = issues == null ? List.of() : List.copyOf(issues);
        }
    }

    public record SimulationContext(Long flowModelId, JsonNode interfaceConnections,
                                    DeviceProbe deviceProbe, SubflowResolver subflowResolver,
                                    Set<Long> subflowStack) {
        public SimulationContext {
            interfaceConnections = interfaceConnections == null ? null : interfaceConnections.deepCopy();
            subflowStack = subflowStack == null ? Set.of() : Set.copyOf(subflowStack);
        }

        @Override
        public JsonNode interfaceConnections() {
            return interfaceConnections == null ? null : interfaceConnections.deepCopy();
        }
    }

    @FunctionalInterface
    public interface DeviceProbe {
        DeviceProbeResult probe(Long flowModelId, WorkflowDefinitionCompiler.CompiledWorkflow workflow,
                                JsonNode interfaceConnections, long nodeIdRef, JsonNode node);
    }

    public record DeviceProbeResult(String commandState, WorkflowIssue issue) {
        public static DeviceProbeResult completed() { return new DeviceProbeResult("COMPLETED", null); }
        public static DeviceProbeResult commandState(String state) { return new DeviceProbeResult(state, null); }
        public static DeviceProbeResult failed(WorkflowIssue issue) { return new DeviceProbeResult(null, issue); }
    }

    @FunctionalInterface
    public interface SubflowResolver {
        SubflowDefinition resolve(long flowModelId);
    }

    public record SubflowDefinition(long flowModelId, WorkflowDefinitionCompiler.CompiledWorkflow workflow,
                                   JsonNode interfaceConnections) {
        public SubflowDefinition {
            interfaceConnections = interfaceConnections == null ? null : interfaceConnections.deepCopy();
        }

        @Override
        public JsonNode interfaceConnections() {
            return interfaceConnections == null ? null : interfaceConnections.deepCopy();
        }
    }

    private record SubflowExpansion(List<WorkflowPathState> states, List<List<String>> expectedFailurePaths,
                                    List<WorkflowIssue> issues, WorkflowIssue issue) {
        private SubflowExpansion {
            states = states == null ? List.of() : List.copyOf(states);
            expectedFailurePaths = expectedFailurePaths == null ? List.of()
                    : expectedFailurePaths.stream().map(List::copyOf).toList();
            issues = issues == null ? List.of() : List.copyOf(issues);
        }

        static SubflowExpansion success(List<WorkflowPathState> states) {
            return new SubflowExpansion(states, List.of(), List.of(), null);
        }

        static SubflowExpansion failed(WorkflowIssue issue) {
            return new SubflowExpansion(List.of(), List.of(), List.of(), issue);
        }
    }

    private record ForkResult(List<WorkflowPathState> states, WorkflowIssue issue) {
        static ForkResult success(List<WorkflowPathState> states) { return new ForkResult(states, null); }
        static ForkResult failed(WorkflowIssue issue) { return new ForkResult(List.of(), issue); }
    }
}
