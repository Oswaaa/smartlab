package com.smartlab.management.dto.workflow;

public record SubflowBindingRequirement(
        String slotId,
        String occurrencePath,
        Long flowModelId,
        Integer flowVersion,
        Long nodeIdRef,
        String flowModelName,
        String nodeName,
        String subFlowModelClass,
        Long fixedSubFlowModelId) {
}
