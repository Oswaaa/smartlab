package com.smartlab.management.service.db.workflow;

import com.smartlab.engine.workflow.WorkflowDefinitionCompiler;
import com.smartlab.global.contract.TaskLifecycleState;
import com.smartlab.management.dto.workflow.WorkflowDetailResponse;
import com.smartlab.management.dto.workflow.WorkflowIssue;
import com.smartlab.management.dto.workflow.WorkflowModelDocument;
import com.smartlab.management.dto.workflow.WorkflowModelDocuments;
import com.smartlab.management.dto.workflow.WorkflowPreparationResponse;
import com.smartlab.management.dto.workflow.WorkflowSimulateRequest;
import com.smartlab.management.dto.workflow.WorkflowSimulationReport;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class WorkflowSimulationService {

    static final long DEVICE_PROBE_BUDGET_SECONDS = 15;

    private final WorkflowService workflowService;
    private final WorkflowTriggerPathSimulator pathSimulator;
    private final int stateBudget;

    public WorkflowSimulationService(WorkflowService workflowService,
                                     WorkflowTriggerPathSimulator pathSimulator,
                                     @Value("${smartlab.workflow.simulation-state-budget:20000}") int stateBudget) {
        this.workflowService = workflowService;
        this.pathSimulator = pathSimulator;
        this.stateBudget = stateBudget;
    }

    public WorkflowSimulationReport simulate(WorkflowSimulateRequest request) {
        if (request == null || (request.flowModelId() == null && request.document() == null)) {
            return failed(null, List.of(issue("SIM_REQUEST_INVALID", "", "流程模拟请求缺少 flowModelId 或 document",
                    "传入已保存流程 ID，或提交当前画布 document")));
        }

        WorkflowModelDocument document = request.document();
        Long flowModelId = request.flowModelId();
        WorkflowDefinitionCompiler.CompiledWorkflow compiled;
        if (document != null) {
            WorkflowPreparationResponse validated = workflowService.validate(document);
            List<WorkflowIssue> blocking = blocking(validated.issues());
            if (!blocking.isEmpty()) {
                Long validatedId = validated.definition() == null ? flowModelId : validated.definition().getId();
                return failed(validatedId, blocking);
            }
            WorkflowDetailResponse definition = validated.definition();
            WorkflowModelDocument compileDocument = definition == null
                    ? WorkflowModelDocuments.sanitizeDocument(document)
                    : WorkflowModelDocuments.toDocument(definition);
            try {
                compiled = workflowService.compileDocument(compileDocument);
            } catch (RuntimeException error) {
                return failed(definition == null ? flowModelId : definition.getId(),
                        List.of(issue("SIM_FAILED", "", error.getMessage(), "根据错误修复流程后重试")));
            }
            flowModelId = definition == null ? document.flowModelId() : definition.getId();
        } else {
            WorkflowDetailResponse definition = workflowService.getDefinition(flowModelId);
            if (definition == null) {
                return failed(flowModelId, List.of(issue("WORKFLOW_NOT_FOUND", String.valueOf(flowModelId),
                        "工作流模型不存在: " + flowModelId, "先保存流程草稿")));
            }
            WorkflowPreparationResponse validated = workflowService.validate(WorkflowModelDocuments.toDocument(definition));
            List<WorkflowIssue> blocking = blocking(validated.issues());
            if (!blocking.isEmpty()) return failed(flowModelId, blocking);
            try {
                compiled = workflowService.compileDefinition(flowModelId);
            } catch (RuntimeException error) {
                return failed(flowModelId, List.of(issue("SIM_FAILED", "", error.getMessage(),
                        "根据错误修复流程后重试")));
            }
        }

        try {
            WorkflowTriggerPathSimulator.SimulationResult result = pathSimulator.simulate(compiled, stateBudget);
            List<String> primaryPath = !result.successfulPaths().isEmpty()
                    ? result.successfulPaths().get(0)
                    : !result.expectedFailurePaths().isEmpty() ? result.expectedFailurePaths().get(0)
                    : result.paths().isEmpty() ? List.of() : result.paths().get(0);
            String taskStatus = result.expectedFailurePaths().isEmpty() && result.walkable()
                    ? TaskLifecycleState.SUCCEEDED.name() : TaskLifecycleState.FAILED.name();
            return new WorkflowSimulationReport(null, flowModelId, taskStatus,
                    result.walkable(), primaryPath, result.paths(), result.expectedFailurePaths(), result.issues());
        } catch (RuntimeException error) {
            return failed(flowModelId, List.of(issue("SIM_FAILED", "", error.getMessage(),
                    "根据错误修复流程后重试")));
        }
    }

    public WorkflowSimulationReport report(Long taskId) {
        return failed(null, List.of(issue("SIM_NO_TASK", taskId == null ? "" : String.valueOf(taskId),
                "流程模拟不创建任务，报告只在当次模拟执行的返回里", "在设计器中重新点「模拟执行」")));
    }

    private List<WorkflowIssue> blocking(List<WorkflowIssue> issues) {
        if (issues == null) return List.of();
        return issues.stream().filter(WorkflowIssue::blocking).toList();
    }

    private WorkflowIssue issue(String code, String elementId, String message, String suggestion) {
        return new WorkflowIssue(code, "SIMULATION", "simulate", "workflow", elementId,
                true, message, suggestion);
    }

    private WorkflowSimulationReport failed(Long flowModelId, List<WorkflowIssue> issues) {
        return new WorkflowSimulationReport(null, flowModelId, TaskLifecycleState.FAILED.name(),
                false, List.of(), List.of(), List.of(), issues == null ? List.of() : issues);
    }
}
