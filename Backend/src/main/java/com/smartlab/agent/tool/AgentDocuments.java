package com.smartlab.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartlab.global.util.JsonNodeSupport;
import com.smartlab.management.dto.workflow.WorkflowIssue;
import com.smartlab.management.dto.workflow.WorkflowModelDocument;
import com.smartlab.management.dto.workflow.WorkflowPreparationResponse;
import com.smartlab.management.dto.workflow.WorkflowSimulationReport;

public final class AgentDocuments {
    private AgentDocuments() {
    }

    public static JsonNode extractDocumentNode(JsonNode arguments) {
        if (arguments == null || arguments.isNull() || arguments.isMissingNode()) return null;
        JsonNode source = arguments.get("document");
        if (source == null || source.isNull() || source.isMissingNode()) source = arguments;
        if (source != null && source.isObject() && (source.has("metadata") || source.has("nodes"))) {
            return source;
        }
        return null;
    }

    public static WorkflowModelDocument requireDocument(JsonNode arguments) {
        JsonNode source = arguments == null ? null : arguments.get("document");
        if (source == null || source.isNull() || source.isMissingNode()) source = arguments;
        if (source == null || !source.isObject() || !source.has("metadata")) {
            throw new IllegalArgumentException("缺少 document（工作流草稿）");
        }
        try {
            return JsonNodeSupport.MAPPER.treeToValue(source, WorkflowModelDocument.class);
        } catch (Exception exception) {
            throw new IllegalArgumentException(AgentRepairHints.forParseFailure(exception.getMessage()));
        }
    }

    public static ObjectNode applyWorkflowPatch(JsonNode baseDraft, JsonNode patchArgs) {
        if (baseDraft == null || !baseDraft.isObject()) {
            throw new IllegalArgumentException("当前会话尚无工作流草稿，请先调用 validate_workflow 提交首稿后再调用 patch_workflow");
        }
        if (patchArgs == null || !patchArgs.isObject()) {
            throw new IllegalArgumentException("patch_workflow 参数必须为 JSON 对象");
        }
        // If model passed full document inside patch_workflow, allow it gracefully
        JsonNode fullDoc = extractDocumentNode(patchArgs);
        if (fullDoc != null && fullDoc.has("nodes") && fullDoc.has("interfaceConnections")) {
            return (ObjectNode) fullDoc.deepCopy();
        }

        ObjectNode doc = (ObjectNode) baseDraft.deepCopy();
        if (patchArgs.path("metadata").isObject()) {
            ObjectNode meta = doc.path("metadata").isObject()
                    ? (ObjectNode) doc.get("metadata")
                    : doc.putObject("metadata");
            patchArgs.get("metadata").fields().forEachRemaining(e -> meta.set(e.getKey(), e.getValue().deepCopy()));
        }

        ArrayNode nodes = doc.path("nodes").isArray() ? (ArrayNode) doc.get("nodes") : doc.putArray("nodes");
        if (patchArgs.path("removeNodeNames").isArray()) {
            java.util.Set<String> toRemove = new java.util.HashSet<>();
            for (JsonNode n : patchArgs.get("removeNodeNames")) {
                if (n != null && n.isTextual()) toRemove.add(n.asText());
            }
            for (int i = nodes.size() - 1; i >= 0; i--) {
                if (toRemove.contains(nodes.get(i).path("name").asText(""))) {
                    nodes.remove(i);
                }
            }
        }
        if (patchArgs.path("upsertNodes").isArray()) {
            for (JsonNode up : patchArgs.get("upsertNodes")) {
                if (up == null || !up.isObject()) continue;
                String name = up.path("name").asText("");
                if (name.isBlank()) continue;
                int existingIdx = -1;
                for (int i = 0; i < nodes.size(); i++) {
                    if (name.equals(nodes.get(i).path("name").asText(""))) {
                        existingIdx = i;
                        break;
                    }
                }
                if (existingIdx >= 0) {
                    nodes.set(existingIdx, up.deepCopy());
                } else {
                    nodes.add(up.deepCopy());
                }
            }
        }

        if (patchArgs.path("replaceInterfaceConnections").isArray()) {
            doc.set("interfaceConnections", patchArgs.get("replaceInterfaceConnections").deepCopy());
        } else {
            ArrayNode ifc = doc.path("interfaceConnections").isArray()
                    ? (ArrayNode) doc.get("interfaceConnections")
                    : doc.putArray("interfaceConnections");
            if (patchArgs.path("removeInterfaceConnections").isArray()) {
                for (JsonNode matcher : patchArgs.get("removeInterfaceConnections")) {
                    if (matcher == null || !matcher.isObject()) continue;
                    for (int i = ifc.size() - 1; i >= 0; i--) {
                        if (matchesInterfaceConnection(ifc.get(i), matcher)) {
                            ifc.remove(i);
                        }
                    }
                }
            }
            if (patchArgs.path("addInterfaceConnections").isArray()) {
                for (JsonNode add : patchArgs.get("addInterfaceConnections")) {
                    if (add == null || !add.isObject()) continue;
                    boolean dup = false;
                    for (int i = 0; i < ifc.size(); i++) {
                        if (ifc.get(i).equals(add)) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) ifc.add(add.deepCopy());
                }
            }
        }

        if (patchArgs.path("replacePortConnections").isArray()) {
            doc.set("portConnections", patchArgs.get("replacePortConnections").deepCopy());
        } else {
            ArrayNode ports = doc.path("portConnections").isArray()
                    ? (ArrayNode) doc.get("portConnections")
                    : doc.putArray("portConnections");
            if (patchArgs.path("removePortConnections").isArray()) {
                for (JsonNode matcher : patchArgs.get("removePortConnections")) {
                    if (matcher == null || !matcher.isObject()) continue;
                    for (int i = ports.size() - 1; i >= 0; i--) {
                        if (matchesPortConnection(ports.get(i), matcher)) {
                            ports.remove(i);
                        }
                    }
                }
            }
            if (patchArgs.path("addPortConnections").isArray()) {
                for (JsonNode add : patchArgs.get("addPortConnections")) {
                    if (add == null || !add.isObject()) continue;
                    boolean dup = false;
                    for (int i = 0; i < ports.size(); i++) {
                        if (ports.get(i).equals(add)) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) ports.add(add.deepCopy());
                }
            }
        }
        return doc;
    }

