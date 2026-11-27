package com.smartlab.management.service.db.workflow;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartlab.engine.constraint.ConstraintExpressionEvaluator;
import com.smartlab.engine.workflow.WorkflowDefinitionCompiler;
import com.smartlab.global.contract.WorkflowNodeSystemContract;
import com.smartlab.management.dto.workflow.WorkflowDetailResponse;
import com.smartlab.management.dto.workflow.WorkflowIssue;
import com.smartlab.management.dto.workflow.WorkflowModelDocument;
import com.smartlab.management.dto.workflow.WorkflowPreparationResponse;
import com.smartlab.management.dto.workflow.WorkflowSimulateRequest;
import com.smartlab.management.dto.workflow.WorkflowSimulationReport;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkflowSimulationServiceTest {

    @Test
    void blockingValidationStopsBeforeCompilationOrPathSimulation() {
        WorkflowService workflows = mock(WorkflowService.class);
        WorkflowTriggerPathSimulator simulator = mock(WorkflowTriggerPathSimulator.class);
        when(workflows.validate(any())).thenReturn(new WorkflowPreparationResponse(
                null, List.of(new WorkflowIssue("FLOW_INVALID", "VALIDATE", "nodes", "FLOW_NODE",
                        "start", true, "缺少 END", "补上 END 节点")), false, false));
        WorkflowSimulationService service = new WorkflowSimulationService(workflows, simulator, 500);

        WorkflowSimulationReport report = service.simulate(new WorkflowSimulateRequest(null, new WorkflowModelDocument()));

        assertThat(report.walkable()).isFalse();
        assertThat(report.taskId()).isNull();
        assertThat(report.issues()).extracting(WorkflowIssue::code).containsExactly("FLOW_INVALID");
        verify(workflows, never()).compileDocument(any());
        verify(simulator, never()).simulate(any(), any(Integer.class));
    }

    @Test
    void documentSimulationUsesTriggerPathSimulatorAndPreservesSuccessfulTrace() {
        WorkflowService workflows = mock(WorkflowService.class);
        WorkflowTriggerPathSimulator simulator = new WorkflowTriggerPathSimulator(
                new com.smartlab.engine.workflow.WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator());
        WorkflowDetailResponse definition = new WorkflowDetailResponse();
        definition.setId(11L);
        definition.setName("draft");
        when(workflows.validate(any())).thenReturn(new WorkflowPreparationResponse(definition, List.of(), false, false));
        when(workflows.compileDocument(any())).thenReturn(startToEnd());
        WorkflowSimulationService service = new WorkflowSimulationService(workflows, simulator, 500);

        WorkflowSimulationReport report = service.simulate(new WorkflowSimulateRequest(null, new WorkflowModelDocument()));

        assertThat(report.walkable()).isTrue();
        assertThat(report.taskId()).isNull();
        assertThat(report.pathTaken()).containsExactly("start", "end");
        assertThat(report.paths()).containsExactly(List.of("start", "end"));
        verify(workflows, never()).saveDraft(any());
        verify(workflows).compileDocument(any());
    }

    @Test
    void savedWorkflowReportsUnreachableEndFromTriggerPathResult() {
        WorkflowService workflows = mock(WorkflowService.class);
        WorkflowTriggerPathSimulator simulator = new WorkflowTriggerPathSimulator(
                new com.smartlab.engine.workflow.WorkflowConditionEvaluator(), new ConstraintExpressionEvaluator());
        WorkflowDetailResponse definition = new WorkflowDetailResponse();
        definition.setId(19L);
        when(workflows.getDefinition(19L)).thenReturn(definition);
        when(workflows.validate(any())).thenReturn(new WorkflowPreparationResponse(definition, List.of(), false, false));
        when(workflows.compileDefinition(19L)).thenReturn(stalledFlow());
        WorkflowSimulationService service = new WorkflowSimulationService(workflows, simulator, 500);

        WorkflowSimulationReport report = service.simulate(new WorkflowSimulateRequest(19L, null));

        assertThat(report.walkable()).isFalse();
        assertThat(report.taskStatus()).isEqualTo("FAILED");
        assertThat(report.pathTaken()).containsExactly("start", "deadEnd");
        assertThat(report.issues()).extracting(WorkflowIssue::code).contains("SIM_TRIGGER_STALLED");
    }

    private WorkflowDefinitionCompiler.CompiledWorkflow startToEnd() {
        ObjectNode start = node("START", "start", 1);
        ObjectNode end = node("END", "end", 2);
        WorkflowDefinitionCompiler.Connection edge = edge(1, "Interface_workflow_out", 2, "Interface_workflow_in");
        return new WorkflowDefinitionCompiler.CompiledWorkflow(Map.of(1L, start, 2L, end),
                Map.of(1L, List.of(edge)), Map.of(2L, List.of(edge)), Map.of("start", 1L, "end", 2L), 1L, 2L);
    }

    private WorkflowDefinitionCompiler.CompiledWorkflow stalledFlow() {
        ObjectNode start = node("START", "start", 1);
        ObjectNode dead = node("BRANCH", "deadEnd", 2);
        WorkflowDefinitionCompiler.Connection edge = edge(1, "Interface_workflow_out", 2, "Interface_workflow_in");
        return new WorkflowDefinitionCompiler.CompiledWorkflow(Map.of(1L, start, 2L, dead),
                Map.of(1L, List.of(edge)), Map.of(2L, List.of(edge)),
                Map.of("start", 1L, "deadEnd", 2L), 1L, 2L);
    }

    private ObjectNode node(String functionType, String name, long id) {
        ObjectNode node = WorkflowNodeSystemContract.template("FUNC_NODE", functionType);
        node.put("name", name).put("nodeType", "FUNC_NODE").put("functionType", functionType).put("nodeIdRef", id);
        return node;
    }

    private WorkflowDefinitionCompiler.Connection edge(long source, String sourceInterface,
                                                        long target, String targetInterface) {
        return new WorkflowDefinitionCompiler.Connection(source, sourceInterface, target, targetInterface);
    }
}
