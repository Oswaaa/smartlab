package com.smartlab.management.dto.workflow;

import java.util.List;

public record WorkflowResourceRequirementsResponse(
        Long workflowId,
        Integer workflowVersion,
        List<DeviceBindingRequirement> bindings,
        List<SubflowBindingRequirement> subflowBindings) {
    public WorkflowResourceRequirementsResponse(
            Long workflowId, Integer workflowVersion, List<DeviceBindingRequirement> bindings) {
        this(workflowId, workflowVersion, bindings, List.of());
    }
}
