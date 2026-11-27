package com.smartlab.engine.workflow;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Collection;
import java.util.ArrayList;
import java.util.List;

/** Shared trigger event classification used by production execution and path validation. */
public final class WorkflowTriggerSemantics {

    public enum EventKind {
        SIGNAL,
        LIFECYCLE,
        VARIABLES,
        ROUND
    }

    public boolean eligible(JsonNode condition, EventKind eventKind,
                            boolean lifecycleEventDrivenStep, boolean variableEventDrivenStep,
                            Collection<String> changedPaths) {
        return switch (eventKind) {
            case SIGNAL -> referencesInterfaceEvent(condition);
            case LIFECYCLE -> referencesNodeLifecycleState(condition)
                    && !referencesInterfaceEvent(condition);
            case VARIABLES -> referencesChangedVariable(condition)
                    && variableEventMatches(condition, changedPaths);
            case ROUND -> !referencesInterfaceEvent(condition)
                    && !(lifecycleEventDrivenStep && referencesNodeLifecycleState(condition))
                    && !(variableEventDrivenStep && referencesChangedVariable(condition));
        };
    }

    public List<JsonNode> matchingTriggers(JsonNode interfaceNode, EventKind eventKind,
                                           boolean lifecycleEventDrivenStep, boolean variableEventDrivenStep,
                                           Collection<String> changedPaths, JsonNode variables,
                                           WorkflowConditionEvaluator conditionEvaluator) {
        JsonNode triggers = interfaceNode == null ? null : interfaceNode.path("bindingTriggers");
        if (triggers == null || !triggers.isArray()) return List.of();
        List<JsonNode> matches = new ArrayList<>();
        for (JsonNode trigger : triggers) {
            JsonNode condition = trigger.path("condition");
            if (eligible(condition, eventKind, lifecycleEventDrivenStep,
                    variableEventDrivenStep, changedPaths)
                    && conditionEvaluator.evaluate(condition, variables)) {
                matches.add(trigger);
            }
        }
        return List.copyOf(matches);
    }

    public static List<JsonNode> actions(JsonNode trigger) {
        return WorkflowTriggerState.actions(trigger);
    }

    public static boolean referencesInterfaceEvent(JsonNode condition) {
        return condition != null && condition.findValuesAsText("object").stream()
                .anyMatch(object -> "signalName".equals(object) || "payload".equals(object)
                        || object.startsWith("payload."));
    }

    public static boolean referencesNodeLifecycleState(JsonNode condition) {
        return condition != null && condition.findValuesAsText("object").stream()
                .anyMatch("nodeLifecycleState"::equals);
    }

    public static boolean referencesChangedVariable(JsonNode condition) {
        return condition != null && condition.findValuesAsText("object").stream()
                .anyMatch(object -> !object.isBlank() && !"signalName".equals(object)
                        && !"payload".equals(object) && !object.startsWith("payload.")
                        && !"nodeLifecycleState".equals(object) && !"taskLifecycleState".equals(object)
                        && !object.startsWith("event.") && !object.startsWith("_"));
    }

    public static boolean variableEventMatches(JsonNode condition, Collection<String> changedPaths) {
        if (changedPaths == null || changedPaths.isEmpty()) return false;
        List<String> referenced = condition == null ? List.of() : condition.findValuesAsText("object");
        for (String changed : changedPaths) {
            if (changed == null || changed.isBlank()) continue;
            for (String reference : referenced) {
                if (reference.equals(changed) || reference.startsWith(changed + ".")
                        || changed.startsWith(reference + ".")) return true;
            }
        }
        return false;
    }
}
