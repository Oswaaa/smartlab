package com.smartlab.engine.workflow;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkflowGraphAnalyzerTest {
    private final WorkflowGraphAnalyzer analyzer = new WorkflowGraphAnalyzer();

    @Test
    void acceptsSingleEntryLoopWhenRemovingDeclaredFeedbackEdgeMakesDag() {
        WorkflowGraphAnalyzer.Analysis result = analyzer.analyze(
                List.of("start", "prepare", "aggregate", "move", "check", "retry", "end"),
                List.of(edge("start-prepare", "start", "prepare"),
                        edge("prepare-header", "prepare", "aggregate"),
                        edge("header-move", "aggregate", "move"),
                        edge("move-check", "move", "check"),
                        edge("check-retry", "check", "retry"),
                        feedback("retry-header", "retry", "aggregate", "closeRetry"),
                        edge("check-end", "check", "end")),
                List.of(new WorkflowGraphAnalyzer.Loop("closeRetry", "aggregate", 3,
                        Set.of("retry-header"))),
                "start", "end");

        assertTrue(result.valid(), () -> result.issues().toString());
        assertEquals(Set.of("aggregate", "move", "check", "retry"),
                result.loopNodes().get("closeRetry"));
        assertTrue(result.topologicalOrderWithoutFeedbackEdges().containsAll(
                List.of("start", "prepare", "aggregate", "move", "check", "retry", "end")));
    }

    @Test
    void acceptsCycleWithoutFeedbackMetadata() {
        WorkflowGraphAnalyzer.Analysis result = analyzer.analyze(
                List.of("start", "loop", "end"),
                List.of(edge("start-loop", "start", "loop"), edge("loop-end", "loop", "end"),
                        edge("end-loop", "end", "loop")),
                List.of(), "start", "end");

        assertTrue(result.valid(), () -> result.issues().toString());
    }

    @Test
    void rejectsFeedbackEdgeThatDoesNotReturnToLoopHeader() {
        WorkflowGraphAnalyzer.Analysis result = analyzer.analyze(
                List.of("start", "header", "body", "end"),
                List.of(edge("start-header", "start", "header"),
                        edge("header-body", "header", "body"),
                        feedback("body-header", "body", "header", "loop"),
                        edge("body-end", "body", "end")),
                List.of(new WorkflowGraphAnalyzer.Loop("loop", "body", 2, Set.of("body-header"))),
                "start", "end");

        assertHasIssue(result, "LOOP_HEADER_MISMATCH");
    }

    @Test
    void rejectsMissingLimitAndFeedbackEdgeOutsideAnActualCycle() {
        WorkflowGraphAnalyzer.Analysis missingLimit = analyzer.analyze(
                List.of("start", "loop", "end"),
                List.of(edge("start-loop", "start", "loop"),
                        feedback("loop-end", "loop", "end", "loop")),
                List.of(new WorkflowGraphAnalyzer.Loop("loop", "loop", 0, Set.of("loop-end"))),
                "start", "end");
        WorkflowGraphAnalyzer.Analysis danglingFeedback = analyzer.analyze(
                List.of("start", "body", "end"),
                List.of(edge("start-body", "start", "body"),
                        feedback("body-end", "body", "end", "loop")),
                List.of(new WorkflowGraphAnalyzer.Loop("loop", "body", 2, Set.of("body-end"))),
                "start", "end");

        assertHasIssue(missingLimit, "LOOP_LIMIT_INVALID");
        assertHasIssue(danglingFeedback, "LOOP_EDGE_NOT_CYCLIC");
    }

    @Test
    void rejectsIslandsAndLoopsWithoutAnExitPathToEnd() {
        WorkflowGraphAnalyzer.Analysis island = analyzer.analyze(
                List.of("start", "body", "end", "island"),
                List.of(edge("start-body", "start", "body"), edge("body-end", "body", "end")),
                List.of(), "start", "end");
        WorkflowGraphAnalyzer.Analysis noExit = analyzer.analyze(
                List.of("start", "header", "body", "end"),
                List.of(edge("start-header", "start", "header"),
                        edge("header-body", "header", "body"),
                        feedback("body-header", "body", "header", "loop"),
                        edge("start-end", "start", "end")),
                List.of(new WorkflowGraphAnalyzer.Loop("loop", "header", 2, Set.of("body-header"))),
                "start", "end");

        assertHasIssue(island, "NODE_UNREACHABLE");
        assertFalse(island.valid());
        assertHasIssue(noExit, "LOOP_NO_EXIT");
    }

    @Test
    void rejectsMoreThanOneExternalEntryIntoALoopComponent() {
        WorkflowGraphAnalyzer.Analysis result = analyzer.analyze(
                List.of("start", "alternate", "header", "body", "end"),
                List.of(edge("start-header", "start", "header"),
                        edge("start-alternate", "start", "alternate"),
                        edge("alternate-body", "alternate", "body"),
                        edge("header-body", "header", "body"),
                        feedback("body-header", "body", "header", "loop"),
                        edge("body-end", "body", "end")),
                List.of(new WorkflowGraphAnalyzer.Loop("loop", "header", 2, Set.of("body-header"))),
                "start", "end");

        assertHasIssue(result, "LOOP_MULTIPLE_ENTRY");
    }

    private WorkflowGraphAnalyzer.Edge edge(String id, String source, String target) {
        return new WorkflowGraphAnalyzer.Edge(id, source, target, null);
    }

    private WorkflowGraphAnalyzer.Edge feedback(String id, String source, String target, String loopId) {
        return new WorkflowGraphAnalyzer.Edge(id, source, target, loopId);
    }

    private void assertHasIssue(WorkflowGraphAnalyzer.Analysis result, String code) {
        assertFalse(result.valid(), () -> "Expected " + code + " but got " + result.issues());
        assertTrue(result.issues().stream().anyMatch(issue -> issue.code().equals(code)),
                () -> "Expected " + code + " but got " + result.issues());
    }
}
