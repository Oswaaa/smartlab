package com.smartlab.management.service.db.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartlab.engine.constraint.ConstraintExpressionEvaluator;
import com.smartlab.engine.workflow.WorkflowConditionEvaluator;
import com.smartlab.engine.workflow.WorkflowDefinitionCompiler;
import com.smartlab.global.contract.WorkflowNodeSystemContract;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class WorkflowTriggerPathSimulatorTest {

    @Test
    void followsActivationAndLifecycleTriggersFromStartToEnd() {
        WorkflowDefinitionCompiler.CompiledWorkflow workflow = startToEnd();
        WorkflowTriggerPathSimulator simulator = new WorkflowTriggerPathSimulator(
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator());

        WorkflowTriggerPathSimulator.SimulationResult result = simulator.simulate(workflow, 100);

        assertThat(result.complete()).isTrue();
        assertThat(result.issues()).isEmpty();
        assertThat(result.successfulPaths()).containsExactly(List.of("start", "end"));
    }

    @Test
    void exploresBothValuesOfUnknownBooleanBranchWithoutSharingState() {
        WorkflowDefinitionCompiler.CompiledWorkflow workflow = booleanBranch();
        WorkflowTriggerPathSimulator simulator = new WorkflowTriggerPathSimulator(
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator());

        WorkflowTriggerPathSimulator.SimulationResult result = simulator.simulate(workflow, 200);

        assertThat(result.complete()).isTrue();
        assertThat(result.issues()).isEmpty();
        assertThat(result.successfulPaths()).hasSize(2);
        assertThat(result.successfulPaths()).anySatisfy(path -> assertThat(path)
                .contains("start", "branch", "trueMarker", "end"));
        assertThat(result.successfulPaths()).anySatisfy(path -> assertThat(path)
                .contains("start", "branch", "falseMarker", "end"));
    }

    @Test
    void reportsUnsupportedUnknownDomainAsInconclusive() {
        WorkflowDefinitionCompiler.CompiledWorkflow workflow = booleanBranch();
        ((ObjectNode) workflow.nodes().get(2L).path("internalVariables").get(0)).put("dataType", "INTEGER");
        WorkflowTriggerPathSimulator simulator = new WorkflowTriggerPathSimulator(
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator());

        WorkflowTriggerPathSimulator.SimulationResult result = simulator.simulate(workflow, 200);

        assertThat(result.complete()).isFalse();
        assertThat(result.walkable()).isFalse();
        assertThat(result.issues()).extracting(issue -> issue.code()).contains("SIM_TRIGGER_UNKNOWN");
    }

    @Test
    void followsOrdinaryCycleUntilCounterConditionExits() {
        WorkflowTriggerPathSimulator simulator = new WorkflowTriggerPathSimulator(
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator());

        WorkflowTriggerPathSimulator.SimulationResult result = simulator.simulate(counterLoop(), 500);

        assertThat(result.complete()).isTrue();
        assertThat(result.walkable()).isTrue();
        assertThat(result.issues()).isEmpty();
        assertThat(result.successfulPaths()).hasSize(1);
        assertThat(result.successfulPaths().get(0)).containsExactly(
                "start", "loop", "loop", "loop", "end");
    }

    @Test
    void detectsRepeatedExecutionStateInUnboundedOrdinaryCycle() {
        WorkflowTriggerPathSimulator simulator = new WorkflowTriggerPathSimulator(
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator());

        WorkflowTriggerPathSimulator.SimulationResult result = simulator.simulate(unboundedLoop(), 500);

        assertThat(result.walkable()).isFalse();
        assertThat(result.issues()).extracting(issue -> issue.code()).contains("SIM_TRIGGER_CYCLE");
    }

    @Test
    void simulatesDeviceCompletionInMemory() {
        WorkflowTriggerPathSimulator simulator = new WorkflowTriggerPathSimulator(
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator());

        WorkflowTriggerPathSimulator.SimulationResult result = simulator.simulate(deviceFlow(), 500);

        assertThat(result.walkable()).isTrue();
        assertThat(result.issues()).isEmpty();
        assertThat(result.successfulPaths()).containsExactly(List.of("start", "device", "end"));
    }

    @Test
    void treatsExplicitDeviceFailureAsExpectedTerminalButNotExecutionSuccess() {
        WorkflowTriggerPathSimulator simulator = new WorkflowTriggerPathSimulator(
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator());

        WorkflowTriggerPathSimulator.SimulationResult result = simulator.simulate(deviceFlow(), 500, Map.of(2L, "FAILED"));

        assertThat(result.walkable()).isTrue();
        assertThat(result.successfulPaths()).isEmpty();
        assertThat(result.expectedFailurePaths()).containsExactly(List.of("start", "device"));
        assertThat(result.issues()).extracting(issue -> issue.code()).contains("SIM_TRIGGER_EXPECTED_FAILURE");
        assertThat(result.issues()).filteredOn(issue -> issue.code().equals("SIM_TRIGGER_EXPECTED_FAILURE"))
                .allSatisfy(issue -> assertThat(issue.blocking()).isFalse());
    }

    @Test
    void reportsStateBudgetExhaustionAsInconclusive() {
        WorkflowTriggerPathSimulator simulator = new WorkflowTriggerPathSimulator(
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator());

        WorkflowTriggerPathSimulator.SimulationResult result = simulator.simulate(startToEnd(), 1);

        assertThat(result.complete()).isFalse();
        assertThat(result.walkable()).isFalse();
        assertThat(result.issues()).extracting(issue -> issue.code()).contains("SIM_TRIGGER_BUDGET");
    }

    @Test
    void aggregatesInputsThroughVariableEventsBeforeEmitting() {
        WorkflowTriggerPathSimulator simulator = new WorkflowTriggerPathSimulator(
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator());

        WorkflowTriggerPathSimulator.SimulationResult result = simulator.simulate(aggregateFlow(), 500);

        assertThat(result.walkable()).isTrue();
        assertThat(result.issues()).isEmpty();
        assertThat(result.successfulPaths()).containsExactly(List.of("start", "aggregate", "aggregate", "end"));
    }

    @Test
    void stalledAggregateReportsThresholdCountAndUpstreamBranchOutletsWithoutPrescribingAFix() {
        WorkflowTriggerPathSimulator simulator = new WorkflowTriggerPathSimulator(
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator());

        WorkflowTriggerPathSimulator.SimulationResult result = simulator.simulate(exclusiveBranchesIntoAggregate(2), 500);

        assertThat(result.walkable()).isFalse();
        assertThat(result.issues()).filteredOn(issue -> issue.code().equals("SIM_TRIGGER_STALLED"))
                .isNotEmpty()
                .allSatisfy(issue -> {
                    assertThat(issue.message()).contains("AGGREGATE 节点 merge", ">= 2", "aggregateCount = 1",
                            "共 2 条控制入边", "branch.closed_out", "branch.open_out");
                    assertThat(issue.suggestion()).isNull();
                });
    }

    @Test
    void exclusiveBranchesIntoAggregateWithThresholdOneWalk() {
        WorkflowTriggerPathSimulator simulator = new WorkflowTriggerPathSimulator(
                new WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator());

        WorkflowTriggerPathSimulator.SimulationResult result = simulator.simulate(exclusiveBranchesIntoAggregate(1), 500);

        assertThat(result.walkable()).isTrue();
        assertThat(result.successfulPaths()).hasSize(2);
    }

    private WorkflowDefinitionCompiler.CompiledWorkflow exclusiveBranchesIntoAggregate(int threshold) {
        ObjectNode start = node("START", "start", 1);
        ObjectNode branch = node("BRANCH", "branch", 2);
        branch.withArray("internalVariables").addObject()
                .put("name", "closed").put("dataType", "BOOLEAN");
        trigger(interfaceNamed(branch, "Interface_workflow_in"), condition("signalName", "=", "ACTIVE"),
                lifecycleAction("RUNNING"));
        ObjectNode trueOut = output(branch, "closed_out");
        trigger(trueOut, condition("closed", "=", true), emitAction("closed_out"));
        ObjectNode falseOut = output(branch, "open_out");
        trigger(falseOut, condition("closed", "=", false), emitAction("open_out"));

        ObjectNode moveDevice = device("move", 3);
        ObjectNode resetDevice = device("reset", 4);

        ObjectNode merge = node("AGGREGATE", "merge", 5);
        ObjectNode extraInput = merge.withArray("interfaces").addObject();
        extraInput.put("name", "Interface_workflow_in_1").put("direction", "IN").put("interfaceType", "WORKFLOW");
        extraInput.putArray("allowedSignals").add("ACTIVE");
        ObjectNode count = extraInput.putArray("bindingTriggers").addObject();
        count.set("condition", condition("signalName", "=", "ACTIVE"));
        ObjectNode increment = com.smartlab.global.util.JsonNodeSupport.objectNode();
        increment.put("actionName", "UPDATE").putObject("payload")
                .put("updateType", "INTERNAL_VARIABLE").put("targetName", "aggregateCount")
                .put("valueExpression", "aggregateCount + 1");
        count.set("action", increment);
        ObjectNode mergeOut = interfaceNamed(merge, "Interface_workflow_out");
        ObjectNode release = mergeOut.withArray("bindingTriggers").addObject();
        release.set("condition", and(condition("aggregateCount", ">=", threshold),
                condition("nodeLifecycleState", "=", "RUNNING")));
        release.putArray("actions").add(lifecycleAction("SUCCEEDED")).add(emitAction("Interface_workflow_out"));

        ObjectNode end = node("END", "end", 6);
        List<WorkflowDefinitionCompiler.Connection> edges = List.of(
                new WorkflowDefinitionCompiler.Connection(1L, "Interface_workflow_out", 2L, "Interface_workflow_in"),
                new WorkflowDefinitionCompiler.Connection(2L, "closed_out", 3L, "Interface_workflow_in"),
                new WorkflowDefinitionCompiler.Connection(2L, "open_out", 4L, "Interface_workflow_in"),
                new WorkflowDefinitionCompiler.Connection(3L, "Interface_workflow_out", 5L, "Interface_workflow_in"),
                new WorkflowDefinitionCompiler.Connection(4L, "Interface_workflow_out", 5L, "Interface_workflow_in_1"),
                new WorkflowDefinitionCompiler.Connection(5L, "Interface_workflow_out", 6L, "Interface_workflow_in"));
        Map<Long, JsonNode> nodes = Map.of(1L, start, 2L, branch, 3L, moveDevice, 4L, resetDevice, 5L, merge, 6L, end);
        return new WorkflowDefinitionCompiler.CompiledWorkflow(nodes,
                Map.of(1L, List.of(edges.get(0)), 2L, edges.subList(1, 3), 3L, List.of(edges.get(3)),
                        4L, List.of(edges.get(4)), 5L, List.of(edges.get(5))),
                Map.of(2L, List.of(edges.get(0)), 3L, List.of(edges.get(1)), 4L, List.of(edges.get(2)),
                        5L, List.of(edges.get(3), edges.get(4)), 6L, List.of(edges.get(5))),
                Map.of("start", 1L, "branch", 2L, "move", 3L, "reset", 4L, "merge", 5L, "end", 6L), 1L, 6L);
    }

    private ObjectNode device(String name, long nodeIdRef) {
        ObjectNode device = WorkflowNodeSystemContract.template("DEV_NODE", null);
        device.put("nodeIdRef", nodeIdRef).put("name", name).put("deviceModelId", 7);
        return device;
    }

    private WorkflowDefinitionCompiler.CompiledWorkflow startToEnd() {
        ObjectNode start = node("START", "start", 1);
        ObjectNode end = node("END", "end", 2);
        Map<Long, JsonNode> nodes = Map.of(1L, start, 2L, end);
        WorkflowDefinitionCompiler.Connection edge = new WorkflowDefinitionCompiler.Connection(
                1L, "Interface_workflow_out", 2L, "Interface_workflow_in");
        return new WorkflowDefinitionCompiler.CompiledWorkflow(nodes,
                Map.of(1L, List.of(edge)), Map.of(2L, List.of(edge)),
                Map.of("start", 1L, "end", 2L), 1L, 2L);
    }

    private WorkflowDefinitionCompiler.CompiledWorkflow booleanBranch() {
        ObjectNode start = node("START", "start", 1);
        ObjectNode branch = node("BRANCH", "branch", 2);
        branch.withArray("internalVariables").addObject()
                .put("name", "closed").put("dataType", "BOOLEAN");
        ObjectNode input = interfaceNamed(branch, "Interface_workflow_in");
        trigger(input, condition("signalName", "=", "ACTIVE"), lifecycleAction("RUNNING"));

        ObjectNode trueOut = output(branch, "closed_out");
        trigger(trueOut, condition("closed", "=", true), emitAction("closed_out"));
        ObjectNode falseOut = output(branch, "open_out");
        trigger(falseOut, condition("closed", "=", false), emitAction("open_out"));

        ObjectNode trueMarker = relay("trueMarker", 3);
        ObjectNode falseMarker = relay("falseMarker", 4);
        ObjectNode end = node("END", "end", 5);
        List<WorkflowDefinitionCompiler.Connection> edges = List.of(
                new WorkflowDefinitionCompiler.Connection(1L, "Interface_workflow_out", 2L, "Interface_workflow_in"),
                new WorkflowDefinitionCompiler.Connection(2L, "closed_out", 3L, "Interface_workflow_in"),
                new WorkflowDefinitionCompiler.Connection(2L, "open_out", 4L, "Interface_workflow_in"),
                new WorkflowDefinitionCompiler.Connection(3L, "relay_out", 5L, "Interface_workflow_in"),
                new WorkflowDefinitionCompiler.Connection(4L, "relay_out", 5L, "Interface_workflow_in"));
        Map<Long, JsonNode> nodes = Map.of(1L, start, 2L, branch, 3L, trueMarker, 4L, falseMarker, 5L, end);
        return new WorkflowDefinitionCompiler.CompiledWorkflow(nodes,
                Map.of(1L, List.of(edges.get(0)), 2L, edges.subList(1, 3),
                        3L, List.of(edges.get(3)), 4L, List.of(edges.get(4))),
                Map.of(2L, List.of(edges.get(0)), 3L, List.of(edges.get(1)), 4L, List.of(edges.get(2)),
                        5L, List.of(edges.get(3), edges.get(4))),
                Map.of("start", 1L, "branch", 2L, "trueMarker", 3L, "falseMarker", 4L, "end", 5L), 1L, 5L);
    }

    private WorkflowDefinitionCompiler.CompiledWorkflow counterLoop() {
        ObjectNode start = node("START", "start", 1);
        ObjectNode loop = loopNode(true);
        ObjectNode end = node("END", "end", 3);
        WorkflowDefinitionCompiler.Connection startEdge = new WorkflowDefinitionCompiler.Connection(
                1L, "Interface_workflow_out", 2L, "Interface_workflow_in");
        WorkflowDefinitionCompiler.Connection loopEdge = new WorkflowDefinitionCompiler.Connection(
                2L, "loop_out", 2L, "Interface_workflow_in");
        WorkflowDefinitionCompiler.Connection endEdge = new WorkflowDefinitionCompiler.Connection(
                2L, "finish_out", 3L, "Interface_workflow_in");
        return new WorkflowDefinitionCompiler.CompiledWorkflow(Map.of(1L, start, 2L, loop, 3L, end),
                Map.of(1L, List.of(startEdge), 2L, List.of(loopEdge, endEdge)),
                Map.of(2L, List.of(startEdge, loopEdge), 3L, List.of(endEdge)),
                Map.of("start", 1L, "loop", 2L, "end", 3L), 1L, 3L);
    }

    private WorkflowDefinitionCompiler.CompiledWorkflow unboundedLoop() {
        ObjectNode start = node("START", "start", 1);
        ObjectNode loop = node("BRANCH", "loop", 2);
        ObjectNode input = interfaceNamed(loop, "Interface_workflow_in");
        ObjectNode trigger = input.withArray("bindingTriggers").addObject();
        trigger.set("condition", condition("signalName", "=", "ACTIVE"));
        trigger.set("action", emitAction("loop_out"));
        output(loop, "loop_out");
        WorkflowDefinitionCompiler.Connection startEdge = new WorkflowDefinitionCompiler.Connection(
                1L, "Interface_workflow_out", 2L, "Interface_workflow_in");
        WorkflowDefinitionCompiler.Connection loopEdge = new WorkflowDefinitionCompiler.Connection(
                2L, "loop_out", 2L, "Interface_workflow_in");
        return new WorkflowDefinitionCompiler.CompiledWorkflow(Map.of(1L, start, 2L, loop),
                Map.of(1L, List.of(startEdge), 2L, List.of(loopEdge)),
                Map.of(2L, List.of(startEdge, loopEdge)), Map.of("start", 1L, "loop", 2L), 1L, 2L);
    }

    private WorkflowDefinitionCompiler.CompiledWorkflow deviceFlow() {
        ObjectNode start = node("START", "start", 1);
        ObjectNode device = WorkflowNodeSystemContract.template("DEV_NODE", null);
        device.put("nodeIdRef", 2).put("name", "device").put("deviceModelId", 7);
        ObjectNode end = node("END", "end", 3);
        WorkflowDefinitionCompiler.Connection startEdge = new WorkflowDefinitionCompiler.Connection(
                1L, "Interface_workflow_out", 2L, "Interface_workflow_in");
        WorkflowDefinitionCompiler.Connection endEdge = new WorkflowDefinitionCompiler.Connection(
                2L, "Interface_workflow_out", 3L, "Interface_workflow_in");
        return new WorkflowDefinitionCompiler.CompiledWorkflow(Map.of(1L, start, 2L, device, 3L, end),
                Map.of(1L, List.of(startEdge), 2L, List.of(endEdge)),
                Map.of(2L, List.of(startEdge), 3L, List.of(endEdge)),
                Map.of("start", 1L, "device", 2L, "end", 3L), 1L, 3L);
    }

    private WorkflowDefinitionCompiler.CompiledWorkflow aggregateFlow() {
        ObjectNode start = node("START", "start", 1);
        ObjectNode aggregate = node("AGGREGATE", "aggregate", 2);
        ObjectNode output = interfaceNamed(aggregate, "Interface_workflow_out");
        trigger(output, condition("aggregateCount", ">=", 2), emitAction("Interface_workflow_out"));
        ObjectNode end = node("END", "end", 3);
        WorkflowDefinitionCompiler.Connection input = new WorkflowDefinitionCompiler.Connection(
                1L, "Interface_workflow_out", 2L, "Interface_workflow_in");
        WorkflowDefinitionCompiler.Connection outputEdge = new WorkflowDefinitionCompiler.Connection(
                2L, "Interface_workflow_out", 3L, "Interface_workflow_in");
        return new WorkflowDefinitionCompiler.CompiledWorkflow(Map.of(1L, start, 2L, aggregate, 3L, end),
                Map.of(1L, List.of(input, input), 2L, List.of(outputEdge)),
                Map.of(2L, List.of(input, input), 3L, List.of(outputEdge)),
                Map.of("start", 1L, "aggregate", 2L, "end", 3L), 1L, 3L);
    }

    private ObjectNode loopNode(boolean bounded) {
        ObjectNode loop = node("BRANCH", "loop", 2);
        loop.withArray("internalVariables").addObject()
                .put("name", "count").put("dataType", "INTEGER").put("initialValue", 0);
        ObjectNode input = interfaceNamed(loop, "Interface_workflow_in");
        if (bounded) {
            ObjectNode continueTrigger = input.withArray("bindingTriggers").addObject();
            continueTrigger.set("condition", and(condition("signalName", "=", "ACTIVE"),
                    condition("count", "<", 2)));
            ArrayNode actions = continueTrigger.putArray("actions");
            actions.add(incrementAction());
            actions.add(emitAction("loop_out"));

            ObjectNode exitTrigger = input.withArray("bindingTriggers").addObject();
            exitTrigger.set("condition", and(condition("signalName", "=", "ACTIVE"),
                    condition("count", ">=", 2)));
            exitTrigger.set("action", emitAction("finish_out"));
        }
        output(loop, "loop_out");
        output(loop, "finish_out");
        return loop;
    }

    private ObjectNode relay(String name, long id) {
        ObjectNode relay = node("BRANCH", name, id);
        ObjectNode output = output(relay, "relay_out");
        trigger(output, condition("nodeLifecycleState", "=", "RUNNING"), emitAction("relay_out"));
        return relay;
    }

    private ObjectNode interfaceNamed(ObjectNode node, String name) {
        for (JsonNode item : node.path("interfaces")) {
            if (name.equals(item.path("name").asText())) return (ObjectNode) item;
        }
        throw new IllegalArgumentException("missing interface " + name);
    }

    private ObjectNode output(ObjectNode node, String name) {
        ObjectNode output = node.withArray("interfaces").addObject();
        output.put("name", name).put("direction", "OUT").put("interfaceType", "WORKFLOW");
        output.putArray("allowedSignals").add("ACTIVE");
        output.putArray("bindingTriggers");
        return output;
    }

    private void trigger(ObjectNode iface, ObjectNode condition, ObjectNode action) {
        ObjectNode trigger = iface.withArray("bindingTriggers").addObject();
        trigger.set("condition", condition);
        trigger.set("action", action);
    }

    private ObjectNode condition(String object, String operator, Object threshold) {
        ObjectNode condition = com.smartlab.global.util.JsonNodeSupport.objectNode();
        condition.put("object", object).put("operator", operator);
        if (threshold instanceof Boolean value) condition.put("threshold", value);
        else if (threshold instanceof Integer value) condition.put("threshold", value);
        else if (threshold instanceof Long value) condition.put("threshold", value);
        else if (threshold instanceof Double value) condition.put("threshold", value);
        else condition.put("threshold", String.valueOf(threshold));
        return condition;
    }

    private ObjectNode and(ObjectNode left, ObjectNode right) {
        ObjectNode condition = com.smartlab.global.util.JsonNodeSupport.objectNode();
        condition.put("logic", "AND").putArray("conditions").add(left).add(right);
        return condition;
    }

    private ObjectNode incrementAction() {
        ObjectNode action = com.smartlab.global.util.JsonNodeSupport.objectNode();
        action.put("actionName", "UPDATE").putObject("payload")
                .put("updateType", "INTERNAL_VARIABLE").put("targetName", "count")
                .put("valueExpression", "count + 1");
        return action;
    }

    private ObjectNode lifecycleAction(String target) {
        ObjectNode action = com.smartlab.global.util.JsonNodeSupport.objectNode();
        action.put("actionName", "UPDATE").putObject("payload")
                .put("updateType", "NODE_LIFECYCLE").put("targetName", target);
        return action;
    }

    private ObjectNode emitAction(String output) {
        ObjectNode action = com.smartlab.global.util.JsonNodeSupport.objectNode();
        action.put("actionName", "EMIT").putObject("payload")
                .put("targetInterfaceName", output).put("signalName", "ACTIVE");
        return action;
    }

    private ObjectNode node(String functionType, String name, long nodeIdRef) {
        ObjectNode node = WorkflowNodeSystemContract.template("FUNC_NODE", functionType);
        node.put("name", name);
        node.put("nodeType", "FUNC_NODE");
        node.put("functionType", functionType);
        node.put("nodeIdRef", nodeIdRef);
        return node;
    }
}
