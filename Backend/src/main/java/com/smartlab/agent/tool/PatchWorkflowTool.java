package com.smartlab.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.smartlab.management.dto.workflow.WorkflowModelDocument;
import com.smartlab.management.dto.workflow.WorkflowPreparationResponse;
import com.smartlab.management.service.db.workflow.WorkflowService;
import org.springframework.stereotype.Component;

@Component
public class PatchWorkflowTool implements AgentTool {
    public static final String NAME = "patch_workflow";

    private final WorkflowService workflowService;

    public PatchWorkflowTool(WorkflowService workflowService) {
        this.workflowService = workflowService;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "对当前会话中的工作流草稿执行局部增量修改（按节点 name 新增/覆盖/删除节点，或增删控制连线/数据端口连线），无需重传整份工作流 JSON。"
                + "修改后自动用编译器校验并返回 issues 与 repair。"
                + "若返回 regression（本次修改把原本无 blocking 的草稿改出了新问题），可以继续按 issues 修，"
                + "也可以单独传 revertTo 退回之前的版本。";
    }

    @Override
    public JsonNode parameterSchema() {
        return AgentDocuments.patchParameterSchema();
    }

    @Override
    public JsonNode execute(JsonNode arguments) {
        WorkflowModelDocument document = AgentDocuments.requireDocument(arguments);
        WorkflowPreparationResponse prepared = workflowService.validate(document);
        return AgentDocuments.validationNode(prepared, document);
    }
}
