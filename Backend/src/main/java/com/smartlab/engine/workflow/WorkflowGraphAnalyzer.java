package com.smartlab.engine.workflow;

import com.smartlab.management.dto.workflow.WorkflowIssue;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Analyzes workflow reachability and optional legacy feedback-edge policies. */
@Component
public class WorkflowGraphAnalyzer {

    public Analysis analyze(List<String> nodeNames, List<Edge> edges, List<Loop> loops,
                            String start, String end) {
        List<WorkflowIssue> issues = new ArrayList<>();
        Set<String> nodes = new LinkedHashSet<>(nodeNames == null ? List.of() : nodeNames);
        if (nodes.size() != (nodeNames == null ? 0 : nodeNames.size())) {
            issues.add(issue("NODE_NAME_DUPLICATE", "nodes", "工作流节点名称重复"));
        }
        Map<String, Edge> edgesById = new LinkedHashMap<>();
        Map<String, List<Edge>> outgoing = adjacency(nodes);
        Map<String, List<Edge>> incoming = adjacency(nodes);
        for (Edge edge : edges == null ? List.<Edge>of() : edges) {
            if (edge == null || edge.id() == null || edge.id().isBlank()) {
                issues.add(issue("EDGE_ID_MISSING", "interfaceConnections", "执行连接缺少稳定标识"));
                continue;
            }
            if (edgesById.putIfAbsent(edge.id(), edge) != null) {
                issues.add(issue("EDGE_ID_DUPLICATE", edge.id(), "执行连接标识重复"));
                continue;
            }
            if (!nodes.contains(edge.source()) || !nodes.contains(edge.target())) {
                issues.add(issue("EDGE_NODE_UNKNOWN", edge.id(), "执行连接引用不存在的节点"));
                continue;
            }
            outgoing.get(edge.source()).add(edge);
            incoming.get(edge.target()).add(edge);
        }

        Map<String, Loop> loopsById = new LinkedHashMap<>();
        Set<String> feedbackIds = new LinkedHashSet<>();
        for (Loop loop : loops == null ? List.<Loop>of() : loops) {
            if (loop == null || loop.id() == null || loop.id().isBlank()) {
                issues.add(issue("LOOP_ID_MISSING", "interfaceConnections.loop", "循环缺少标识"));
                continue;
            }
            if (loopsById.putIfAbsent(loop.id(), loop) != null) {
                issues.add(issue("LOOP_ID_DUPLICATE", loop.id(), "循环标识重复"));
                continue;
            }
            if (loop.maxTraversals() < 1) {
                issues.add(issue("LOOP_LIMIT_INVALID", loop.id(), "循环返回次数必须是正整数"));
            }
            if (!nodes.contains(loop.header())) {
                issues.add(issue("LOOP_HEADER_UNKNOWN", loop.id(), "循环入口节点不存在"));
            }
            for (String edgeId : loop.backEdgeIds() == null ? Set.<String>of() : loop.backEdgeIds()) {
                Edge edge = edgesById.get(edgeId);
                if (edge == null) {
                    issues.add(issue("LOOP_EDGE_UNKNOWN", edgeId, "声明的循环返回边不存在"));
                    continue;
                }
                if (!loop.id().equals(edge.loopId())) {
                    issues.add(issue("LOOP_EDGE_ID_MISMATCH", edgeId, "返回边和循环标识不一致"));
                }
                if (!loop.header().equals(edge.target())) {
                    issues.add(issue("LOOP_HEADER_MISMATCH", edgeId, "循环返回边必须指向声明的入口节点"));
                }
                feedbackIds.add(edgeId);
            }
        }
        for (Edge edge : edgesById.values()) {
            if (edge.loopId() != null && !loopsById.containsKey(edge.loopId())) {
                issues.add(issue("LOOP_POLICY_MISSING", edge.id(), "循环返回边引用了未声明的循环"));
            }
        }

        Set<String> reachable = walk(start, outgoing, false, Set.of());
        Set<String> canReachEnd = walk(end, incoming, true, Set.of());
        for (String node : nodes) {
            if (!reachable.contains(node)) issues.add(issue("NODE_UNREACHABLE", node, "节点无法从 START 到达"));
            if (!canReachEnd.contains(node)) issues.add(issue("NODE_CANNOT_REACH_END", node, "节点没有可到达 END 的路径"));
        }

        List<Set<String>> components = stronglyConnectedComponents(nodes, outgoing);
        Map<String, Set<String>> loopNodes = new LinkedHashMap<>();
        Set<String> coveredLoopIds = new HashSet<>();
        for (Set<String> component : components) {
            List<Edge> internal = edgesById.values().stream()
                    .filter(edge -> component.contains(edge.source()) && component.contains(edge.target()))
                    .toList();
            boolean cyclic = component.size() > 1
                    || internal.stream().anyMatch(edge -> edge.source().equals(edge.target()));
            if (!cyclic) continue;

            Set<String> owningLoops = new LinkedHashSet<>();
            for (String edgeId : feedbackIds) {
                Edge edge = edgesById.get(edgeId);
                if (edge != null && component.contains(edge.source()) && component.contains(edge.target())) {
                    owningLoops.add(edge.loopId());
                }
            }
            // Ordinary NODE_TO_NODE cycles are valid. Trigger conditions and node
            // lifecycle transitions control whether the runtime emits another signal.
            if (owningLoops.isEmpty()) continue;
            if (owningLoops.size() != 1 || owningLoops.contains(null)) {
                issues.add(issue("UNDECLARED_CYCLE", String.join(",", component),
                        "每个循环必须属于唯一一个显式声明的循环策略"));
                continue;
            }
            String loopId = owningLoops.iterator().next();
            Loop loop = loopsById.get(loopId);
            if (loop == null) continue;
            coveredLoopIds.add(loopId);
            loopNodes.put(loopId, Set.copyOf(component));
            boolean componentOwnsOnlyOneLoop = feedbackIds.stream()
                    .map(edgesById::get)
                    .filter(edge -> edge != null && component.contains(edge.source()) && component.contains(edge.target()))
                    .allMatch(edge -> loopId.equals(edge.loopId()));
            if (!componentOwnsOnlyOneLoop) {
                issues.add(issue("UNSUPPORTED_LOOP_SHAPE", loopId, "第一版不支持嵌套或交叠循环"));
            }
            Set<String> externalEntries = new LinkedHashSet<>();
            for (String node : component) {
                for (Edge edge : incoming.getOrDefault(node, List.of())) {
                    if (!component.contains(edge.source()) && !feedbackIds.contains(edge.id())) externalEntries.add(node);
                }
            }
            if (externalEntries.size() > 1 || (!externalEntries.isEmpty() && !externalEntries.contains(loop.header()))) {
                issues.add(issue("LOOP_MULTIPLE_ENTRY", loopId, "循环必须只有一个外部入口，且该入口必须是 header"));
            }
            if (component.stream().noneMatch(canReachEnd::contains)) {
                issues.add(issue("LOOP_NO_EXIT", loopId, "循环体没有可到达 END 的退出路径"));
            }
            if (loop.backEdgeIds() == null || loop.backEdgeIds().isEmpty()) {
                issues.add(issue("LOOP_FEEDBACK_MISSING", loopId, "循环策略至少需要一条返回边"));
            }
        }
        for (Loop loop : loopsById.values()) {
            if (!coveredLoopIds.contains(loop.id())) {
                issues.add(issue("LOOP_EDGE_NOT_CYCLIC", loop.id(), "声明的反馈边不在一个实际循环中"));
            }
        }

        List<String> topological = topologicalOrder(nodes, outgoing, feedbackIds);
        return new Analysis(issues.isEmpty(), List.copyOf(issues), Map.copyOf(loopNodes),
                List.copyOf(topological), Set.copyOf(reachable), Set.copyOf(canReachEnd),
                components.stream().map(Set::copyOf).toList());
    }

