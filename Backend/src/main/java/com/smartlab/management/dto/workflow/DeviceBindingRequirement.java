package com.smartlab.management.dto.workflow;

import java.util.List;

public record DeviceBindingRequirement(
        String slotId, String occurrencePath, Long flowModelId, Integer flowVersion,
        long nodeIdRef, String flowModelName, String nodeName,
        long deviceModelId, String capabilityName, String capabilityDisplayName,
        List<CapabilityParameterRequirement> capabilityParameters,
        Long fixedDeviceInstanceId) {
    public DeviceBindingRequirement {
        capabilityParameters = capabilityParameters == null ? List.of() : List.copyOf(capabilityParameters);
        if (capabilityDisplayName == null || capabilityDisplayName.isBlank()) {
            capabilityDisplayName = capabilityName;
        }
        if (fixedDeviceInstanceId != null && fixedDeviceInstanceId <= 0) {
            fixedDeviceInstanceId = null;
        }
    }

    public DeviceBindingRequirement(String slotId, String occurrencePath, Long flowModelId, Integer flowVersion,
                                    long nodeIdRef, String flowModelName, String nodeName,
                                    long deviceModelId, String capabilityName, String capabilityDisplayName,
                                    List<CapabilityParameterRequirement> capabilityParameters) {
        this(slotId, occurrencePath, flowModelId, flowVersion, nodeIdRef, flowModelName, nodeName,
                deviceModelId, capabilityName, capabilityDisplayName, capabilityParameters, null);
    }

    public DeviceBindingRequirement(String slotId, String occurrencePath, Long flowModelId, Integer flowVersion,
                                    long nodeIdRef, String flowModelName, String nodeName,
                                    long deviceModelId, String capabilityName) {
        this(slotId, occurrencePath, flowModelId, flowVersion, nodeIdRef, flowModelName, nodeName,
                deviceModelId, capabilityName, capabilityName, List.of(), null);
    }
}
