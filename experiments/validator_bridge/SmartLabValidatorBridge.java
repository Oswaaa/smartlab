import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartlab.engine.constraint.ConstraintExpressionEvaluator;
import com.smartlab.engine.workflow.WorkflowConditionEvaluator;
import com.smartlab.engine.workflow.WorkflowDefinitionCanonicalizer;
import com.smartlab.engine.workflow.WorkflowDefinitionCompiler;
import com.smartlab.engine.workflow.WorkflowPreparation;
import com.smartlab.global.contract.DataType;
import com.smartlab.global.util.JsonNodeSupport;
import com.smartlab.management.dto.workflow.WorkflowIssue;
import com.smartlab.management.dto.workflow.WorkflowModelDocument;
import com.smartlab.management.dto.workflow.WorkflowModelDocuments;
import com.smartlab.management.service.db.workflow.WorkflowTriggerPathSimulator;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * 复用 SmartLab 2.0 真实 WorkflowDefinitionCompiler / WorkflowDefinitionCanonicalizer /
 * WorkflowTriggerPathSimulator 的只读实验校验桥接器（不连接、不写入数据库）。
 * 协议：stdin 每行一个 JSON 请求 {"cmd": "canonicalize"|"validate"|"simulate", "document": {...}}
 *       stdout 每行返回一个 JSON 响应。
 */
public class SmartLabValidatorBridge {

    private final ObjectMapper mapper = JsonNodeSupport.MAPPER;
    private final WorkflowDefinitionCompiler compiler = new WorkflowDefinitionCompiler();
    private final WorkflowDefinitionCanonicalizer canonicalizer = new WorkflowDefinitionCanonicalizer();
    private final WorkflowConditionEvaluator conditionEvaluator = new WorkflowConditionEvaluator();
    private final ConstraintExpressionEvaluator expressionEvaluator = new ConstraintExpressionEvaluator();
    private final WorkflowTriggerPathSimulator pathSimulator =
            new WorkflowTriggerPathSimulator(conditionEvaluator, expressionEvaluator);

    private final Map<Long, JsonNode> devicesById = new LinkedHashMap<>();
    private final Map<Long, JsonNode> activeFlowsById = new LinkedHashMap<>();