    private static boolean matchesInterfaceConnection(JsonNode conn, JsonNode matcher) {
        if (conn == null || !conn.isObject()) return false;
        if (matcher.hasNonNull("connectionType")
                && !matcher.path("connectionType").asText().equals(conn.path("connectionType").asText())) {
            return false;
        }
        JsonNode mSrc = matcher.path("source");
        if (mSrc.isObject()) {
            JsonNode cSrc = conn.path("source");
            if (mSrc.hasNonNull("nodeName") && !mSrc.path("nodeName").asText().equals(cSrc.path("nodeName").asText())) return false;
            if (mSrc.hasNonNull("deviceModelId") && mSrc.path("deviceModelId").asInt() != cSrc.path("deviceModelId").asInt(-1)) return false;
            if (mSrc.hasNonNull("interfaceName") && !mSrc.path("interfaceName").asText().equals(cSrc.path("interfaceName").asText())) return false;
        }
        JsonNode mTgt = matcher.path("target");
        if (mTgt.isObject()) {
            JsonNode cTgt = conn.path("target");
            if (mTgt.hasNonNull("nodeName") && !mTgt.path("nodeName").asText().equals(cTgt.path("nodeName").asText())) return false;
            if (mTgt.hasNonNull("deviceModelId") && mTgt.path("deviceModelId").asInt() != cTgt.path("deviceModelId").asInt(-1)) return false;
            if (mTgt.hasNonNull("interfaceName") && !mTgt.path("interfaceName").asText().equals(cTgt.path("interfaceName").asText())) return false;
        }
        return true;
    }

    private static boolean matchesPortConnection(JsonNode conn, JsonNode matcher) {
        if (conn == null || !conn.isObject()) return false;
        JsonNode mSrc = matcher.path("source");
        if (mSrc.isObject()) {
            JsonNode cSrc = conn.path("source");
            if (mSrc.hasNonNull("nodeName") && !mSrc.path("nodeName").asText().equals(cSrc.path("nodeName").asText())) return false;
            if (mSrc.hasNonNull("portName") && !mSrc.path("portName").asText().equals(cSrc.path("portName").asText())) return false;
        }
        JsonNode mTgt = matcher.path("target");
        if (mTgt.isObject()) {
            JsonNode cTgt = conn.path("target");
            if (mTgt.hasNonNull("nodeName") && !mTgt.path("nodeName").asText().equals(cTgt.path("nodeName").asText())) return false;
            if (mTgt.hasNonNull("portName") && !mTgt.path("portName").asText().equals(cTgt.path("portName").asText())) return false;
        }
        return true;
    }

