package com.smartlab.management.service.db.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartlab.engine.workflow.WorkflowDefinitionCompiler;
import com.smartlab.global.util.JsonNodeSupport;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

final class WorkflowPathState {
    final Map<Long, NodeState> nodes = new LinkedHashMap<>();
    final Deque<WorkflowPathEvent> pendingEvents = new ArrayDeque<>();
    final List<String> trace = new ArrayList<>();
    final Set<String> visited = new LinkedHashSet<>();
    final Map<Long, String> deviceOutcomes = new LinkedHashMap<>();
    WorkflowTriggerPathSimulator.SimulationContext simulationContext;
    long currentNodeIdRef;

    WorkflowPathState() { }

    WorkflowPathState(WorkflowPathState source) {
        source.nodes.forEach((id, node) -> nodes.put(id, new NodeState(node)));
        pendingEvents.addAll(source.pendingEvents);
        trace.addAll(source.trace);
        visited.addAll(source.visited);
        deviceOutcomes.putAll(source.deviceOutcomes);
        simulationContext = source.simulationContext;
        currentNodeIdRef = source.currentNodeIdRef;
    }

    String fingerprint(WorkflowPathEvent event, WorkflowDefinitionCompiler.CompiledWorkflow workflow) {
        ObjectNode root = JsonNodeSupport.objectNode();
        ObjectNode nodeState = root.putObject("nodes");
        new TreeMap<>(nodes).forEach((id, node) -> {
            ObjectNode snapshot = nodeState.putObject(String.valueOf(id));
            snapshot.put("lifecycle", node.lifecycle);
            snapshot.set("variables", node.variables.deepCopy());
            snapshot.set("triggerEdges", node.triggerEdges.deepCopy());
            ObjectNode interfaces = snapshot.putObject("interfaces");
            new TreeMap<>(node.interfaceSignals).forEach((name, value) -> interfaces.set(name, value.deepCopy()));
        });
        var events = root.putArray("events");
        events.add(event.fingerprintPart());
        pendingEvents.forEach(pending -> events.add(pending.fingerprintPart()));
        return root.toString();
    }

    static final class NodeState {
        String lifecycle;
        final ObjectNode variables = JsonNodeSupport.objectNode();
        final ObjectNode triggerEdges = JsonNodeSupport.objectNode();
        final Map<String, ObjectNode> interfaceSignals = new LinkedHashMap<>();

        NodeState(String lifecycle) { this.lifecycle = lifecycle; }

        NodeState(NodeState source) {
            lifecycle = source.lifecycle;
            variables.setAll(source.variables.deepCopy());
            triggerEdges.setAll(source.triggerEdges.deepCopy());
            source.interfaceSignals.forEach((name, value) -> interfaceSignals.put(name, value.deepCopy()));
        }

        void initializeVariables(JsonNode declarations) {
            if (declarations == null || !declarations.isArray()) return;
            for (JsonNode declaration : declarations) {
                String name = declaration.path("name").asText("").trim();
                if (!name.isBlank() && declaration.has("initialValue") && !variables.has(name)) {
                    variables.set(name, declaration.get("initialValue").deepCopy());
                }
            }
        }
    }
}
