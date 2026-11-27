package com.smartlab.management.dto.workflow;

import java.util.List;

public record WorkflowSimulationReport(
        Long taskId,
        Long flowModelId,
        String taskStatus,
        boolean walkable,
        List<String> pathTaken,
        List<List<String>> paths,
        List<List<String>> expectedFailurePaths,
        List<WorkflowIssue> issues) {

    public WorkflowSimulationReport(Long taskId, Long flowModelId, String taskStatus, boolean walkable,
                                    List<String> pathTaken, List<List<String>> paths, List<WorkflowIssue> issues) {
        this(taskId, flowModelId, taskStatus, walkable, pathTaken, paths, List.of(), issues);
    }
}