    static JsonNode validationNode(WorkflowPreparationResponse prepared) {
        return compactPreparation(prepared, null, false);
    }

    static JsonNode validationNode(WorkflowPreparationResponse prepared, WorkflowModelDocument document) {
        return compactPreparation(prepared, document, false);
    }

    static JsonNode saveNode(WorkflowPreparationResponse prepared) {
        return compactPreparation(prepared, null, true);
    }

    static JsonNode simulationNode(WorkflowSimulationReport report) {
        ObjectNode result = JsonNodeSupport.objectNode();
        result.put("walkable", report != null && report.walkable());
        if (report != null && report.flowModelId() != null) result.put("flowModelId", report.flowModelId());
        ArrayNode pathTaken = result.putArray("pathTaken");
        if (report != null && report.pathTaken() != null) {
            for (String name : report.pathTaken()) {
                if (name != null && !name.isBlank()) pathTaken.add(name);
            }
        }
        ArrayNode paths = result.putArray("paths");
        if (report != null && report.paths() != null) {
            for (java.util.List<String> route : report.paths()) {
                ArrayNode one = paths.addArray();
                if (route == null) continue;
                for (String name : route) {
                    if (name != null && !name.isBlank()) one.add(name);
                }
            }
        }
        ArrayNode expectedFailurePaths = result.putArray("expectedFailurePaths");
        if (report != null && report.expectedFailurePaths() != null) {
            for (java.util.List<String> route : report.expectedFailurePaths()) {
                ArrayNode one = expectedFailurePaths.addArray();
                if (route == null) continue;
                for (String name : route) {
                    if (name != null && !name.isBlank()) one.add(name);
                }
            }
        }
        if (report != null && report.taskStatus() != null) result.put("taskStatus", report.taskStatus());
        result.set("issues", issuesNode(report == null ? java.util.List.of() : report.issues()));
        result.put("blocking", report == null || !report.walkable() || hasBlocking(report.issues()));
        return result;
    }

    static JsonNode optionalDocumentParameterSchema() {
        try {
            return JsonNodeSupport.MAPPER.readTree("""
                    {
                      "type": "object",
                      "properties": {
                        "document": {
                          "type": "object",
                          "description": "可选；省略时自动复用当前会话中最近一次 validate_workflow 或 patch_workflow 的工作流草稿（推荐传空对象 {} 以节省 Token）。"
                        }
                      }
                    }
                    """);
        } catch (Exception exception) {
            throw new IllegalStateException("无法构建可选工作流 document 参数模式", exception);
        }
    }

    static JsonNode patchParameterSchema() {
        try {
            return JsonNodeSupport.MAPPER.readTree("""
                    {
                      "type": "object",
                      "description": "对当前会话中的工作流草稿执行局部增量修改并自动重新执行静态校验。只需传入有变化的字段。",
                      "properties": {
                        "metadata": { "type": "object", "description": "可选，更新 metadata 字段" },
                        "upsertNodes": { "type": "array", "description": "新增或按节点 name 覆盖替换的节点对象列表", "items": { "type": "object" } },
                        "removeNodeNames": { "type": "array", "description": "按节点 name 删除的节点名称列表", "items": { "type": "string" } },
                        "addInterfaceConnections": { "type": "array", "description": "新增的控制连线列表", "items": { "type": "object" } },
                        "removeInterfaceConnections": { "type": "array", "description": "按 connectionType/source/target 匹配删除的控制连线列表", "items": { "type": "object" } },
                        "replaceInterfaceConnections": { "type": "array", "description": "可选，整体替换全部 interfaceConnections", "items": { "type": "object" } },
                        "addPortConnections": { "type": "array", "description": "新增的数据端口连线列表", "items": { "type": "object" } },
                        "removePortConnections": { "type": "array", "description": "按 source/target 匹配删除的数据端口连线列表", "items": { "type": "object" } },
                        "replacePortConnections": { "type": "array", "description": "可选，整体替换全部 portConnections", "items": { "type": "object" } },
                        "revertTo": { "type": "string", "enum": ["LAST_CLEAN", "LAST_VERIFIED"], "description": "可选，单独使用：退回最近一次校验无 blocking 的版本（LAST_CLEAN）或最近一次校验与走图都通过的版本（LAST_VERIFIED），其余字段忽略" }
                      }
                    }
                    """);
        } catch (Exception exception) {
            throw new IllegalStateException("无法构建 patch_workflow 参数模式", exception);
        }
    }

