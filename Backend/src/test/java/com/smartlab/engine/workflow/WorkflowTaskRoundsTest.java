package com.smartlab.engine.workflow;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.smartlab.global.util.JsonNodeSupport;
import com.smartlab.management.entity.workflow.FlowNode;
import com.smartlab.management.entity.workflow.Task;
import com.smartlab.management.entity.workflow.TaskStep;
import com.smartlab.management.service.db.workflow.FlowNodeService;
import com.smartlab.management.service.db.workflow.WorkflowRuntimeService;
import com.smartlab.management.service.db.workflow.WorkflowService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkflowTaskRoundsTest {
    @Test
    void reloadsSettledStepWhenANewInterfaceEventArrives() {
        Task task = new Task();
        task.setId(9L);
        task.setFlowModelId(3L);
        TaskStep settled = step("SUCCEEDED", true);
        FlowNode node = new FlowNode();
        node.setId(7L);
        node.setFlowModelId(3L);
        node.setNodeIdRef(1L);
        WorkflowRuntimeService runtime = mock(WorkflowRuntimeService.class);
        WorkflowService workflows = mock(WorkflowService.class);
        FlowNodeService nodes = mock(FlowNodeService.class);
        when(runtime.steps(9L)).thenReturn(List.of(settled));
        when(workflows.nodes(3L)).thenReturn(List.of(node));
        when(runtime.stepsForRound(eq(9L), anySet())).thenAnswer(invocation -> {
            Set<Long> ids = invocation.getArgument(1);
            assertThat(ids).containsExactly(12L);
            return List.of(step("SUCCEEDED", false));
        });

        WorkflowTaskRounds rounds = new WorkflowTaskRounds();
        rounds.stepsFor(task, runtime, workflows, nodes);
        rounds.capture(task.getId(), List.of(settled));

        List<TaskStep> refreshed = rounds.stepsFor(task, runtime, workflows, nodes);

        assertThat(refreshed).hasSize(1);
        assertThat(refreshed.get(0).getVariableSpace().path("_workflowEvents").get(0)
                .path("signalName").asText()).isEqualTo("ACTIVE");
        verify(runtime).stepsForRound(eq(9L), anySet());
    }

    private TaskStep step(String status, boolean observed) {
        TaskStep step = new TaskStep();
        step.setId(12L);
        step.setTaskId(9L);
        step.setFlowNodeId(7L);
        step.setNodeIdRef(1L);
        step.setNodeStatus(status);
        ArrayNode events = JsonNodeSupport.arrayNode();
        if (!observed) events.add(JsonNodeSupport.objectNode()
                .put("eventId", "event-1").put("interfaceName", "workflow-in").put("signalName", "ACTIVE"));
        var variables = JsonNodeSupport.objectNode();
        variables.set("_workflowEvents", events);
        variables.set("_triggerStates", JsonNodeSupport.objectNode()
                .put(WorkflowTriggerState.TERMINAL_OBSERVED_KEY, observed));
        step.setVariableSpace(variables);
        return step;
    }
}
