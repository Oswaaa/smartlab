package com.smartlab.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.smartlab.global.util.JsonNodeSupport;
import com.smartlab.management.dto.workflow.WorkflowDetailResponse;
import com.smartlab.management.dto.workflow.WorkflowIssue;
import com.smartlab.management.dto.workflow.WorkflowSimulationReport;
import com.smartlab.management.dto.workflow.WorkflowPreparationResponse;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentDocumentsTest {
    @Test
    void rejectsMetadataNameInsteadOfFlowModelName() throws Exception {
        JsonNode arguments = JsonNodeSupport.MAPPER.readTree("""
                {"document":{"metadata":{"name":"加热散热","description":"demo"},"nodes":[],"interfaceConnections":[],"portConnections":[]}}
                """);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> AgentDocuments.requireDocument(arguments));
        assertTrue(error.getMessage().contains("flowModelName"));
        assertTrue(error.getMessage().contains("name"));
    }

    @Test
    void validationResultOmitsCanonicalDefinition() {
        WorkflowDetailResponse detail = new WorkflowDetailResponse();
        detail.setName("加热");
        detail.setNodesDef(JsonNodeSupport.arrayNode());
        JsonNode result = AgentDocuments.validationNode(new WorkflowPreparationResponse(detail, List.of(
                new WorkflowIssue("WORKFLOW_DEFINITION_INVALID", "COMPILATION", "", "workflow", "", true, "nodes[0].name: 不能为空", "补 name")
        ), false, false));
        assertFalse(result.has("definition"));
        assertTrue(result.path("blocking").asBoolean());
        assertEquals("nodes[0].name: 不能为空", result.path("issues").get(0).path("message").asText());
        assertTrue(result.path("issues").get(0).path("repair").asText().contains("name"));
    }

    @Test
    void saveResultKeepsIdentityWithoutDefinition() {
        WorkflowDetailResponse detail = new WorkflowDetailResponse();
        detail.setId(9L);
        detail.setName("加热");
        detail.setStatus("DRAFT");
        detail.setVersion(1);
        JsonNode result = AgentDocuments.saveNode(new WorkflowPreparationResponse(detail, List.of(), true, false));
        assertFalse(result.has("definition"));
        assertEquals(9L, result.path("flowModelId").asLong());
        assertEquals("加热", result.path("flowModelName").asText());
        assertEquals("DRAFT", result.path("status").asText());
    }

    @Test
    void simulationResultKeepsWalkSummaryWithoutDefinition() {
        JsonNode result = AgentDocuments.simulationNode(new WorkflowSimulationReport(
                null, 11L, null, true,
                List.of("start", "heat", "end"),
                List.of(List.of("start", "heat", "end")),
                List.of(),
                List.of()));
        assertFalse(result.has("definition"));
        assertTrue(result.path("walkable").asBoolean());
        assertEquals(11L, result.path("flowModelId").asLong());
        assertEquals("heat", result.path("pathTaken").get(1).asText());
        assertFalse(result.path("blocking").asBoolean());
    }

    @Test
    void simulationIssuesReachTheModelAsFactsWithoutFixSuggestions() {
        JsonNode result = AgentDocuments.simulationNode(new WorkflowSimulationReport(
                null, 11L, null, false, List.of(), List.of(), List.of(),
                List.of(new WorkflowIssue("SIM_TRIGGER_NO_ROUTE", "SIMULATION", "trigger-path", "workflow", "3",
                        true, "branch.out_1 发出了 ACTIVE，但没有连接到下游节点", "将输出接口连接到下一节点的输入接口"))));
        JsonNode issue = result.path("issues").get(0);
        assertEquals("branch.out_1 发出了 ACTIVE，但没有连接到下游节点", issue.path("message").asText());
        assertFalse(issue.has("suggestion"));
        assertFalse(issue.has("repair"));
    }

    @Test
    void documentSchemaNamesAuthoringFields() {
        JsonNode schema = AgentDocuments.documentParameterSchema();
        JsonNode document = schema.path("properties").path("document").path("properties");
        JsonNode nodeProperties = document.path("nodes").path("items").path("properties");
        JsonNode connectionProperties = document.path("interfaceConnections").path("items").path("properties");
        assertTrue(document.has("metadata"));
        assertEquals("flowModelName", document.path("metadata").path("required").get(0).asText());
        assertEquals("FUNC_NODE", nodeProperties.path("nodeType").path("enum").get(0).asText());
        assertEquals("SUBFLOW_NODE", nodeProperties.path("nodeType").path("enum").get(2).asText());
        assertEquals("BRANCH", nodeProperties.path("functionType").path("enum").get(2).asText());
        assertTrue(nodeProperties.has("subFlowModelId"));
        assertTrue(nodeProperties.has("interfaces"));
        assertTrue(nodeProperties.path("capability").path("properties").has("capabilityParameters"));
        assertEquals("NODE_TO_DEVICE", connectionProperties.path("connectionType").path("enum").get(1).asText());
        assertFalse(connectionProperties.has("fromNodeId"));
        assertFalse(nodeProperties.has("fromNodeId"));
    }

    @Test
    void applyWorkflowPatchUpsertsNodesAndReplacesConnections() throws Exception {
        JsonNode base = JsonNodeSupport.MAPPER.readTree("""
                {
                  "metadata": {"flowModelName": "测试流程"},
                  "nodes": [
                    {"name": "start", "nodeType": "FUNC_NODE", "functionType": "START", "ports": []},
                    {"name": "heat", "nodeType": "DEV_NODE", "deviceModelId": 41, "capability": {"capabilityName": "capability_1", "capabilityParameters": {"parameter_1": 100}}, "ports": []},
                    {"name": "end", "nodeType": "FUNC_NODE", "functionType": "END", "ports": []}
                  ],
                  "interfaceConnections": [
                    {"connectionType": "NODE_TO_NODE", "source": {"nodeName": "start", "interfaceName": "Interface_workflow_out"}, "target": {"nodeName": "end", "interfaceName": "Interface_workflow_in"}}
                  ],
                  "portConnections": []
                }
                """);
        JsonNode patch = JsonNodeSupport.MAPPER.readTree("""
                {
                  "upsertNodes": [
                    {"name": "heat", "nodeType": "DEV_NODE", "deviceModelId": 41, "capability": {"capabilityName": "capability_1", "capabilityParameters": {"parameter_1": 200}}, "ports": []}
                  ],
                  "removeInterfaceConnections": [
                    {"connectionType": "NODE_TO_NODE", "source": {"nodeName": "start"}, "target": {"nodeName": "end"}}
                  ],
                  "addInterfaceConnections": [
                    {"connectionType": "NODE_TO_NODE", "source": {"nodeName": "start", "interfaceName": "Interface_workflow_out"}, "target": {"nodeName": "heat", "interfaceName": "Interface_workflow_in"}},
                    {"connectionType": "NODE_TO_NODE", "source": {"nodeName": "heat", "interfaceName": "Interface_workflow_out"}, "target": {"nodeName": "end", "interfaceName": "Interface_workflow_in"}}
                  ]
                }
                """);
        JsonNode patched = AgentDocuments.applyWorkflowPatch(base, patch);
        assertEquals(3, patched.path("nodes").size());
        assertEquals(200, patched.path("nodes").get(1).path("capability").path("capabilityParameters").path("parameter_1").asInt());
        assertEquals(2, patched.path("interfaceConnections").size());
        assertEquals("heat", patched.path("interfaceConnections").get(0).path("target").path("nodeName").asText());
    }
}