    private Map<String, List<Edge>> adjacency(Set<String> nodes) {
        Map<String, List<Edge>> result = new LinkedHashMap<>();
        nodes.forEach(node -> result.put(node, new ArrayList<>()));
        return result;
    }

    private Set<String> walk(String start, Map<String, List<Edge>> adjacency, boolean reverse, Set<String> ignoredEdges) {
        if (start == null || !adjacency.containsKey(start)) return Set.of();
        Set<String> visited = new LinkedHashSet<>();
        ArrayDeque<String> queue = new ArrayDeque<>();
        visited.add(start);
        queue.add(start);
        while (!queue.isEmpty()) {
            String current = queue.removeFirst();
            for (Edge edge : adjacency.getOrDefault(current, List.of())) {
                if (ignoredEdges.contains(edge.id())) continue;
                String next = reverse ? edge.source() : edge.target();
                if (visited.add(next)) queue.addLast(next);
            }
        }
        return visited;
    }

    private List<Set<String>> stronglyConnectedComponents(Set<String> nodes, Map<String, List<Edge>> outgoing) {
        Map<String, Integer> index = new HashMap<>();
        Map<String, Integer> low = new HashMap<>();
        ArrayDeque<String> stack = new ArrayDeque<>();
        Set<String> onStack = new HashSet<>();
        List<Set<String>> result = new ArrayList<>();
        int[] nextIndex = {0};
        for (String node : nodes) {
            if (!index.containsKey(node)) connect(node, outgoing, index, low, stack, onStack, result, nextIndex);
        }
        return result;
    }

