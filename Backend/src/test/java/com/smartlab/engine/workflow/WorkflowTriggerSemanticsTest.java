package com.smartlab.engine.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartlab.global.util.JsonNodeSupport;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WorkflowTriggerSemanticsTest {

    private final WorkflowTriggerSemantics semantics = new WorkflowTriggerSemantics();

    @Test
    void signalTriggersRunOncePerReceivedSignalEvent() {
        JsonNode condition = condition("signalName", "=", "ACTIVE");

        assertThat(semantics.eligible(condition, WorkflowTriggerSemantics.EventKind.SIGNAL, List.of())).isTrue();
        assertThat(semantics.eligible(condition, WorkflowTriggerSemantics.EventKind.LIFECYCLE, List.of())).isFalse();
        assertThat(semantics.eligible(condition, WorkflowTriggerSemantics.EventKind.TASK_LIFECYCLE, List.of())).isFalse();
        assertThat(semantics.eligible(condition, WorkflowTriggerSemantics.EventKind.VARIABLES, List.of("signalName"))).isFalse();
    }

    @Test
    void matchingTriggersPreserveInterfaceDeclarationOrder() {
        ObjectNode interfaceNode = JsonNodeSupport.MAPPER.createObjectNode();
        interfaceNode.putArray("bindingTriggers")
                .add(trigger("signalName", "ACTIVE", "first"))
                .add(trigger("signalName", "ACTIVE", "second"));

        List<JsonNode> matches = semantics.matchingTriggers(interfaceNode,
                WorkflowTriggerSemantics.EventKind.SIGNAL, List.of(),
                JsonNodeSupport.MAPPER.createObjectNode().put("signalName", "ACTIVE"),
                new WorkflowConditionEvaluator());

        assertThat(matches).extracting(trigger -> trigger.path("id").asText())
                .containsExactly("first", "second");
    }

    @Test
    void lifecycleTaskLifecycleAndVariableTriggersUseRuntimeEventEligibility() {
        JsonNode lifecycle = condition("nodeLifecycleState", "=", "SUCCEEDED");
        JsonNode taskLifecycle = condition("taskLifecycleState", "=", "TERMINATING");
        JsonNode variable = condition("loopCount", "<", 3);

        assertThat(semantics.eligible(lifecycle, WorkflowTriggerSemantics.EventKind.LIFECYCLE, List.of())).isTrue();
        assertThat(semantics.eligible(lifecycle, WorkflowTriggerSemantics.EventKind.TASK_LIFECYCLE, List.of())).isFalse();
        assertThat(semantics.eligible(taskLifecycle, WorkflowTriggerSemantics.EventKind.TASK_LIFECYCLE, List.of())).isTrue();
        assertThat(semantics.eligible(taskLifecycle, WorkflowTriggerSemantics.EventKind.LIFECYCLE, List.of())).isFalse();
        assertThat(semantics.eligible(variable, WorkflowTriggerSemantics.EventKind.VARIABLES, List.of("loopCount"))).isTrue();
        assertThat(semantics.eligible(variable, WorkflowTriggerSemantics.EventKind.VARIABLES, List.of("other"))).isFalse();
    }

    @Test
    void compoundNodeAndTaskLifecycleTerminationTriggerIsEligibleOnBothLifecycleEvents() {
        JsonNode condition = JsonNodeSupport.MAPPER.createObjectNode()
                .put("logic", "AND")
                .set("conditions", JsonNodeSupport.MAPPER.createArrayNode()
                        .add(condition("taskLifecycleState", "=", "TERMINATING"))
                        .add(condition("nodeLifecycleState", "=", "RUNNING")));

        assertThat(semantics.eligible(condition, WorkflowTriggerSemantics.EventKind.TASK_LIFECYCLE, List.of())).isTrue();
        assertThat(semantics.eligible(condition, WorkflowTriggerSemantics.EventKind.LIFECYCLE, List.of())).isTrue();
        assertThat(semantics.eligible(condition, WorkflowTriggerSemantics.EventKind.SIGNAL, List.of())).isFalse();
    }

    @Test
    void signalConditionsAreNotAlsoTreatedAsLifecycleTriggers() {
        JsonNode condition = JsonNodeSupport.MAPPER.createObjectNode()
                .put("logic", "AND")
                .set("conditions", JsonNodeSupport.MAPPER.createArrayNode()
                        .add(condition("nodeLifecycleState", "=", "RUNNING"))
                        .add(condition("signalName", "=", "ACTIVE")));

        assertThat(semantics.eligible(condition, WorkflowTriggerSemantics.EventKind.LIFECYCLE, List.of())).isFalse();
        assertThat(semantics.eligible(condition, WorkflowTriggerSemantics.EventKind.SIGNAL, List.of())).isTrue();
    }

    private JsonNode condition(String object, String operator, Object threshold) {
        var predicate = JsonNodeSupport.MAPPER.createObjectNode()
                .put("object", object)
                .put("operator", operator);
        predicate.set("threshold", JsonNodeSupport.MAPPER.valueToTree(threshold));
        return predicate;
    }

    private ObjectNode trigger(String object, String value, String id) {
        ObjectNode trigger = JsonNodeSupport.MAPPER.createObjectNode().put("id", id);
        trigger.set("condition", condition(object, "=", value));
        trigger.putObject("action").put("actionName", "EMIT");
        return trigger;
    }
}