    static JsonNode documentParameterSchema() {
        try {
            return JsonNodeSupport.MAPPER.readTree("""
                    {
                      "type": "object",
                      "required": ["document"],
                      "properties": {
                        "document": {
                          "type": "object",
                          "description": "工作流草稿。系统 lifecycle/接口由后端补全；BRANCH 等用户接口写在节点 interfaces。控制连线只走 interfaceConnections 的 source/target。",
                          "required": ["metadata", "nodes", "interfaceConnections", "portConnections"],
                          "properties": {
                            "metadata": {
                              "type": "object",
                              "required": ["flowModelName"],
                              "properties": {
                                "flowModelId": { "type": ["integer", "null"] },
                                "flowModelName": { "type": "string" },
                                "description": { "type": "string" }
                              }
                            },
                            "nodes": {
                              "type": "array",
                              "items": {
                                "type": "object",
                                "required": ["name", "nodeType"],
                                "properties": {
                                  "name": { "type": "string" },
                                  "nodeType": { "type": "string", "enum": ["FUNC_NODE", "DEV_NODE", "SUBFLOW_NODE"] },
                                  "functionType": { "type": "string", "enum": ["START", "END", "BRANCH", "AGGREGATE"] },
                                  "deviceModelId": { "type": "integer" },
                                  "subFlowModelId": { "type": "integer" },
                                  "subFlowModelDescription": { "type": "string" },
                                  "expression": { "type": "string" },
                                  "capability": {
                                    "type": "object",
                                    "required": ["capabilityName"],
                                    "properties": {
                                      "capabilityName": { "type": "string" },
                                      "capabilityParameters": { "type": "object" }
                                    }
                                  },
                                  "ports": { "type": "array" },
                                  "interfaces": {
                                    "type": "array",
                                    "description": "仅写用户自定义控制接口（如 BRANCH 出口）。系统默认控制接口不要写，由规范化器补全。"
                                  }
                                }
                              }
                            },
                            "interfaceConnections": {
                              "type": "array",
                              "items": {
                                "type": "object",
                                "required": ["connectionType", "source", "target"],
                                "properties": {
                                  "connectionType": { "type": "string", "enum": ["NODE_TO_NODE", "NODE_TO_DEVICE", "DEVICE_TO_NODE"] },
                                  "source": { "type": "object" },
                                  "target": { "type": "object" }
                                }
                              }
                            },
                            "portConnections": { "type": "array" }
                          }
                        }
                      }
                    }
                    """);
        } catch (Exception exception) {
            throw new IllegalStateException("无法构建工作流 document 参数模式", exception);
        }
    }

    private static JsonNode compactPreparation(WorkflowPreparationResponse prepared, WorkflowModelDocument document, boolean includeSavedIdentity) {
        ObjectNode result = JsonNodeSupport.objectNode();
        java.util.List<WorkflowIssue> issues = prepared == null ? java.util.List.of() : prepared.issues();
        result.set("issues", issuesNode(issues, document));
        result.put("executable", prepared != null && prepared.executable());
        result.put("published", prepared != null && prepared.published());
        result.put("blocking", hasBlocking(issues));
        if (includeSavedIdentity && prepared != null && prepared.definition() != null) {
            var definition = prepared.definition();
            if (definition.getId() != null) result.put("flowModelId", definition.getId());
            if (definition.getVersion() != null) result.put("version", definition.getVersion());
            if (definition.getStatus() != null) result.put("status", definition.getStatus());
            if (definition.getPredecessorId() != null) result.put("predecessorId", definition.getPredecessorId());
            if (definition.getName() != null) result.put("flowModelName", definition.getName());
        }
        return result;
    }