    private void connect(String node, Map<String, List<Edge>> outgoing, Map<String, Integer> index,
                         Map<String, Integer> low, ArrayDeque<String> stack, Set<String> onStack,
                         List<Set<String>> result, int[] nextIndex) {
        index.put(node, nextIndex[0]);
        low.put(node, nextIndex[0]++);
        stack.push(node);
        onStack.add(node);
        for (Edge edge : outgoing.getOrDefault(node, List.of())) {
            String next = edge.target();
            if (!index.containsKey(next)) {
                connect(next, outgoing, index, low, stack, onStack, result, nextIndex);
                low.put(node, Math.min(low.get(node), low.get(next)));
            } else if (onStack.contains(next)) {
                low.put(node, Math.min(low.get(node), index.get(next)));
            }
        }
        if (low.get(node).equals(index.get(node))) {
            Set<String> component = new LinkedHashSet<>();
            String current;
            do {
                current = stack.pop();
                onStack.remove(current);
                component.add(current);
            } while (!node.equals(current));
            result.add(Collections.unmodifiableSet(component));
        }
    }

    private List<String> topologicalOrder(Set<String> nodes, Map<String, List<Edge>> outgoing,
                                          Set<String> feedbackIds) {
        Map<String, Integer> degree = new LinkedHashMap<>();
        nodes.forEach(node -> degree.put(node, 0));
        for (List<Edge> edges : outgoing.values()) {
            for (Edge edge : edges) if (!feedbackIds.contains(edge.id())) degree.merge(edge.target(), 1, Integer::sum);
        }
        ArrayDeque<String> queue = new ArrayDeque<>();
        degree.forEach((node, count) -> { if (count == 0) queue.addLast(node); });
        List<String> result = new ArrayList<>();
        while (!queue.isEmpty()) {
            String node = queue.removeFirst();
            result.add(node);
            for (Edge edge : outgoing.getOrDefault(node, List.of())) {
                if (feedbackIds.contains(edge.id())) continue;
                int left = degree.merge(edge.target(), -1, Integer::sum);
                if (left == 0) queue.addLast(edge.target());
            }
        }
        return result;
    }

    private WorkflowIssue issue(String code, String elementId, String message) {
        return new WorkflowIssue(code, "COMPILATION", "interfaceConnections", "workflow",
                elementId, true, message, "检查循环返回边、入口和退出路径后重试");
    }

    public record Edge(String id, String source, String target, String loopId) { }

    public record Loop(String id, String header, int maxTraversals, Set<String> backEdgeIds) { }

    public record Analysis(boolean valid, List<WorkflowIssue> issues, Map<String, Set<String>> loopNodes,
                           List<String> topologicalOrderWithoutFeedbackEdges,
                           Set<String> reachableFromStart, Set<String> canReachEnd,
                           List<Set<String>> stronglyConnectedComponents) { }
}
