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
import com.smartlab.management.entity.resource.device.DeviceInstances;
import com.smartlab.management.service.db.resource.device.DeviceInstanceService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class WorkflowSimulationService {

    static final long DEVICE_PROBE_BUDGET_SECONDS = 15;

    private final WorkflowService workflowService;
    private final WorkflowTriggerPathSimulator pathSimulator;
    private final WorkflowStructureWalker structureWalker;
    private final DeviceInstanceService deviceInstanceService;
    private final int stateBudget;

    @Autowired
    public WorkflowSimulationService(WorkflowService workflowService,
                                     WorkflowTriggerPathSimulator pathSimulator,
                                     WorkflowStructureWalker structureWalker,
                                     DeviceInstanceService deviceInstanceService,
                                     @Value("${smartlab.workflow.simulation-state-budget:20000}") int stateBudget) {
        this.workflowService = workflowService;
        this.pathSimulator = pathSimulator;
        this.structureWalker = structureWalker;
        this.deviceInstanceService = deviceInstanceService;
        this.stateBudget = stateBudget;
    }

    WorkflowSimulationService(WorkflowService workflowService, WorkflowTriggerPathSimulator pathSimulator,
                              int stateBudget) {
        this(workflowService, pathSimulator, null, null, stateBudget);
    }

    public WorkflowSimulationReport simulate(WorkflowSimulateRequest request) {
        if (request == null || (request.flowModelId() == null && request.document() == null)) {
            return failed(null, List.of(issue("SIM_REQUEST_INVALID", "", "流程模拟请求缺少 flowModelId 或 document",
                    "传入已保存流程 ID，或提交当前画布 document")));
        }

        WorkflowModelDocument document = request.document();
        Long flowModelId = request.flowModelId();
        com.fasterxml.jackson.databind.JsonNode interfaceConnections = null;
        WorkflowDefinitionCompiler.CompiledWorkflow compiled;
        if (document != null) {
            WorkflowPreparationResponse validated = workflowService.validate(document);
            List<WorkflowIssue> blocking = blocking(validated.issues());
            if (!blocking.isEmpty()) {
                Long validatedId = validated.definition() == null ? flowModelId : validated.definition().getId();
                return failed(validatedId, blocking);
            }
            WorkflowDetailResponse definition = validated.definition();
            interfaceConnections = definition == null ? document.getInterfaceConnections() : definition.getInterfaceConnections();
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
            interfaceConnections = definition.getInterfaceConnections();
        }

        Map<Long, DeviceInstances> temporaryInstances = new LinkedHashMap<>();
        try {
            Long rootFlowModelId = flowModelId;
            Set<Long> subflowStack = rootFlowModelId == null || rootFlowModelId <= 0
                    ? Set.of() : Set.of(rootFlowModelId);
            WorkflowTriggerPathSimulator.SimulationContext context = structureWalker == null || deviceInstanceService == null
                    ? null : new WorkflowTriggerPathSimulator.SimulationContext(
                    rootFlowModelId, interfaceConnections,
                    (probeFlowId, probeWorkflow, connections, nodeIdRef, node) -> {
                        long modelId = node.path("deviceModelId").asLong(0);
                        if (modelId <= 0) return WorkflowTriggerPathSimulator.DeviceProbeResult.failed(issue(
                                "SIM_DEVICE_PROBE_FAILED", String.valueOf(nodeIdRef),
                                "DEV_NODE 缺少有效 deviceModelId", "检查设备节点绑定的设备模型"));
                        DeviceInstances instance = temporaryInstances.computeIfAbsent(modelId,
                                id -> deviceInstanceService.createTemporary(id));
                        Map<Long, DeviceInstances> instances = Map.of(modelId, instance);
                        return structureWalker.probeDeviceForSimulation(probeFlowId, probeWorkflow, connections,
                                nodeIdRef, node, instances,
                                Instant.now().plusSeconds(DEVICE_PROBE_BUDGET_SECONDS));
                    }, subflowId -> {
                        WorkflowDetailResponse childDefinition = workflowService.getDefinition(subflowId);
                        if (childDefinition == null) return null;
                        WorkflowPreparationResponse childValidation = workflowService.validate(
                                WorkflowModelDocuments.toDocument(childDefinition));
                        if (!blocking(childValidation.issues()).isEmpty()) {
                            throw new IllegalStateException("子流程校验未通过："
                                    + blocking(childValidation.issues()).get(0).message());
                        }
                        return new WorkflowTriggerPathSimulator.SubflowDefinition(subflowId,
                                workflowService.compileDefinition(subflowId),
                                childDefinition.getInterfaceConnections());
                    }, subflowStack);
            WorkflowTriggerPathSimulator.SimulationResult result = pathSimulator.simulate(compiled, stateBudget,
                    Map.of(), context);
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
        } finally {
            for (DeviceInstances instance : temporaryInstances.values()) {
                if (instance != null && instance.getId() != null) {
                    try {
                        deviceInstanceService.deleteTemporary(instance.getId());
                    } catch (RuntimeException ignored) {
                        // Keep cleanup best-effort so it does not hide the simulation result.
                    }
                }
            }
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
