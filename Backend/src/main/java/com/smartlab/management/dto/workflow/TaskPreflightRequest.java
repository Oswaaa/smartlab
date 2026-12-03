package com.smartlab.management.dto.workflow;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

public record TaskPreflightRequest(
        Long flowModelId, JsonNode taskVariables,
        List<TaskDeviceBindingRequest> deviceBindings, JsonNode taskConstraints,
        String executionKind, Map<String, Long> subflowBindings) {
    public TaskPreflightRequest(
            Long flowModelId, JsonNode taskVariables,
            List<TaskDeviceBindingRequest> deviceBindings, JsonNode taskConstraints,
            String executionKind) {
        this(flowModelId, taskVariables, deviceBindings, taskConstraints, executionKind, null);
    }

    public static TaskPreflightRequest from(TaskCreateRequest request) {
        return new TaskPreflightRequest(request.getFlowModelId(), request.getTaskVariables(),
                request.getDeviceBindings(), request.getTaskConstraints(),
                request == null ? null : request.getExecutionKind(),
                request == null ? null : request.getSubflowBindings());
    }

}