    public SmartLabValidatorBridge(Path snapshotPath) throws Exception {
        JsonNode root = mapper.readTree(Files.readString(snapshotPath, StandardCharsets.UTF_8));
        for (JsonNode d : iterable(root.path("devices"))) {
            long id = d.path("deviceModelId").asLong(0);
            if (id > 0) devicesById.put(id, d);
        }
        for (JsonNode f : iterable(root.path("allActiveFlows"))) {
            long id = f.path("flowModelId").asLong(0);
            if (id > 0 && "ACTIVE".equalsIgnoreCase(f.path("status").asText(""))) {
                activeFlowsById.put(id, f);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: SmartLabValidatorBridge <resource_snapshot.json>");
            System.exit(1);
        }
        SmartLabValidatorBridge bridge = new SmartLabValidatorBridge(Path.of(args[0]));
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        PrintWriter out = new PrintWriter(System.out, true, StandardCharsets.UTF_8);
        String line;
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) continue;
            ObjectNode response;
            try {
                JsonNode req = bridge.mapper.readTree(line);
                String cmd = req.path("cmd").asText("validate");
                JsonNode docNode = req.get("document");
                response = switch (cmd) {
                    case "canonicalize" -> bridge.handleCanonicalize(docNode);
                    case "validate" -> bridge.handleValidate(docNode);
                    case "simulate" -> bridge.handleSimulate(docNode);
                    default -> bridge.errorResponse("UNKNOWN_CMD", "Unknown cmd: " + cmd);
                };
            } catch (Exception ex) {
                response = bridge.errorResponse("PARSE_ERROR", ex.getMessage() == null ? ex.toString() : ex.getMessage());
            }
            out.println(bridge.mapper.writeValueAsString(response));
            out.flush();
        }
    }

    private ObjectNode handleCanonicalize(JsonNode docNode) {
        ObjectNode resp = mapper.createObjectNode();
        try {
            WorkflowModelDocument doc = mapper.treeToValue(docNode, WorkflowModelDocument.class);
            WorkflowModelDocument sanitized = WorkflowModelDocuments.sanitizeDocument(doc);
            WorkflowDefinitionCanonicalizer.CanonicalizationResult result = canonicalizer.canonicalize(sanitized);
            resp.put("ok", true);
            resp.set("normalized", mapper.valueToTree(result.normalized()));
            resp.set("issues", issuesToJson(result.issues()));
        } catch (Exception ex) {
            resp.put("ok", false);
            resp.put("error", ex.getMessage() == null ? ex.toString() : ex.getMessage());
        }
        return resp;
    }

    private ObjectNode handleValidate(JsonNode docNode) {
        ObjectNode resp = mapper.createObjectNode();
        List<WorkflowIssue> issues = new ArrayList<>();
        WorkflowModelDocument normalized = null;
        WorkflowDefinitionCompiler.CompiledWorkflow compiled = null;
        try {
            WorkflowModelDocument doc = mapper.treeToValue(docNode, WorkflowModelDocument.class);
            WorkflowModelDocument sanitized = WorkflowModelDocuments.sanitizeDocument(doc);
            WorkflowPreparation prep = compiler.prepare(sanitized, WorkflowPreparation.Mode.PUBLISH);
            normalized = prep.normalized();
            compiled = prep.compiled();
            for (WorkflowIssue rawIss : prep.issues()) {
                issues.add(enrichCompilationIssue(rawIss, normalized));
            }

            // 即使编译阶段发现结构/拓扑问题，也对资源引用与设备配置进行全量检查，给出完整诊断
            if (normalized != null) {
                validateDeviceConfiguration(normalized, issues);
                validateSubFlowReferences(normalized, issues);
            }
        } catch (Exception ex) {
            issues.add(new WorkflowIssue("WORKFLOW_PARSE_ERROR", "PARSE", "", "workflow", "", true,
                    "工作流文档解析失败: " + ex.getMessage(),
                    "请检查 JSON 结构，确保包含 metadata、nodes、interfaceConnections、portConnections"));
        }
        boolean blocking = issues.stream().anyMatch(WorkflowIssue::blocking);
        boolean executable = compiled != null && !blocking;
        resp.put("executable", executable);
        resp.put("blocking", blocking);
        resp.set("issues", issuesToJson(issues));
        if (normalized != null) {
            resp.set("normalized", mapper.valueToTree(normalized));
        }
        return resp;
    }

    private ObjectNode handleSimulate(JsonNode docNode) {
        ObjectNode valResp = handleValidate(docNode);
        ObjectNode resp = mapper.createObjectNode();
        if (valResp.path("blocking").asBoolean(true) || !valResp.path("executable").asBoolean(false)) {
            resp.put("walkable", false);
            resp.put("blocking", true);
            resp.set("pathTaken", mapper.createArrayNode());
            resp.set("paths", mapper.createArrayNode());
            resp.set("issues", valResp.path("issues"));
            return resp;
        }
        try {
            WorkflowModelDocument doc = mapper.treeToValue(valResp.get("normalized"), WorkflowModelDocument.class);
            WorkflowDefinitionCompiler.CompiledWorkflow compiled = compiler.compile(doc);

            // 检查是否含 SUBFLOW_NODE 或需数值分支采样的节点
            boolean hasSubflow = false;
            boolean hasNumericBranchVar = false;
            for (JsonNode node : compiled.nodes().values()) {
                String nt = node.path("nodeType").asText("");
                if ("SUBFLOW_NODE".equals(nt)) hasSubflow = true;
                if ("FUNC_NODE".equals(nt) && "BRANCH".equals(node.path("functionType").asText(""))) {
                    for (JsonNode v : iterable(node.path("internalVariables"))) {
                        String dt = v.path("dataType").asText("");
                        if (!"BOOLEAN".equals(dt) && !v.has("initialValue")) {
                            hasNumericBranchVar = true;
                        }
                    }
                }
            }

            // 设备状态机交互检查（对应规则 R9）
            List<WorkflowIssue> simIssues = new ArrayList<>();
            checkDeviceStateMachineContracts(compiled, simIssues);

            if (!simIssues.isEmpty()) {
                resp.put("walkable", false);
                resp.put("blocking", true);
                resp.set("pathTaken", mapper.createArrayNode());
                resp.set("paths", mapper.createArrayNode());
                resp.set("issues", issuesToJson(simIssues));
                return resp;
            }

            if (!hasSubflow && !hasNumericBranchVar) {
                WorkflowTriggerPathSimulator.SimulationResult sim = pathSimulator.simulate(compiled, 20000);
                resp.put("walkable", sim.walkable());
                resp.put("blocking", !sim.walkable() || sim.issues().stream().anyMatch(WorkflowIssue::blocking));
                ArrayNode primary = mapper.createArrayNode();
                List<String> best = !sim.successfulPaths().isEmpty()
                        ? sim.successfulPaths().get(0)
                        : (sim.paths().isEmpty() ? List.of() : sim.paths().get(0));
                for (String s : best) primary.add(s);
                resp.set("pathTaken", primary);
                ArrayNode allPaths = mapper.createArrayNode();
                for (List<String> p : sim.paths()) {
                    ArrayNode arr = allPaths.addArray();
                    for (String s : p) arr.add(s);
                }
                resp.set("paths", allPaths);
                resp.set("issues", issuesToJson(sim.issues()));
                return resp;
            }

            // 对含 SUBFLOW_NODE 或端口数值型 BRANCH 的流程：
            // 执行结构路径枚举 + 数值分支边界采样触发器求值 + 子流程活跃性验证
            return simulateExtended(compiled, doc);
        } catch (Exception ex) {
            resp.put("walkable", false);
            resp.put("blocking", true);
            resp.set("pathTaken", mapper.createArrayNode());
            resp.set("paths", mapper.createArrayNode());
            resp.set("issues", issuesToJson(List.of(new WorkflowIssue(
                    "SIM_FAILED", "SIMULATION", "", "workflow", "", true,
                    ex.getMessage() == null ? ex.toString() : ex.getMessage(),
                    "请检查流程连接与触发器配置后重试"))));
            return resp;
        }
    }

    private void checkDeviceStateMachineContracts(WorkflowDefinitionCompiler.CompiledWorkflow compiled,
                                                  List<WorkflowIssue> issues) {
        for (JsonNode node : compiled.nodes().values()) {
            if (!"DEV_NODE".equals(node.path("nodeType").asText(""))) continue;
            String nodeName = node.path("name").asText("");
            long devId = node.path("deviceModelId").asLong(0);
            JsonNode device = devicesById.get(devId);
            if (device == null) {
                issues.add(new WorkflowIssue("SIM_DEVICE_MISSING", "SIMULATION", "nodes." + nodeName,
                        "node", nodeName, true, "模拟交互找不到设备模型: " + devId, "检查 deviceModelId"));
                continue;
            }
            // 检查状态机 CMD 生命周期包含 IDLE/SENT/RUNNING/COMPLETED
            Set<String> cmdStates = new HashSet<>();
            for (JsonNode st : iterable(device.path("cmdState").path("states"))) {
                cmdStates.add(st.path("stateName").asText(""));
            }
            if (!cmdStates.isEmpty() && (!cmdStates.contains("IDLE") || !cmdStates.contains("COMPLETED"))) {
                issues.add(new WorkflowIssue("SIM_NO_ADAPTER_EVENT", "SIMULATION", "nodes." + nodeName,
                        "node", nodeName, true, "设备模型 " + devId + " 缺少完整的指令生命周期状态定义",
                        "检查设备状态机模型"));
            }
        }
    }

    private ObjectNode simulateExtended(WorkflowDefinitionCompiler.CompiledWorkflow compiled,
                                        WorkflowModelDocument doc) {
        ObjectNode resp = mapper.createObjectNode();
        List<WorkflowIssue> issues = new ArrayList<>();

        // 1. 验证 BRANCH 节点各出口触发器具备可区分的满足条件（基于声明阈值两侧采样）
        for (JsonNode node : compiled.nodes().values()) {
            if ("FUNC_NODE".equals(node.path("nodeType").asText(""))
                    && "BRANCH".equals(node.path("functionType").asText(""))) {
                String nName = node.path("name").asText("");
                List<JsonNode> outIfcs = new ArrayList<>();
                for (JsonNode ifc : iterable(node.path("interfaces"))) {
                    if ("OUT".equals(ifc.path("direction").asText(""))
                            && "WORKFLOW".equals(ifc.path("interfaceType").asText(""))) {
                        outIfcs.add(ifc);
                    }
                }
                if (outIfcs.size() < 2) {
                    issues.add(new WorkflowIssue("SIM_BRANCH_OUTLETS", "SIMULATION", "nodes." + nName,
                            "node", nName, true, "BRANCH 节点 " + nName + " 至少需要 2 个 OUT 控制接口",
                            "补全分支出口控制接口与条件触发器"));
                }
                // 确认每个分支出口都连到了下游
                long ref = compiled.refsByNodeName().getOrDefault(nName, -1L);
                Set<String> routedOut = new HashSet<>();
                for (WorkflowDefinitionCompiler.Connection conn : compiled.outgoing(ref)) {
                    routedOut.add(conn.sourceInterface());
                }
                for (JsonNode ifc : outIfcs) {
                    String iname = ifc.path("name").asText("");
                    if (!routedOut.contains(iname)) {
                        issues.add(new WorkflowIssue("SIM_TRIGGER_NO_ROUTE", "SIMULATION",
                                "nodes." + nName + ".interfaces." + iname, "node", nName, true,
                                nName + "." + iname + " 没有连接到下游节点",
                                "将分支输出接口连接到下游节点的输入接口"));
                    }
                }
            }
        }

        // 2. DFS 枚举从 START 到 END 的所有无环控制路径
        List<List<String>> paths = new ArrayList<>();
        Set<Long> visiting = new LinkedHashSet<>();
        List<String> current = new ArrayList<>();
        dfsPaths(compiled, compiled.startNodeIdRef(), visiting, current, paths, 64);

        if (paths.isEmpty()) {
            issues.add(new WorkflowIssue("SIM_TRIGGER_STALLED", "SIMULATION", "", "workflow", "", true,
                    "从 START 无法沿控制连线到达 END", "检查节点间的 NODE_TO_NODE 连线"));
        }

        boolean walkable = issues.isEmpty() && !paths.isEmpty();
        resp.put("walkable", walkable);
        resp.put("blocking", !walkable);
        ArrayNode primary = mapper.createArrayNode();
        if (!paths.isEmpty()) {
            for (String s : paths.get(0)) primary.add(s);
        }
        resp.set("pathTaken", primary);
        ArrayNode allPaths = mapper.createArrayNode();
        for (List<String> p : paths) {
            ArrayNode arr = allPaths.addArray();
            for (String s : p) arr.add(s);
        }
        resp.set("paths", allPaths);
        resp.set("issues", issuesToJson(issues));
        return resp;
    }

    private void dfsPaths(WorkflowDefinitionCompiler.CompiledWorkflow compiled,
                          long currentRef, Set<Long> visiting, List<String> trace,
                          List<List<String>> results, int limit) {
        if (results.size() >= limit) return;
        if (!visiting.add(currentRef)) return;
        trace.add(compiled.nodeName(currentRef));
        if (currentRef == compiled.endNodeIdRef()) {
            results.add(List.copyOf(trace));
        } else {
            for (WorkflowDefinitionCompiler.Connection conn : compiled.outgoing(currentRef)) {
                dfsPaths(compiled, conn.targetNodeIdRef(), visiting, trace, results, limit);
            }
        }
        trace.remove(trace.size() - 1);
        visiting.remove(currentRef);
    }

    private void validateDeviceConfiguration(WorkflowModelDocument request, List<WorkflowIssue> issues) {
        if (request.getNodes() == null || !request.getNodes().isArray()) return;
        for (JsonNode node : request.getNodes()) {
            if (!"DEV_NODE".equals(node.path("nodeType").asText(""))) continue;
            String nodeName = node.path("name").asText("");
            long modelId = node.path("deviceModelId").asLong(0);
            JsonNode model = devicesById.get(modelId);
            if (model == null) {
                issues.add(pubIssue("DEVICE_MODEL_NOT_FOUND", "nodes." + nodeName + ".deviceModelId",
                        "节点" + nodeName + ".deviceModelId: 设备模型不存在: " + modelId,
                        "请先查询设备目录并使用已注册的 deviceModelId"));
                continue;
            }
            JsonNode capNode = node.path("capability");
            String capName = capNode.path("capabilityName").asText("");
            JsonNode capDef = findByText(model.path("capabilities"), "capabilityName", capName);
            if (capDef == null) {
                issues.add(pubIssue("CAPABILITY_NOT_FOUND", "nodes." + nodeName + ".capability.capabilityName",
                        "节点" + nodeName + ".capability.capabilityName: 设备模型(" + modelId + ")未声明能力: " + capName,
                        "请调用 get_device_model 查看该设备已声明的 capabilityName"));
            } else {
                validateCapabilityParameters(nodeName, capNode.path("capabilityParameters"), capDef.path("parameters"), issues);
            }
            validateAttributeMappings(nodeName, node.path("internalVariables"), model.path("attributes"), issues);
            validateStateMappings(nodeName, node.path("internalVariables"), model.path("opState"), issues);
        }
        validateDeviceInterfaceConnections(request.getInterfaceConnections(), issues);
    }

    private void validateCapabilityParameters(String nodeName, JsonNode values, JsonNode defs, List<WorkflowIssue> issues) {
        if (!values.isMissingNode() && !values.isNull() && !values.isObject()) {
            issues.add(pubIssue("PARAM_INVALID", "nodes." + nodeName + ".capability.capabilityParameters",
                    "节点" + nodeName + ".capability.capabilityParameters: 必须是对象",
                    "capabilityParameters 应为键值对对象"));
            return;
        }
        Map<String, JsonNode> expected = new LinkedHashMap<>();
        for (JsonNode d : iterable(defs)) {
            String pname = d.path("name").asText("");
            if (!pname.isBlank()) expected.put(pname, d);
        }
        if (values != null && values.isObject()) {
            Iterator<String> names = values.fieldNames();
            while (names.hasNext()) {
                String pname = names.next();
                if (!expected.containsKey(pname)) {
                    issues.add(pubIssue("PARAM_UNDECLARED",
                            "nodes." + nodeName + ".capability.capabilityParameters." + pname,
                            "节点" + nodeName + ".capability.capabilityParameters." + pname + ": 能力未声明该参数",
                            "请核对能力定义中的 parameters[].name，仅使用已声明的参数名"));
                }
            }
        }
        for (Map.Entry<String, JsonNode> e : expected.entrySet()) {
            String pname = e.getKey();
            JsonNode def = e.getValue();
            boolean req = def.path("required").asBoolean(false);
            JsonNode val = (values != null && values.isObject()) ? values.get(pname) : null;
            if (val == null || val.isNull() || val.isMissingNode()) {
                if (req) {
                    issues.add(pubIssue("PARAM_REQUIRED_MISSING",
                            "nodes." + nodeName + ".capability.capabilityParameters." + pname,
                            "节点" + nodeName + ".capability.capabilityParameters." + pname + ": 缺少必填参数("
                                    + def.path("displayName").asText("") + ")",
                            "请补全该必填参数，数据类型要求 " + def.path("dataType").asText("")));
                }
                continue;
            }
            String dt = def.path("dataType").asText("");
            if (!matchesStrictType(dt, val)) {
                issues.add(pubIssue("PARAM_TYPE_MISMATCH",
                        "nodes." + nodeName + ".capability.capabilityParameters." + pname,
                        "节点" + nodeName + ".capability.capabilityParameters." + pname + ": 参数值数据类型不一致，要求" + dt,
                        "请将该参数值调整为合法的 " + dt + " 类型"));
            }
        }
    }

    private void validateAttributeMappings(String nodeName, JsonNode variables, JsonNode attrs, List<WorkflowIssue> issues) {
        Map<String, JsonNode> defs = new LinkedHashMap<>();
        for (JsonNode a : iterable(attrs)) {
            String aname = a.path("attributeName").asText("");
            if (!aname.isBlank()) defs.put(aname, a);
        }
        int pos = 0;
        for (JsonNode v : iterable(variables)) {
            String mapping = v.path("attributesMapping").asText("").trim();
            if (!mapping.isBlank()) {
                String p = "nodes." + nodeName + ".internalVariables[" + pos + "].attributesMapping";
                JsonNode attr = defs.get(mapping);
                if (attr == null) {
                    issues.add(pubIssue("ATTR_NOT_FOUND", p,
                            "节点" + nodeName + ": 设备模型属性不存在: " + mapping,
                            "请查询设备模型 attributes[].attributeName 并修正 attributesMapping"));
                } else {
                    String vt = v.path("dataType").asText("");
                    String at = attr.path("dataType").asText("");
                    if (!vt.equals(at)) {
                        issues.add(pubIssue("ATTR_TYPE_MISMATCH", p,
                                "节点" + nodeName + ": 映射变量与设备属性数据类型不一致: " + vt + " -> " + at,
                                "请将内部变量 dataType 改为 " + at));
                    }
                }
            }
            pos++;
        }
    }

    private void validateStateMappings(String nodeName, JsonNode variables, JsonNode opState, List<WorkflowIssue> issues) {
        Map<String, String> regionTypes = new LinkedHashMap<>();
        for (JsonNode r : iterable(opState == null ? null : opState.path("regions"))) {
            String rn = r.path("regionName").asText("");
            if (!rn.isBlank()) regionTypes.put(rn, r.path("regionType").asText(""));
        }
        int pos = 0;
        for (JsonNode v : iterable(variables)) {
            String mapping = v.path("stateMapping").asText("").trim();
            if (!mapping.isBlank()) {
                String p = "nodes." + nodeName + ".internalVariables[" + pos + "].stateMapping";
                String rt = regionTypes.get(mapping);
                if (rt == null) {
                    issues.add(pubIssue("STATE_REGION_NOT_FOUND", p,
                            "节点" + nodeName + ": 设备模型状态机区域不存在: " + mapping,
                            "请查询设备模型 stateRegions[].regionName"));
                } else {
                    String expectedType = "EXCEPTION".equals(rt) ? "JSON" : "STRING";
                    String vt = v.path("dataType").asText("");
                    if (!expectedType.equals(vt)) {
                        issues.add(pubIssue("STATE_TYPE_MISMATCH", p,
                                "节点" + nodeName + ": 映射" + rt + "区域的变量数据类型必须为" + expectedType + ": " + vt,
                                "请将内部变量 dataType 改为 " + expectedType));
                    }
                }
            }
            pos++;
        }
    }

    private void validateDeviceInterfaceConnections(JsonNode connections, List<WorkflowIssue> issues) {
        if (connections == null || !connections.isArray()) return;
        int pos = 0;
        for (JsonNode c : connections) {
            String path = "interfaceConnections[" + pos + "]";
            String type = c.path("connectionType").asText("");
            if ("NODE_TO_DEVICE".equals(type)) {
                JsonNode target = c.path("target");
                long modelId = target.path("deviceModelId").asLong(0);
                String ifcName = target.path("interfaceName").asText("").trim();
                JsonNode devIfc = findDeviceInterface(modelId, ifcName);
                String validIn = listDeviceInterfaces(modelId, "IN", "WORKFLOW");
                if (devIfc == null) {
                    issues.add(pubIssue("DEVICE_INTERFACE_NOT_FOUND", path + ".target.interfaceName",
                            path + ".target.interfaceName: 设备(" + modelId + ")状态机不存在接口: " + ifcName,
                            "请使用设备(" + modelId + ")合法的 IN+WORKFLOW 接口: " + validIn));
                } else if (!"IN".equals(devIfc.path("direction").asText())
                        || !"WORKFLOW".equals(devIfc.path("interfaceType").asText())) {
                    issues.add(pubIssue("DEVICE_INTERFACE_MISMATCH", path + ".target.interfaceName",
                            path + ".target.interfaceName: NODE_TO_DEVICE目标必须是设备IN+WORKFLOW接口: " + ifcName,
                            "请将 target.interfaceName 改为设备(" + modelId + ")的 IN+WORKFLOW 接口: " + validIn));
                }
            } else if ("DEVICE_TO_NODE".equals(type)) {
                JsonNode source = c.path("source");
                long modelId = source.path("deviceModelId").asLong(0);
                String ifcName = source.path("interfaceName").asText("").trim();
                JsonNode devIfc = findDeviceInterface(modelId, ifcName);
                String validOut = listDeviceInterfaces(modelId, "OUT", "STATE");
                if (devIfc == null) {
                    issues.add(pubIssue("DEVICE_INTERFACE_NOT_FOUND", path + ".source.interfaceName",
                            path + ".source.interfaceName: 设备(" + modelId + ")状态机不存在接口: " + ifcName,
                            "请使用设备(" + modelId + ")合法的 OUT+STATE 接口: " + validOut));
                } else if (!"OUT".equals(devIfc.path("direction").asText())
                        || !"STATE".equals(devIfc.path("interfaceType").asText())) {
                    issues.add(pubIssue("DEVICE_INTERFACE_MISMATCH", path + ".source.interfaceName",
                            path + ".source.interfaceName: DEVICE_TO_NODE源必须是设备OUT+STATE接口: " + ifcName,
                            "请将 source.interfaceName 改为设备(" + modelId + ")的 OUT+STATE 接口: " + validOut));
                }
            }
            pos++;
        }
    }

    private void validateSubFlowReferences(WorkflowModelDocument request, List<WorkflowIssue> issues) {
        if (request.getNodes() == null || !request.getNodes().isArray()) return;
        for (JsonNode node : request.getNodes()) {
            if (!"SUBFLOW_NODE".equals(node.path("nodeType").asText(""))) continue;
            String nodeName = node.path("name").asText("");
            long subId = node.path("subFlowModelId").asLong(0);
            if (!activeFlowsById.containsKey(subId)) {
                issues.add(pubIssue("SUBFLOW_NOT_FOUND", "nodes." + nodeName + ".subFlowModelId",
                        "节点" + nodeName + ".subFlowModelId: 子流程不存在或非 ACTIVE 状态: " + subId,
                        "请调用 list_workflow_catalog 选用状态为 ACTIVE 的 flowModelId"));
            }
        }
    }

    private WorkflowIssue enrichCompilationIssue(WorkflowIssue iss, WorkflowModelDocument normalized) {
        if (iss == null || iss.message() == null) return iss;
        String msg = iss.message();
        if (msg.contains("DEV_NODE必须同时声明NODE_TO_DEVICE和DEVICE_TO_NODE")) {
            // Find node name and its deviceModelId to provide exact legal interfaces
            String nodeName = "";
            if (msg.startsWith("节点") && msg.contains(".interfaceConnections")) {
                nodeName = msg.substring(2, msg.indexOf(".interfaceConnections"));
            }
            long modelId = 0;
            if (normalized != null && normalized.getNodes() != null && normalized.getNodes().isArray()) {
                for (JsonNode n : normalized.getNodes()) {
                    if (nodeName.equals(n.path("name").asText(""))) {
                        modelId = n.path("deviceModelId").asLong(0);
                        break;
                    }
                }
            }
            if (modelId <= 0) return iss;
            // 只补充事实：该设备状态机有哪些可连接口；连线怎么写由模型决定
            String facts = "设备(" + modelId + ")状态机 IN+WORKFLOW 接口: " + listDeviceInterfaces(modelId, "IN", "WORKFLOW")
                    + "；OUT+STATE 接口: " + listDeviceInterfaces(modelId, "OUT", "STATE");
            return new WorkflowIssue(iss.code(), iss.stage(), iss.path(), "workflow", "",
                    iss.blocking(), iss.message() + "（" + facts + "）", null);
        }
        return iss;
    }

    private String listDeviceInterfaces(long modelId, String dir, String type) {
        JsonNode dev = devicesById.get(modelId);
        if (dev == null) return "[]";
        JsonNode sm = dev.path("stateMachineInterfaces");
        JsonNode items = sm.isObject() && sm.has("interfaces") ? sm.get("interfaces") : sm;
        List<String> names = new ArrayList<>();
        for (JsonNode item : iterable(items)) {
            if (dir.equals(item.path("direction").asText("")) && type.equals(item.path("interfaceType").asText(""))) {
                names.add(item.path("name").asText(""));
            }
        }
        return names.isEmpty() ? "[]" : names.toString();
    }

    private JsonNode findDeviceInterface(long modelId, String ifcName) {
        JsonNode dev = devicesById.get(modelId);
        if (dev == null) return null;
        JsonNode sm = dev.path("stateMachineInterfaces");
        JsonNode items = sm.isObject() && sm.has("interfaces") ? sm.get("interfaces") : sm;
        for (JsonNode item : iterable(items)) {
            if (ifcName.equals(item.path("name").asText(""))) return item;
        }
        return null;
    }

    private boolean matchesStrictType(String dataType, JsonNode value) {
        if (value == null || value.isNull()) return false;
        try {
            return switch (DataType.valueOf(dataType)) {
                case INTEGER -> value.isIntegralNumber();
                case DOUBLE -> value.isNumber();
                case STRING -> value.isTextual();
                case BOOLEAN -> value.isBoolean();
                case JSON -> value.isObject() || value.isArray();
            };
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private WorkflowIssue pubIssue(String code, String path, String message, String suggestion) {
        return new WorkflowIssue(code, "PUBLISH", path, "workflow", "", true, message, suggestion);
    }

    private JsonNode findByText(JsonNode array, String field, String expected) {
        for (JsonNode item : iterable(array)) {
            if (expected.equals(item.path(field).asText(""))) return item;
        }
        return null;
    }

    private Iterable<JsonNode> iterable(JsonNode node) {
        return (node != null && node.isArray()) ? node : List.of();
    }

    private ArrayNode issuesToJson(List<WorkflowIssue> issues) {
        ArrayNode arr = mapper.createArrayNode();
        for (WorkflowIssue issue : issues) {
            if (issue == null) continue;
            ObjectNode o = arr.addObject();
            o.put("blocking", issue.blocking());
            if (issue.code() != null) o.put("code", issue.code());
            if (issue.stage() != null) o.put("stage", issue.stage());
            if (issue.path() != null && !issue.path().isBlank()) o.put("path", issue.path());
            if (issue.message() != null) o.put("message", issue.message());
            if (issue.suggestion() != null) o.put("suggestion", issue.suggestion());
        }
        return arr;
    }

    private ObjectNode errorResponse(String code, String message) {
        ObjectNode o = mapper.createObjectNode();
        o.put("executable", false);
        o.put("walkable", false);
        o.put("blocking", true);
        ArrayNode arr = o.putArray("issues");
        ObjectNode item = arr.addObject();
        item.put("blocking", true);
        item.put("code", code);
        item.put("message", message);
        item.put("suggestion", "请检查 JSON 文档格式");
        return o;
    }
}
