package com.smartlab.management.service.db.workflow;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartlab.engine.workflow.WorkflowDefinitionCompiler;
import com.smartlab.management.dto.workflow.WorkflowIssue;
import com.smartlab.management.dto.workflow.WorkflowPreparationResponse;
import com.smartlab.global.contract.WorkflowNodeSystemContract;
import com.smartlab.global.util.JsonNodeSupport;
import com.smartlab.management.dto.workflow.WorkflowDetailResponse;
import com.smartlab.management.dto.workflow.WorkflowModelDocument;
import com.smartlab.management.dto.workflow.WorkflowModelDocuments;
import com.smartlab.management.entity.resource.device.DeviceModels;
import com.smartlab.management.entity.workflow.FlowModels;
import com.smartlab.management.entity.workflow.FlowNode;
import com.smartlab.management.entity.workflow.Task;
import com.smartlab.management.mapper.workflow.FlowModelsMapper;
import com.smartlab.management.mapper.workflow.FlowNodeMapper;
import com.smartlab.management.mapper.workflow.TaskMapper;
import com.smartlab.management.service.db.resource.device.DeviceModelService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkflowServiceTest {

    @Test
    void savesIncompleteDraftButDoesNotMakeItExecutable() {
        DraftLifecycleFixture fixture = draftLifecycleFixture();

        WorkflowPreparationResponse saved = fixture.service().saveDraft(incompleteRequest());

        assertEquals("DRAFT", saved.definition().getStatus());
        assertFalse(saved.executable());
        assertTrue(saved.issues().stream().noneMatch(WorkflowIssue::blocking));
        assertEquals(0, fixture.savedNodes().size());
    }

    @Test
    void getDefinitionUsesCacheUntilTheModelIsSavedAgain() {
        DraftLifecycleFixture fixture = draftLifecycleFixture();
        Long id = fixture.service().saveDraft(incompleteRequest()).definition().getId();
        org.mockito.Mockito.clearInvocations(fixture.modelMapper(), fixture.nodeMapper());

        assertNotNull(fixture.service().getDefinition(id));
        assertNotNull(fixture.service().getDefinition(id));

        org.mockito.Mockito.verify(fixture.modelMapper(), org.mockito.Mockito.never()).selectById(id);
        org.mockito.Mockito.verify(fixture.nodeMapper(), org.mockito.Mockito.never()).selectList(any());
    }
    @Test
    void editingUnreferencedActiveModelUpdatesInPlaceWithoutForking() {
        DraftLifecycleFixture fixture = draftLifecycleFixture();
        FlowModels active = seededActive(7L, 2);
        fixture.models().put(7L, active);

        WorkflowModelDocument edit = incompleteRequest();
        edit.flowModelId(7L);
        edit.flowModelName("published-flow-inplace");
        WorkflowPreparationResponse saved = fixture.service().saveDraft(edit);

        assertEquals(7L, saved.definition().getId());
        assertEquals(null, saved.definition().getPredecessorId());
        assertEquals(2, saved.definition().getVersion());
        assertEquals("published-flow-inplace", saved.definition().getName());
    }

    @Test
    void editingActiveModelCreatesSuccessorDraft() {
        DraftLifecycleFixture fixture = draftLifecycleFixture();
        FlowModels active = new FlowModels();
        active.setId(7L);
        active.setFlowName("published-flow");
        active.setStatus("ACTIVE");
        active.setVersion(2);
        active.setNodes(JsonNodeSupport.arrayNode());
        fixture.models().put(7L, active);
        fixture.markReferencedByTask(7L);

        WorkflowModelDocument edit = incompleteRequest();
        edit.flowModelId(7L);
        edit.flowModelName("published-flow-v3");
        WorkflowPreparationResponse saved = fixture.service().saveDraft(edit);

        assertNotEquals(7L, saved.definition().getId());
        assertEquals(7L, fixture.savedModel().get().getPredecessorId());
        assertEquals(3, saved.definition().getVersion());
        assertEquals("DRAFT", saved.definition().getStatus());
    }


    @Test
    void activeDraftKeepsSparseNodeRefsAcrossRenameAndReorder() {
        DraftLifecycleFixture fixture = draftLifecycleFixture();
        FlowModels active = new FlowModels();
        active.setId(7L);
        active.setStatus("ACTIVE");
        active.setVersion(2);
        active.setNodes(JsonNodeSupport.MAPPER.createArrayNode()
                .add(JsonNodeSupport.objectNode().put("nodeIdRef", 10).put("nodeName", "first"))
                .add(JsonNodeSupport.objectNode().put("nodeIdRef", 30).put("nodeName", "second")));
        fixture.models().put(7L, active);
        WorkflowModelDocument edit = incompleteRequest();
        edit.flowModelId(7L);
        edit.setNodes(JsonNodeSupport.MAPPER.createArrayNode()
                .add(JsonNodeSupport.objectNode().put("name", "renamed").put("nodeIdRef", 30))
                .add(JsonNodeSupport.objectNode().put("name", "first").put("nodeIdRef", 10))
                .add(JsonNodeSupport.objectNode().put("name", "new")));

        fixture.service().saveDraft(edit);

        assertEquals(List.of(30L, 10L, 31L), fixture.savedNodes().stream().map(FlowNode::getNodeIdRef).toList());
    }

    @Test
    void publishingAnIncompleteActiveModelCreatesDraftSuccessor() {
        DraftLifecycleFixture fixture = draftLifecycleFixture();
        FlowModels active = new FlowModels();
        active.setId(7L);
        active.setStatus("ACTIVE");
        active.setVersion(2);
        active.setNodes(JsonNodeSupport.arrayNode());
        fixture.models().put(7L, active);
        fixture.markReferencedByTask(7L);
        WorkflowModelDocument edit = incompleteRequest();
        edit.flowModelId(7L);

        WorkflowPreparationResponse saved = fixture.service().publish(edit);

        assertEquals("DRAFT", saved.definition().getStatus());
        assertFalse(saved.published());
        assertEquals(7L, fixture.savedModel().get().getPredecessorId());
        assertEquals(3, saved.definition().getVersion());
        assertNotEquals(7L, saved.definition().getId());
    }

    @Test
    void publishingAnExecutableActiveModelPublishesSuccessorInOneStep() throws Exception {
        DraftLifecycleFixture fixture = draftLifecycleFixture();
        FlowModels active = new FlowModels();
        active.setId(7L);
        active.setFlowName("published-flow");
        active.setStatus("ACTIVE");
        active.setVersion(2);
        active.setNodes(JsonNodeSupport.arrayNode());
        fixture.models().put(7L, active);
        fixture.markReferencedByTask(7L);

        WorkflowModelDocument edit = startEndWorkflow();
        edit.flowModelId(7L);
        WorkflowPreparationResponse saved = fixture.service().publish(edit);

        assertEquals("ACTIVE", saved.definition().getStatus());
        assertTrue(saved.published());
        assertEquals(7L, fixture.savedModel().get().getPredecessorId());
        assertEquals(3, saved.definition().getVersion());
        assertNotEquals(7L, saved.definition().getId());
        assertEquals("ACTIVE", fixture.models().get(7L).getStatus());
    }

    @Test
    void forkingActiveModelTwiceRejectsExistingSuccessor() {
        DraftLifecycleFixture fixture = draftLifecycleFixture();
        FlowModels active = seededActive(7L, 1);
        fixture.models().put(7L, active);
        fixture.markReferencedByTask(7L);

        WorkflowModelDocument first = incompleteRequest();
        first.flowModelId(7L);
        WorkflowPreparationResponse saved = fixture.service().saveDraft(first);

        WorkflowModelDocument second = incompleteRequest();
        second.flowModelId(7L);
        WorkflowSuccessorExistsException error = assertThrows(WorkflowSuccessorExistsException.class,
                () -> fixture.service().saveDraft(second));
        assertEquals(saved.definition().getId(), error.conflict().successorId());
        assertEquals("DRAFT", error.conflict().status());
        assertEquals(2, error.conflict().version());
        assertTrue(error.getMessage().contains("已有后续版本"));
        assertTrue(error.getMessage().contains("草稿"));
        org.mockito.Mockito.verify(fixture.modelMapper(), org.mockito.Mockito.times(1)).insert(any(FlowModels.class));
    }

    @Test
    void savingTheSuccessorDraftOverwritesTheSameVersion() {
        DraftLifecycleFixture fixture = draftLifecycleFixture();
        fixture.models().put(7L, seededActive(7L, 1));
        fixture.markReferencedByTask(7L);

        WorkflowModelDocument first = incompleteRequest();
        first.flowModelId(7L);
        Long draftId = fixture.service().saveDraft(first).definition().getId();

        WorkflowModelDocument edit = incompleteRequest();
        edit.flowModelId(draftId);
        edit.flowModelName("published-flow-edited");
        WorkflowPreparationResponse saved = fixture.service().saveDraft(edit);

        assertEquals(draftId, saved.definition().getId());
        assertEquals(2, saved.definition().getVersion());
        assertEquals("published-flow-edited", saved.definition().getName());
        org.mockito.Mockito.verify(fixture.modelMapper(), org.mockito.Mockito.times(1)).insert(any(FlowModels.class));
    }

    @Test
    void deletingDraftSuccessorAllowsForkAgain() {
        DraftLifecycleFixture fixture = draftLifecycleFixture();
        fixture.models().put(7L, seededActive(7L, 1));
        fixture.markReferencedByTask(7L);

        WorkflowModelDocument first = incompleteRequest();
        first.flowModelId(7L);
        Long draftId = fixture.service().saveDraft(first).definition().getId();
        fixture.service().deleteDefinition(draftId);

        WorkflowModelDocument second = incompleteRequest();
        second.flowModelId(7L);
        WorkflowPreparationResponse again = fixture.service().saveDraft(second);

        assertEquals("DRAFT", again.definition().getStatus());
        assertEquals(7L, again.definition().getPredecessorId());
        assertEquals(2, again.definition().getVersion());
        assertNotEquals(draftId, again.definition().getId());
    }

    @Test
    void publishingActiveTwiceRejectsWhenSuccessorExists() throws Exception {
        DraftLifecycleFixture fixture = draftLifecycleFixture();
        fixture.models().put(7L, seededActive(7L, 2));
        fixture.markReferencedByTask(7L);

        WorkflowModelDocument first = startEndWorkflow();
        first.flowModelId(7L);
        WorkflowPreparationResponse saved = fixture.service().publish(first);
        assertTrue(saved.published());

        WorkflowModelDocument second = startEndWorkflow();
        second.flowModelId(7L);
        WorkflowSuccessorExistsException error = assertThrows(WorkflowSuccessorExistsException.class,
                () -> fixture.service().publish(second));
        assertEquals(saved.definition().getId(), error.conflict().successorId());
        assertEquals("ACTIVE", error.conflict().status());
        assertTrue(error.getMessage().contains("已启用"));
    }

    @Test
    void unrelatedNewDraftsCanShareVersionOne() {
        DraftLifecycleFixture fixture = draftLifecycleFixture();

        WorkflowPreparationResponse first = fixture.service().saveDraft(incompleteRequest());
        WorkflowPreparationResponse second = fixture.service().saveDraft(incompleteRequest());

        assertNotEquals(first.definition().getId(), second.definition().getId());
        assertEquals(1, first.definition().getVersion());
        assertEquals(1, second.definition().getVersion());
        assertEquals(null, first.definition().getPredecessorId());
        assertEquals(null, second.definition().getPredecessorId());
    }

    @Test
    void saveAsNewCreatesRootDraftWithoutConsumingSuccessorSlot() {
        DraftLifecycleFixture fixture = draftLifecycleFixture();
        fixture.models().put(7L, seededActive(7L, 1));
        fixture.markReferencedByTask(7L);
        WorkflowModelDocument source = incompleteRequest();
        source.flowModelId(7L);
        source.flowModelName("published-flow");

        WorkflowPreparationResponse copy = fixture.service().saveAsNew(source);

        assertNotEquals(7L, copy.definition().getId());
        assertEquals(1, copy.definition().getVersion());
        assertEquals(null, copy.definition().getPredecessorId());
        assertEquals("DRAFT", copy.definition().getStatus());
        assertEquals("published-flow（副本）", copy.definition().getName());
        assertEquals("ACTIVE", fixture.models().get(7L).getStatus());
        assertEquals(Integer.valueOf(1), fixture.models().get(7L).getVersion());

        WorkflowModelDocument fork = incompleteRequest();
        fork.flowModelId(7L);
        WorkflowPreparationResponse successor = fixture.service().saveDraft(fork);
        assertEquals(7L, successor.definition().getPredecessorId());
        assertEquals(2, successor.definition().getVersion());
        assertNotEquals(copy.definition().getId(), successor.definition().getId());
    }

    @Test
    void validateIncompleteDoesNotPersist() {
        DraftLifecycleFixture fixture = draftLifecycleFixture();

        WorkflowPreparationResponse result = fixture.service().validate(incompleteRequest());

        assertFalse(result.published());
        assertFalse(result.executable());
        assertTrue(result.issues().stream().anyMatch(issue -> issue.blocking()));
        assertEquals(null, fixture.savedModel().get());
        org.mockito.Mockito.verify(fixture.modelMapper(), org.mockito.Mockito.never()).insert(any(FlowModels.class));
        org.mockito.Mockito.verify(fixture.modelMapper(), org.mockito.Mockito.never()).updateById(any(FlowModels.class));
    }

    @Test
    void validateMissingSubflowDoesNotPersist() throws Exception {
        DraftLifecycleFixture fixture = draftLifecycleFixture();

        WorkflowPreparationResponse result = fixture.service().validate(validSubflowWorkflow());

        assertFalse(result.published());
        assertFalse(result.executable());
        assertTrue(result.issues().stream().anyMatch(issue -> issue.blocking()
                && issue.code().equals("WORKFLOW_PUBLISH_VALIDATION_FAILED")));
        assertEquals(null, fixture.savedModel().get());
        org.mockito.Mockito.verify(fixture.modelMapper(), org.mockito.Mockito.never()).insert(any(FlowModels.class));
    }

    @Test
    void validateDraftSubflowIsBlocking() throws Exception {
        DraftLifecycleFixture fixture = draftLifecycleFixture();
        FlowModels child = new FlowModels();
        child.setId(2L);
        child.setFlowName("child");
        child.setStatus("DRAFT");
        fixture.models().put(2L, child);

        WorkflowPreparationResponse result = fixture.service().validate(validSubflowWorkflow());

        assertFalse(result.executable());
        assertTrue(result.issues().stream().anyMatch(issue -> issue.blocking()
                && issue.message().contains("子流程必须是ACTIVE才能被引用")));
        assertEquals(null, fixture.savedModel().get());
    }

    @Test
    void validateExecutableActiveModelDoesNotForkOrPersist() throws Exception {
        DraftLifecycleFixture fixture = draftLifecycleFixture();
        FlowModels active = new FlowModels();
        active.setId(7L);
        active.setFlowName("published-flow");
        active.setStatus("ACTIVE");
        active.setVersion(2);
        active.setNodes(JsonNodeSupport.arrayNode());
        fixture.models().put(7L, active);

        WorkflowModelDocument edit = startEndWorkflow();
        edit.flowModelId(7L);
        WorkflowPreparationResponse result = fixture.service().validate(edit);

        assertTrue(result.executable());
        assertFalse(result.published());
        assertEquals(null, fixture.savedModel().get());
        assertEquals("ACTIVE", fixture.models().get(7L).getStatus());
        org.mockito.Mockito.verify(fixture.modelMapper(), org.mockito.Mockito.never()).insert(any(FlowModels.class));
    }

    @Test
    void publishReturnsStructuredIssueWithoutPersistingWhenSubflowIsMissing() throws Exception {
        DraftLifecycleFixture fixture = draftLifecycleFixture();

        WorkflowPreparationResponse result = fixture.service().publish(validSubflowWorkflow());

        assertFalse(result.published());
        assertFalse(result.executable());
        assertTrue(result.issues().stream().anyMatch(issue -> issue.blocking()
                && issue.code().equals("WORKFLOW_PUBLISH_VALIDATION_FAILED")));
        assertEquals(null, fixture.savedModel().get());
    }
    @Test
    void rejectsDraftWorkflowAsNonExecutable() {
        FlowModelsMapper models = mock(FlowModelsMapper.class);
        FlowNodeMapper nodes = mock(FlowNodeMapper.class);
        TaskMapper tasks = mock(TaskMapper.class);
        WorkflowDefinitionCompiler compiler = mock(WorkflowDefinitionCompiler.class);
        DeviceModelService deviceModels = mock(DeviceModelService.class);
        FlowModels draft = new FlowModels();
        draft.setId(1L);
        draft.setFlowName("draft-flow");
        draft.setStatus("DRAFT");
        when(models.selectById(1L)).thenReturn(draft);

        WorkflowService service = new WorkflowService(models, nodes, tasks, compiler, deviceModels);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.requireExecutableDefinition(1L));
        assertTrue(error.getMessage().contains("只有ACTIVE工作流"));
    }

    @Test
    void rejectsUpdatingASubflowReferencedByAnExistingTaskRoot() {
        FlowModelsMapper models = mock(FlowModelsMapper.class);
        FlowNodeMapper nodes = mock(FlowNodeMapper.class);
        TaskMapper tasks = mock(TaskMapper.class);
        WorkflowDefinitionCompiler compiler = mock(WorkflowDefinitionCompiler.class);
        DeviceModelService deviceModels = mock(DeviceModelService.class);
        FlowModels subflow = new FlowModels();
        subflow.setId(2L);
        subflow.setFlowName("subflow");
        subflow.setNodes(JsonNodeSupport.arrayNode());
        when(models.selectById(2L)).thenReturn(subflow);
        when(compiler.compile(any(WorkflowModelDocument.class))).thenReturn(emptyCompilation());
        Task task = new Task();
        task.setFlowModelId(1L);
        when(tasks.selectList(any())).thenReturn(List.of(task));
        when(tasks.selectCount(any())).thenReturn(0L);
        FlowNode subflowNode = new FlowNode();
        subflowNode.setFlowModelId(1L);
        subflowNode.setNodeIdRef(1L);
        subflowNode.setNodeType("SUBFLOW_NODE");
        subflowNode.setSubFlowModelId(2L);
        when(nodes.selectList(any())).thenReturn(List.of(subflowNode));
        WorkflowService service = new WorkflowService(models, nodes, tasks, compiler, deviceModels);
        WorkflowModelDocument request = WorkflowModelDocuments.of("workflow");
        request.flowModelId(2L);
        request.flowModelName("subflowV2");
        request.setNodes(JsonNodeSupport.arrayNode());
        request.setInterfaceConnections(JsonNodeSupport.arrayNode());
        request.setPortConnections(JsonNodeSupport.arrayNode());

        assertThrows(IllegalStateException.class, () -> service.saveDefinition(request));
    }

    @Test
    void rejectsUnknownCapabilityAndExtraParameter() throws Exception {
        ServiceFixture fixture = semanticFixture();
        WorkflowModelDocument request = validDeviceWorkflow();
        ((ObjectNode) request.getNodes().get(0)).with("capability")
                .put("capabilityName", "missing")
                .with("capabilityParameters").put("extra", 1);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> fixture.service().saveDefinition(request));
        assertTrue(error.getMessage().contains("heater.capability.capabilityName"));
        assertTrue(error.getMessage().contains("missing"));
    }

    @Test
    void acceptsNullCapabilityParameterAsHoleOnSave() throws Exception {
        ServiceFixture fixture = semanticFixture();
        WorkflowModelDocument request = validDeviceWorkflow();
        ((ObjectNode) request.getNodes().get(0)).with("capability").with("capabilityParameters").putNull("target");

        assertDoesNotThrow(() -> fixture.service().saveDefinition(request));
    }

    @Test
    void rejectsFilledCapabilityParameterWithWrongType() throws Exception {
        ServiceFixture fixture = semanticFixture();
        WorkflowModelDocument request = validDeviceWorkflow();
        ((ObjectNode) request.getNodes().get(0)).with("capability").with("capabilityParameters").put("target", "hot");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> fixture.service().saveDefinition(request));
        assertTrue(error.getMessage().contains("heater.capability.capabilityParameters.target"));
    }

    @Test
    void rejectsAttributeMappingWithDifferentDataType() throws Exception {
        ServiceFixture fixture = semanticFixture();
        WorkflowModelDocument request = validDeviceWorkflow();
        ObjectNode variable = (ObjectNode) request.getNodes().get(0).withArray("internalVariables").get(0);
        variable.put("name", "temperature").put("dataType", "STRING").put("attributesMapping", "temperature");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> fixture.service().saveDefinition(request));
        assertTrue(error.getMessage().contains("attributesMapping"));
        assertTrue(error.getMessage().contains("不一致"));
    }

    @Test
    void acceptsStateMappingMatchingRegionType() throws Exception {
        ServiceFixture fixture = semanticFixture();
        WorkflowModelDocument request = validDeviceWorkflow();
        ArrayNode variables = ((ObjectNode) request.getNodes().get(0)).withArray("internalVariables");
        variables.addObject().put("name", "heaterState").put("dataType", "STRING").put("stateMapping", "Main");
        variables.addObject().put("name", "heaterException").put("dataType", "JSON").put("stateMapping", "Exception");

        assertDoesNotThrow(() -> fixture.service().validateDeviceConfiguration(request));
    }

    @Test
    void rejectsStateMappingToUnknownRegion() throws Exception {
        ServiceFixture fixture = semanticFixture();
        WorkflowModelDocument request = validDeviceWorkflow();
        ((ObjectNode) request.getNodes().get(0)).withArray("internalVariables").addObject()
                .put("name", "heaterState").put("dataType", "STRING").put("stateMapping", "Mode");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> fixture.service().validateDeviceConfiguration(request));
        assertTrue(error.getMessage().contains("stateMapping"), error.getMessage());
        assertTrue(error.getMessage().contains("Mode"), error.getMessage());
    }

    @Test
    void rejectsStateMappingWithWrongDataTypeForRegion() throws Exception {
        ServiceFixture fixture = semanticFixture();
        WorkflowModelDocument request = validDeviceWorkflow();
        ((ObjectNode) request.getNodes().get(0)).withArray("internalVariables").addObject()
                .put("name", "heaterException").put("dataType", "STRING").put("stateMapping", "Exception");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> fixture.service().validateDeviceConfiguration(request));
        assertTrue(error.getMessage().contains("JSON"), error.getMessage());
    }

    @Test
    void rejectsUnknownDeviceConnectionInterface() throws Exception {
        ServiceFixture fixture = semanticFixture();
        WorkflowModelDocument request = validDeviceWorkflow();
        request.setInterfaceConnections(devicePairConnections("missing_in", "Interface_state_out"));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> fixture.service().validateDeviceConfiguration(request));
        assertTrue(error.getMessage().contains("设备状态机不存在接口"));
        assertTrue(error.getMessage().contains("missing_in"));
    }

    @Test
    void rejectsDeviceConnectionInterfaceWithWrongDirection() throws Exception {
        ServiceFixture fixture = semanticFixture();
        WorkflowModelDocument request = validDeviceWorkflow();
        request.setInterfaceConnections(devicePairConnections("Interface_state_out", "Interface_state_out"));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> fixture.service().validateDeviceConfiguration(request));
        assertTrue(error.getMessage().contains("NODE_TO_DEVICE目标必须是设备IN+WORKFLOW接口"));
        assertTrue(error.getMessage().contains("Interface_state_out"));
    }

    @Test
    void acceptsDeviceConnectionInterfacesDeclaredOnTheModel() throws Exception {
        ServiceFixture fixture = semanticFixture();
        WorkflowModelDocument request = validDeviceWorkflow();
        request.setInterfaceConnections(devicePairConnections("Interface_workflow_in", "Interface_state_out"));

        assertDoesNotThrow(() -> fixture.service().validateDeviceConfiguration(request));
    }

    @Test
    void roundTripsSubFlowModelDescriptionThroughCapabilityJson() throws Exception {
        FlowModelsMapper models = mock(FlowModelsMapper.class);
        FlowNodeMapper nodes = mock(FlowNodeMapper.class);
        TaskMapper tasks = mock(TaskMapper.class);
        DeviceModelService deviceModels = mock(DeviceModelService.class);
        AtomicReference<FlowModels> savedModel = new AtomicReference<>();
        List<FlowNode> savedNodes = new ArrayList<>();
        FlowModels referenced = new FlowModels();
        referenced.setId(2L);
        referenced.setFlowName("test");
        referenced.setStatus("ACTIVE");
        when(models.selectById(any())).thenAnswer(invocation -> {
            long id = ((Number) invocation.getArgument(0)).longValue();
            return id == 2L ? referenced : savedModel.get();
        });
        doAnswer(invocation -> {
            FlowModels model = invocation.getArgument(0);
            model.setId(10L);
            savedModel.set(model);
            return 1;
        }).when(models).insert(any(FlowModels.class));
        doAnswer(invocation -> {
            savedNodes.add(invocation.getArgument(0));
            return 1;
        }).when(nodes).insert(any(FlowNode.class));
        when(nodes.selectList(any())).thenAnswer(invocation -> {
            List<FlowNode> list = new ArrayList<>(savedNodes);
            list.sort(Comparator.comparing(FlowNode::getNodeIdRef));
            return list;
        });
        WorkflowService service = new WorkflowService(models, nodes, tasks,
                new WorkflowDefinitionCompiler(), deviceModels);
        WorkflowModelDocument request = validSubflowWorkflow();
        ((ObjectNode) request.getNodes().get(1)).put("subFlowModelDescription", "机械臂打开装置");

        WorkflowDetailResponse saved = service.saveDefinition(request);
        WorkflowDetailResponse loaded = service.getDefinition(saved.getId());

        assertEquals("机械臂打开装置", loaded.getNodesDef().get(1).path("subFlowModelDescription").asText());
    }

    @Test
    void compileDefinitionPreservesNonContiguousNodeRefsAfterPublishingEditedActiveFlow() throws Exception {
        DraftLifecycleFixture fixture = draftLifecycleFixture();
        FlowModels activeV1 = seededActive(10L, 1);
        ArrayNode oldRefs = JsonNodeSupport.arrayNode();
        oldRefs.addObject().put("nodeIdRef", 1).put("nodeName", "start");
        oldRefs.addObject().put("nodeIdRef", 2).put("nodeName", "removed");
        oldRefs.addObject().put("nodeIdRef", 3).put("nodeName", "end");
        activeV1.setNodes(oldRefs);
        fixture.models().put(10L, activeV1);

        WorkflowModelDocument edited = startEndWorkflow();
        edited.flowModelId(10L);
        ObjectNode added = WorkflowNodeSystemContract.template("FUNC_NODE", "BRANCH");
        added.put("name", "addedBranch").put("nodeType", "FUNC_NODE").put("functionType", "BRANCH");
        added.putArray("internalVariables");
        added.putArray("ports");
        ObjectNode branchOut = added.withArray("interfaces").addObject();
        branchOut.put("name", "out1").put("direction", "OUT").put("interfaceType", "WORKFLOW");
        branchOut.putArray("allowedSignals").add("ACTIVE");
        ObjectNode outTrigger = branchOut.putArray("bindingTriggers").addObject();
        outTrigger.putObject("condition").put("object", "nodeLifecycleState").put("operator", "=").put("threshold", "RUNNING");
        outTrigger.putArray("actions")
                .add(JsonNodeSupport.objectNode().put("actionName", "UPDATE")
                        .set("payload", JsonNodeSupport.objectNode().put("updateType", "NODE_LIFECYCLE").put("targetName", "SUCCEEDED")))
                .add(JsonNodeSupport.objectNode().put("actionName", "EMIT")
                        .set("payload", JsonNodeSupport.objectNode().put("targetInterfaceName", "out1").put("signalName", "ACTIVE")));
        ((ArrayNode) edited.getNodes()).insert(1, added);
        ArrayNode connections = JsonNodeSupport.arrayNode();
        ObjectNode c1 = connections.addObject();
        c1.put("connectionType", "NODE_TO_NODE");
        c1.putObject("source").put("nodeName", "start").put("interfaceName", "Interface_workflow_out");
        c1.putObject("target").put("nodeName", "addedBranch").put("interfaceName", "Interface_workflow_in");
        ObjectNode c2 = connections.addObject();
        c2.put("connectionType", "NODE_TO_NODE");
        c2.putObject("source").put("nodeName", "addedBranch").put("interfaceName", "out1");
        c2.putObject("target").put("nodeName", "end").put("interfaceName", "Interface_workflow_in");
        edited.setInterfaceConnections(connections);

        var published = fixture.service().publish(edited);
        assertTrue(published.published(), () -> String.valueOf(published.issues()));
        Long v2Id = published.definition().getId();
        List<Long> persistedRefs = fixture.savedNodes().stream()
                .filter(n -> v2Id.equals(n.getFlowModelId()))
                .map(FlowNode::getNodeIdRef)
                .toList();
        assertEquals(3, new java.util.HashSet<>(persistedRefs).size());

        WorkflowDefinitionCompiler.CompiledWorkflow compiled = fixture.service().compileDefinition(v2Id);
        assertEquals(1L, compiled.refsByNodeName().get("start"));
        assertEquals(3L, compiled.refsByNodeName().get("end"));
        assertEquals(4L, compiled.refsByNodeName().get("addedBranch"));
        assertEquals(new java.util.HashSet<>(persistedRefs), compiled.nodes().keySet());
    }

    @Test
    void assignNodeRefsNeverProducesDuplicateRefsWhenRequestedCollidesWithExistingName() throws Exception {
        DraftLifecycleFixture fixture = draftLifecycleFixture();
        FlowModels activeV1 = seededActive(20L, 1);
        ArrayNode oldRefs = JsonNodeSupport.arrayNode();
        oldRefs.addObject().put("nodeIdRef", 1).put("nodeName", "start");
        oldRefs.addObject().put("nodeIdRef", 2).put("nodeName", "end");
        activeV1.setNodes(oldRefs);
        fixture.models().put(20L, activeV1);

        WorkflowModelDocument edited = startEndWorkflow();
        edited.flowModelId(20L);
        // Simulate stale requested nodeIdRef on start colliding with end's old ref 2.
        ((ObjectNode) edited.getNodes().get(0)).put("nodeIdRef", 2);

        var published = fixture.service().publish(edited);
        assertTrue(published.published());
        Long v2Id = published.definition().getId();
        List<Long> persistedRefs = fixture.savedNodes().stream()
                .filter(n -> v2Id.equals(n.getFlowModelId()))
                .map(FlowNode::getNodeIdRef)
                .toList();
        assertEquals(2, new java.util.HashSet<>(persistedRefs).size());
        WorkflowDefinitionCompiler.CompiledWorkflow compiled = fixture.service().compileDefinition(v2Id);
        assertEquals(new java.util.HashSet<>(persistedRefs), compiled.nodes().keySet());
    }

    private ServiceFixture semanticFixture() throws Exception {
        FlowModelsMapper models = mock(FlowModelsMapper.class);
        FlowNodeMapper nodes = mock(FlowNodeMapper.class);
        TaskMapper tasks = mock(TaskMapper.class);
        WorkflowDefinitionCompiler compiler = mock(WorkflowDefinitionCompiler.class);
        DeviceModelService deviceModels = mock(DeviceModelService.class);
        when(compiler.compile(any(WorkflowModelDocument.class))).thenReturn(emptyCompilation());
        when(deviceModels.getById(anyString())).thenReturn(deviceModel());
        return new ServiceFixture(new WorkflowService(models, nodes, tasks, compiler, deviceModels));
    }

    private WorkflowDefinitionCompiler.CompiledWorkflow emptyCompilation() {
        return new WorkflowDefinitionCompiler.CompiledWorkflow(Map.of(), Map.of(), Map.of(), Map.of(), 1, 2);
    }

    private DeviceModels deviceModel() throws Exception {
        DeviceModels model = new DeviceModels();
        model.setCapabilities(JsonNodeSupport.MAPPER.readTree("[{\"capabilityName\":\"heat\",\"parameters\":[{\"name\":\"target\",\"dataType\":\"DOUBLE\"}]}]"));
        model.setAttributes(JsonNodeSupport.MAPPER.readTree("[{\"attributeName\":\"temperature\",\"dataType\":\"DOUBLE\"}]"));
        model.setOpState(JsonNodeSupport.MAPPER.readTree("""
                {"regions":[{"regionName":"Main","regionType":"OPERATIONAL","initialStateName":"停止"},
                            {"regionName":"Exception","regionType":"EXCEPTION","initialStateName":""}]}
                """));
        model.setStateMachineInterfaces(JsonNodeSupport.MAPPER.readTree("""
                [{"name":"Interface_workflow_in","direction":"IN","interfaceType":"WORKFLOW"},
                 {"name":"Interface_state_out","direction":"OUT","interfaceType":"STATE"}]
                """));
        return model;
    }

    private WorkflowModelDocument validDeviceWorkflow() throws Exception {
        WorkflowModelDocument request = WorkflowModelDocuments.of("workflow");
        request.flowModelName("device-test");
        request.setNodes(JsonNodeSupport.MAPPER.readTree("[{\"name\":\"heater\",\"nodeType\":\"DEV_NODE\",\"deviceModelId\":1,\"capability\":{\"capabilityName\":\"heat\",\"capabilityParameters\":{\"target\":30}},\"internalVariables\":[{\"name\":\"temp\",\"dataType\":\"DOUBLE\"}],\"lifecycle\":{\"initialStateName\":\"PENDING\",\"states\":[\"PENDING\",\"RUNNING\",\"SUCCEEDED\",\"FAILED\",\"TERMINATING\",\"TERMINATED\"],\"transitions\":[{\"fromStateName\":\"PENDING\",\"toStateName\":\"RUNNING\"},{\"fromStateName\":\"PENDING\",\"toStateName\":\"TERMINATED\"},{\"fromStateName\":\"RUNNING\",\"toStateName\":\"SUCCEEDED\"},{\"fromStateName\":\"RUNNING\",\"toStateName\":\"FAILED\"},{\"fromStateName\":\"RUNNING\",\"toStateName\":\"TERMINATING\"},{\"fromStateName\":\"TERMINATING\",\"toStateName\":\"TERMINATED\"},{\"fromStateName\":\"TERMINATING\",\"toStateName\":\"FAILED\"}]},\"interfaces\":[{\"name\":\"Interface_workflow_in\",\"direction\":\"IN\",\"interfaceType\":\"WORKFLOW\",\"allowedSignals\":[\"ACTIVE\"],\"bindingTriggers\":[{\"condition\":{\"object\":\"inputSignalName\",\"operator\":\"=\",\"threshold\":\"ACTIVE\"},\"action\":\"startDevice\"}]},{\"name\":\"Interface_state_out\",\"direction\":\"OUT\",\"interfaceType\":\"STATE\",\"allowedSignals\":[\"WF_EXECUTE_START\"]},{\"name\":\"Interface_state_in\",\"direction\":\"IN\",\"interfaceType\":\"STATE\",\"allowedSignals\":[\"CMD_STATE\",\"OP_STATE\"],\"bindingTriggers\":[{\"condition\":{\"object\":\"inputPayload.stateName\",\"operator\":\"=\",\"threshold\":\"COMPLETED\"},\"action\":\"completeNode\"}]},{\"name\":\"Interface_workflow_out\",\"direction\":\"OUT\",\"interfaceType\":\"WORKFLOW\",\"allowedSignals\":[\"ACTIVE\"]}],\"ports\":[],\"actions\":[{\"actionName\":\"startDevice\",\"actionType\":\"EMIT\",\"targetInterfaceName\":\"Interface_state_out\",\"signalName\":\"WF_EXECUTE_START\"},{\"actionName\":\"completeNode\",\"actionType\":\"EMIT\",\"targetInterfaceName\":\"Interface_workflow_out\",\"signalName\":\"ACTIVE\"}]}]"));
        request.setInterfaceConnections(JsonNodeSupport.arrayNode());
        request.setPortConnections(JsonNodeSupport.arrayNode());
        return request;
    }

    private ArrayNode devicePairConnections(String toDeviceInterface, String fromDeviceInterface) {
        ArrayNode connections = JsonNodeSupport.arrayNode();
        ObjectNode outbound = connections.addObject();
        outbound.put("connectionType", "NODE_TO_DEVICE");
        outbound.putObject("source").put("nodeName", "heater").put("interfaceName", "Interface_state_out");
        outbound.putObject("target").put("deviceModelId", 1).put("interfaceName", toDeviceInterface);
        ObjectNode inbound = connections.addObject();
        inbound.put("connectionType", "DEVICE_TO_NODE");
        inbound.putObject("source").put("deviceModelId", 1).put("interfaceName", fromDeviceInterface);
        inbound.putObject("target").put("nodeName", "heater").put("interfaceName", "Interface_state_in");
        return connections;
    }

    private WorkflowModelDocument startEndWorkflow() throws Exception {
        WorkflowModelDocument request = WorkflowModelDocuments.of("workflow");
        request.flowModelName("published-flow");

        ObjectNode start = WorkflowNodeSystemContract.template("FUNC_NODE", "START");
        start.put("name", "start").put("nodeType", "FUNC_NODE").put("functionType", "START");
        start.putArray("internalVariables");
        start.putArray("ports");

        ObjectNode end = WorkflowNodeSystemContract.template("FUNC_NODE", "END");
        end.put("name", "end").put("nodeType", "FUNC_NODE").put("functionType", "END");
        end.putArray("internalVariables");
        end.putArray("ports");

        request.setNodes(JsonNodeSupport.arrayNode().add(start).add(end));
        request.setInterfaceConnections(JsonNodeSupport.MAPPER.readTree("[{\"connectionType\":\"NODE_TO_NODE\",\"source\":{\"nodeName\":\"start\",\"interfaceName\":\"Interface_workflow_out\"},\"target\":{\"nodeName\":\"end\",\"interfaceName\":\"Interface_workflow_in\"}}]"));
        request.setPortConnections(JsonNodeSupport.arrayNode());
        return request;
    }

    private WorkflowModelDocument validSubflowWorkflow() throws Exception {
        WorkflowModelDocument request = WorkflowModelDocuments.of("workflow");
        request.flowModelName("subflow-parent");

        ObjectNode start = WorkflowNodeSystemContract.template("FUNC_NODE", "START");
        start.put("name", "start").put("nodeType", "FUNC_NODE").put("functionType", "START");
        start.putArray("internalVariables");
        start.putArray("ports");

        ObjectNode subflow = WorkflowNodeSystemContract.template("SUBFLOW_NODE", null);
        subflow.put("name", "subflow").put("nodeType", "SUBFLOW_NODE")
                .put("subFlowModelId", 2).put("subFlowModelDescription", "");
        subflow.putArray("internalVariables");
        subflow.putArray("ports");

        ObjectNode end = WorkflowNodeSystemContract.template("FUNC_NODE", "END");
        end.put("name", "end").put("nodeType", "FUNC_NODE").put("functionType", "END");
        end.putArray("internalVariables");
        end.putArray("ports");

        request.setNodes(JsonNodeSupport.arrayNode().add(start).add(subflow).add(end));
        request.setInterfaceConnections(JsonNodeSupport.MAPPER.readTree("[{\"connectionType\":\"NODE_TO_NODE\",\"source\":{\"nodeName\":\"start\",\"interfaceName\":\"Interface_workflow_out\"},\"target\":{\"nodeName\":\"subflow\",\"interfaceName\":\"Interface_workflow_in\"}},{\"connectionType\":\"NODE_TO_NODE\",\"source\":{\"nodeName\":\"subflow\",\"interfaceName\":\"Interface_workflow_out\"},\"target\":{\"nodeName\":\"end\",\"interfaceName\":\"Interface_workflow_in\"}}]"));
        request.setPortConnections(JsonNodeSupport.arrayNode());
        return request;
    }

    private record ServiceFixture(WorkflowService service) {
}
    private DraftLifecycleFixture draftLifecycleFixture() {
        Map<Long, FlowModels> models = new LinkedHashMap<>();
        List<FlowNode> savedNodes = new ArrayList<>();
        AtomicReference<FlowModels> savedModel = new AtomicReference<>();
        FlowModelsMapper modelMapper = mock(FlowModelsMapper.class);
        FlowNodeMapper nodeMapper = mock(FlowNodeMapper.class);
        TaskMapper taskMapper = mock(TaskMapper.class);
        DeviceModelService deviceModels = mock(DeviceModelService.class);
        when(modelMapper.selectById(any())).thenAnswer(invocation -> models.get(((Number) invocation.getArgument(0)).longValue()));
        when(modelMapper.selectByPredecessorId(any())).thenAnswer(invocation -> {
            Object argument = invocation.getArgument(0);
            if (!(argument instanceof Number)) return null;
            long predecessorId = ((Number) argument).longValue();
            return models.values().stream()
                    .filter(model -> model.getPredecessorId() != null && model.getPredecessorId() == predecessorId)
                    .min(Comparator.comparing(FlowModels::getId))
                    .orElse(null);
        });
        AtomicLong nextId = new AtomicLong(1);
        doAnswer(invocation -> {
            FlowModels model = invocation.getArgument(0);
            if (model.getId() == null) model.setId(nextId.getAndIncrement());
            models.put(model.getId(), model);
            savedModel.set(model);
            return 1;
        }).when(modelMapper).insert(any(FlowModels.class));
        doAnswer(invocation -> {
            Object argument = invocation.getArgument(0);
            if (argument instanceof Number) models.remove(((Number) argument).longValue());
            return 1;
        }).when(modelMapper).deleteById(any(java.io.Serializable.class));
        doAnswer(invocation -> {
            savedNodes.add(invocation.getArgument(0));
            return 1;
        }).when(nodeMapper).insert(any(FlowNode.class));
        when(nodeMapper.selectList(any())).thenAnswer(invocation -> List.copyOf(savedNodes));
        WorkflowService service = new WorkflowService(modelMapper, nodeMapper, taskMapper,
                new WorkflowDefinitionCompiler(), deviceModels);
        return new DraftLifecycleFixture(service, models, savedModel, savedNodes, modelMapper, nodeMapper, taskMapper);
    }

    @Test
    void devNodeFixedDeviceInstanceIdRoundTripsWithoutPollutingCapability() throws Exception {
        DraftLifecycleFixture fixture = draftLifecycleFixture();
        com.smartlab.management.mapper.resource.device.DeviceInstancesMapper instanceMapper =
                mock(com.smartlab.management.mapper.resource.device.DeviceInstancesMapper.class);
        com.smartlab.management.entity.resource.device.DeviceInstances validInst =
                new com.smartlab.management.entity.resource.device.DeviceInstances();
        validInst.setId(55L);
        validInst.setDeviceModelId(7L);
        validInst.setLifecycleStatus("IN_USE");
        com.smartlab.management.entity.resource.device.DeviceInstances wrongModelInst =
                new com.smartlab.management.entity.resource.device.DeviceInstances();
        wrongModelInst.setId(99L);
        wrongModelInst.setDeviceModelId(8L);
        wrongModelInst.setLifecycleStatus("IN_USE");
        when(instanceMapper.selectById(55L)).thenReturn(validInst);
        when(instanceMapper.selectById(99L)).thenReturn(wrongModelInst);
        fixture.service().setDeviceInstancesMapper(instanceMapper);

        ObjectNode devNode = JsonNodeSupport.objectNode();
        devNode.put("name", "heat");
        devNode.put("nodeType", "DEV_NODE");
        devNode.put("deviceModelId", 7L);
        devNode.put("deviceInstanceId", 55L);
        devNode.putObject("capability").put("capabilityName", "HEAT");

        WorkflowModelDocument draft = incompleteRequest();
        draft.setNodes(JsonNodeSupport.arrayNode().add(devNode));
        WorkflowPreparationResponse saved = fixture.service().saveDraft(draft);

        // Stored inside FLOW_NODE.capability JSONB, lifted back to top-level on read
        assertEquals(1, fixture.savedNodes().size());
        assertEquals(55L, fixture.savedNodes().get(0).getCapability().path("deviceInstanceId").asLong());
        WorkflowDetailResponse loaded = fixture.service().getDefinition(saved.definition().getId());
        com.fasterxml.jackson.databind.JsonNode loadedNode = loaded.getNodesDef().get(0);
        assertEquals(55L, loadedNode.path("deviceInstanceId").asLong());
        assertFalse(loadedNode.path("capability").has("deviceInstanceId"));

        // Mismatched device model triggers IllegalArgumentException on saveDefinition
        ServiceFixture semantic = semanticFixture();
        semantic.service().setDeviceInstancesMapper(instanceMapper);
        WorkflowModelDocument badRequest = validDeviceWorkflow();
        ((ObjectNode) badRequest.getNodes().get(0)).put("deviceInstanceId", 99L);
        IllegalArgumentException err = assertThrows(IllegalArgumentException.class,
                () -> semantic.service().saveDefinition(badRequest));
        assertTrue(err.getMessage().contains("设备实例与当前设备模型不匹配"));
    }

    private FlowModels seededActive(Long id, int version) {
        FlowModels active = new FlowModels();
        active.setId(id);
        active.setFlowName("published-flow");
        active.setStatus("ACTIVE");
        active.setVersion(version);
        active.setNodes(JsonNodeSupport.arrayNode());
        return active;
    }

    private WorkflowModelDocument incompleteRequest() {
        WorkflowModelDocument request = WorkflowModelDocuments.of("workflow");
        request.flowModelName("incomplete");
        request.setNodes(JsonNodeSupport.arrayNode());
        request.setInterfaceConnections(JsonNodeSupport.arrayNode());
        request.setPortConnections(JsonNodeSupport.arrayNode());
        return request;
    }

    @Test
    void publishingNewVersionSyncsPendingTasksAndLeavesRunningTasksOnOldVersion() throws Exception {
        DraftLifecycleFixture fixture = draftLifecycleFixture();
        FlowModels active = seededActive(7L, 1);
        fixture.models().put(7L, active);

        Task pending = new Task();
        pending.setId(100L);
        pending.setFlowModelId(7L);
        pending.setTaskStatus("PENDING");
        ObjectNode resourceMap = JsonNodeSupport.objectNode();
        resourceMap.put("formatVersion", 2);
        resourceMap.putObject("deviceBindings").putObject("7:1").put("deviceInstanceId", 55L);
        pending.setResourceMap(resourceMap);

        Task running = new Task();
        running.setId(101L);
        running.setFlowModelId(7L);
        running.setTaskStatus("RUNNING");

        // evaluateForPublish + persistPrepared check task references, then syncPendingTasks loads PENDING tasks
        when(fixture.taskMapper().selectList(any())).thenReturn(
                List.of(pending, running),
                List.of(pending, running),
                List.of(pending));

        WorkflowModelDocument edit = startEndWorkflow();
        edit.flowModelId(7L);
        WorkflowPreparationResponse published = fixture.service().publish(edit);
        Long newId = published.definition().getId();

        assertNotEquals(7L, newId);
        assertEquals(newId, pending.getFlowModelId());
        assertTrue(pending.getResourceMap().path("deviceBindings").has(newId + ":1"));
        assertEquals(55L, pending.getResourceMap().path("deviceBindings").path(newId + ":1").path("deviceInstanceId").asLong());
        assertEquals(7L, running.getFlowModelId());
    }

    private record DraftLifecycleFixture(WorkflowService service, Map<Long, FlowModels> models,
                                         AtomicReference<FlowModels> savedModel, List<FlowNode> savedNodes,
                                         FlowModelsMapper modelMapper, FlowNodeMapper nodeMapper,
                                         TaskMapper taskMapper) {
        void markReferencedByTask(long flowModelId) {
            Task ref = new Task();
            ref.setFlowModelId(flowModelId);
            ref.setTaskStatus("RUNNING");
            when(taskMapper.selectList(any())).thenReturn(List.of(ref));
        }
    }
}
