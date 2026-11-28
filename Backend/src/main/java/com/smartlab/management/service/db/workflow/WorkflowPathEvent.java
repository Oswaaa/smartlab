package com.smartlab.management.service.db.workflow;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;

record WorkflowPathEvent(Type type, long nodeIdRef, String interfaceName, String signalName,
                         ObjectNode payload, String beforeState, String afterState,
                         List<String> changedPaths) {
    enum Type { SIGNAL, LIFECYCLE, TASK_LIFECYCLE, VARIABLES }

    WorkflowPathEvent {
        payload = payload == null ? null : payload.deepCopy();
        changedPaths = changedPaths == null ? List.of() : List.copyOf(changedPaths);
    }

    @Override
    public ObjectNode payload() {
        return payload == null ? null : payload.deepCopy();
    }

    String fingerprintPart() {
        return type + ":" + nodeIdRef + ":" + nullToEmpty(interfaceName) + ":"
                + nullToEmpty(signalName) + ":" + nullToEmpty(beforeState) + ":"
                + nullToEmpty(afterState) + ":" + changedPaths + ":"
                + (payload == null ? "" : payload.toString());
    }

    private static String nullToEmpty(String value) { return value == null ? "" : value; }
}