    private static JsonNode issuesNode(java.util.List<WorkflowIssue> issues) {
        return issuesNode(issues, null);
    }

    private static JsonNode issuesNode(java.util.List<WorkflowIssue> issues, WorkflowModelDocument document) {
        ArrayNode array = JsonNodeSupport.arrayNode();
        if (issues == null) return array;
        for (WorkflowIssue issue : issues) {
            if (issue == null) continue;
            ObjectNode item = array.addObject();
            item.put("blocking", issue.blocking());
            if (issue.code() != null) item.put("code", issue.code());
            if (issue.path() != null && !issue.path().isBlank()) item.put("path", issue.path());
            if (issue.message() != null) item.put("message", issue.message());
            // 走图问题只把事实交给模型：仿真服务的 suggestion 是写给设计器里的人看的改法，属于建模决策
            boolean simulation = "SIMULATION".equals(issue.stage());
            if (!simulation && issue.suggestion() != null) item.put("suggestion", issue.suggestion());
            String repair = simulation
                    ? AgentRepairHints.forSimulationIssue(issue.code(), issue.message())
                    : AgentRepairHints.forIssue(issue.code(), issue.message(), issue.suggestion());
            if (repair != null && !repair.isBlank()) item.put("repair", repair);
            JsonNode fragment = extractOffendingFragment(document, issue.path(), issue.message());
            if (fragment != null) item.set("offendingFragment", fragment);
        }
        return array;
    }

    private static JsonNode extractOffendingFragment(WorkflowModelDocument document, String path, String message) {
        if (document == null) return null;
        String combined = (path == null ? "" : path) + " " + (message == null ? "" : message);
        java.util.regex.Matcher mIfc = java.util.regex.Pattern.compile("interfaceConnections\\[(\\d+)\\]").matcher(combined);
        if (mIfc.find() && document.getInterfaceConnections() != null && document.getInterfaceConnections().isArray()) {
            int idx = Integer.parseInt(mIfc.group(1));
            if (idx >= 0 && idx < document.getInterfaceConnections().size()) {
                ObjectNode frag = JsonNodeSupport.objectNode();
                frag.put("interfaceConnectionsIndex", idx);
                frag.set("currentEdge", document.getInterfaceConnections().get(idx).deepCopy());
                return frag;
            }
        }
        java.util.regex.Matcher mPort = java.util.regex.Pattern.compile("portConnections\\[(\\d+)\\]").matcher(combined);
        if (mPort.find() && document.getPortConnections() != null && document.getPortConnections().isArray()) {
            int idx = Integer.parseInt(mPort.group(1));
            if (idx >= 0 && idx < document.getPortConnections().size()) {
                ObjectNode frag = JsonNodeSupport.objectNode();
                frag.put("portConnectionsIndex", idx);
                frag.set("currentEdge", document.getPortConnections().get(idx).deepCopy());
                return frag;
            }
        }
        if (document.getNodes() != null && document.getNodes().isArray() && message != null) {
            java.util.regex.Matcher mNode = java.util.regex.Pattern.compile("节点\\s*([^\\s.:：，；（]+)").matcher(message);
            if (mNode.find()) {
                String nodeName = mNode.group(1);
                for (JsonNode n : document.getNodes()) {
                    if (n.isObject() && nodeName.equals(n.path("name").asText(""))) {
                        ObjectNode frag = JsonNodeSupport.objectNode();
                        frag.set("currentNode", n.deepCopy());
                        ArrayNode related = frag.putArray("relatedInterfaceConnections");
                        if (document.getInterfaceConnections() != null && document.getInterfaceConnections().isArray()) {
                            for (JsonNode edge : document.getInterfaceConnections()) {
                                if (nodeName.equals(edge.path("source").path("nodeName").asText(""))
                                        || nodeName.equals(edge.path("target").path("nodeName").asText(""))) {
                                    related.add(edge.deepCopy());
                                }
                            }
                        }
                        return frag;
                    }
                }
            }
        }
        return null;
    }

    static boolean hasBlocking(java.util.List<WorkflowIssue> issues) {
        if (issues == null) return false;
        return issues.stream().anyMatch(WorkflowIssue::blocking);
    }
}
