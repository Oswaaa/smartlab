package com.smartlab.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.smartlab.management.dto.workflow.WorkflowModelDocument;
import com.smartlab.management.service.db.workflow.WorkflowService;
import org.springframework.stereotype.Component;

@Component
public class SaveDraftTool implements AgentTool {
    public static final String NAME = "save_draft";

    private final WorkflowService workflowService;

    public SaveDraftTool(WorkflowService workflowService) {
        this.workflowService = workflowService;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "把工作流草稿交给用户确认：直接传空参 {} 即可自动复用当前会话草稿，无需重传 document。"
                + "调用前必须先对照用户原始需求逐项审查所有物理操作、关键参数取值、子流程引用与条件分支是否全部满足且无遗漏或悄悄省略；如有缺失设备能力则禁止调用本工具并直接报告缺失设备。"
                + "当前草稿必须先通过 validate_workflow（或 patch_workflow）再通过 simulate_workflow，任何修改之后都要重新校验和走图。"
                + "只生成一张待确认卡片，用户点「保存草稿」之后才真正存为 DRAFT。"
                + "调用完用两三句话说明流程就停止，不要说已保存。";
    }

    @Override
    public JsonNode parameterSchema() {
        return AgentDocuments.optionalDocumentParameterSchema();
    }

    @Override
    public JsonNode execute(JsonNode arguments) {
        WorkflowModelDocument document = AgentDocuments.requireDocument(arguments);
        return AgentDocuments.saveNode(workflowService.saveDraft(document));
    }
}
