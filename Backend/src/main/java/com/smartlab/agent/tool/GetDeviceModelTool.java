package com.smartlab.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartlab.agent.catalog.DeviceCatalogAssembler;
import com.smartlab.agent.catalog.DeviceCatalogItem;
import com.smartlab.global.util.JsonNodeSupport;
import org.springframework.stereotype.Component;

@Component
public class GetDeviceModelTool implements AgentTool {
    public static final String NAME = "get_device_model";

    private final DeviceCatalogAssembler assembler;

    public GetDeviceModelTool(DeviceCatalogAssembler assembler) {
        this.assembler = assembler;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "按 deviceModelId（或批量 deviceModelIds 数组）读取设备模型：能力参数、属性、数据端口，以及 WORKFLOW/STATE 状态机接口名。"
                + " NODE_TO_DEVICE 的目标取设备 IN+WORKFLOW 接口；DEVICE_TO_NODE 的源取设备 OUT+STATE 接口。";
    }

    @Override
    public JsonNode parameterSchema() {
        ObjectNode schema = JsonNodeSupport.objectNode();
        schema.put("type", "object");
        ObjectNode properties = schema.putObject("properties");
        properties.putObject("deviceModelId").put("type", "integer").put("description", "单个设备模型 ID");
        ObjectNode batch = properties.putObject("deviceModelIds");
        batch.put("type", "array").put("description", "批量查询多个设备模型 ID 列表（推荐一次查询全部候选设备以节省轮次）");
        batch.putObject("items").put("type", "integer");
        return schema;
    }

    @Override
    public JsonNode execute(JsonNode arguments) {
        ObjectNode result = JsonNodeSupport.objectNode();
        JsonNode idsNode = arguments == null ? null : arguments.get("deviceModelIds");
        if (idsNode != null && idsNode.isArray() && !idsNode.isEmpty()) {
            ArrayNode devices = result.putArray("devices");
            ArrayNode missing = JsonNodeSupport.arrayNode();
            for (JsonNode n : idsNode) {
                long bid = n == null ? 0 : n.asLong(0);
                if (bid <= 0) continue;
                DeviceCatalogItem item = assembler.detail(bid);
                if (item != null) devices.add(JsonNodeSupport.toNode(item));
                else missing.add(bid);
            }
            if (!missing.isEmpty()) result.set("missingDeviceModelIds", missing);
            return result;
        }
        long id = arguments == null ? 0 : arguments.path("deviceModelId").asLong(0);
        if (id <= 0) {
            result.put("error", "deviceModelId 或 deviceModelIds 不能为空");
            return result;
        }
        DeviceCatalogItem item = assembler.detail(id);
        if (item == null) {
            result.put("error", "设备模型不存在: " + id);
            return result;
        }
        result.set("device", JsonNodeSupport.toNode(item));
        return result;
    }
}
