package com.smartlab.management.service.db.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartlab.engine.workflow.WorkflowDefinitionCompiler;
import com.smartlab.global.util.JsonNodeSupport;
import com.smartlab.management.dto.workflow.CapabilityParameterRequirement;
import com.smartlab.management.dto.workflow.DeviceBindingRequirement;
import com.smartlab.management.dto.workflow.TaskDeviceBindingRequest;
import com.smartlab.management.dto.workflow.WorkflowDetailResponse;
import com.smartlab.management.dto.workflow.WorkflowIssue;
import com.smartlab.management.dto.workflow.WorkflowModelDocuments;
import com.smartlab.management.entity.resource.device.DeviceInstances;
import com.smartlab.management.entity.resource.device.DeviceModels;
import com.smartlab.management.entity.workflow.TaskExecutionKind;
import com.smartlab.management.entity.workflow.FlowNode;
import com.smartlab.management.entity.workflow.Task;
import com.smartlab.management.entity.workflow.TaskStep;
import com.smartlab.management.mapper.resource.device.DeviceInstancesMapper;
import com.smartlab.management.mapper.resource.device.DeviceModelsMapper;
import com.smartlab.management.mapper.workflow.FlowNodeMapper;
import com.smartlab.management.mapper.workflow.TaskStepMapper;
import com.smartlab.management.service.db.resource.adapter.VirtualLeaseService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkflowTaskResourceServiceTest {
    @Test
    void requirementsKeepSlotIdWhenNodeIsRenamedAndDefinitionsAreReordered() {
        WorkflowService workflows = mock(WorkflowService.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(workflows, mock(DeviceInstancesMapper.class), mock(DeviceModelsMapper.class), mock(TaskStepMapper.class), mock(FlowNodeMapper.class));
        WorkflowDetailResponse detail = new WorkflowDetailResponse(); detail.setId(1L); detail.setName("root"); detail.setVersion(1);
        ObjectNode heat = JsonNodeSupport.objectNode(); heat.put("name", "heat"); heat.put("nodeType", "DEV_NODE"); heat.put("deviceModelId", 7L);
        ObjectNode cool = JsonNodeSupport.objectNode(); cool.put("name", "cool"); cool.put("nodeType", "DEV_NODE"); cool.put("deviceModelId", 8L);
        Map<Long, JsonNode> before = new java.util.LinkedHashMap<>(); before.put(12L, heat); before.put(18L, cool);
        ObjectNode renamedHeat = heat.deepCopy(); renamedHeat.put("name", "renamedHeat"); ObjectNode renamedCool = cool.deepCopy(); renamedCool.put("name", "renamedCool");
        Map<Long, JsonNode> after = new java.util.LinkedHashMap<>(); after.put(18L, renamedCool); after.put(12L, renamedHeat);
        when(workflows.getDefinition(1L)).thenReturn(detail);
        when(workflows.compileDefinition(1L)).thenReturn(new WorkflowDefinitionCompiler.CompiledWorkflow(before, Map.of(), Map.of(), Map.of("heat", 12L, "cool", 18L), 12L, 18L), new WorkflowDefinitionCompiler.CompiledWorkflow(after, Map.of(), Map.of(), Map.of("renamedHeat", 12L, "renamedCool", 18L), 12L, 18L));
        assertEquals(List.of("1:12", "1:18"), service.requirements(1L).bindings().stream().map(DeviceBindingRequirement::slotId).toList());
        assertEquals(List.of("1:12", "1:18"), service.requirements(1L).bindings().stream().map(DeviceBindingRequirement::slotId).toList());
    }

    @Test
    void requirementsRejectSubflowCycle() {
        WorkflowService workflows = mock(WorkflowService.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(workflows, mock(DeviceInstancesMapper.class), mock(DeviceModelsMapper.class), mock(TaskStepMapper.class), mock(FlowNodeMapper.class));
        WorkflowDetailResponse first = new WorkflowDetailResponse(); first.setId(1L); first.setName("A");
        WorkflowDetailResponse second = new WorkflowDetailResponse(); second.setId(2L); second.setName("B");
        ObjectNode aToB = JsonNodeSupport.objectNode(); aToB.put("name", "toB"); aToB.put("nodeType", "SUBFLOW_NODE"); aToB.put("subFlowModelId", 2L);
        ObjectNode bToA = JsonNodeSupport.objectNode(); bToA.put("name", "toA"); bToA.put("nodeType", "SUBFLOW_NODE"); bToA.put("subFlowModelId", 1L);
        when(workflows.getDefinition(1L)).thenReturn(first); when(workflows.getDefinition(2L)).thenReturn(second);
        when(workflows.compileDefinition(1L)).thenReturn(new WorkflowDefinitionCompiler.CompiledWorkflow(Map.of(1L, aToB), Map.of(), Map.of(), Map.of("toB", 1L), 1L, 1L));
        when(workflows.compileDefinition(2L)).thenReturn(new WorkflowDefinitionCompiler.CompiledWorkflow(Map.of(2L, bToA), Map.of(), Map.of(), Map.of("toA", 2L), 2L, 2L));
        assertThrows(IllegalStateException.class, () -> service.requirements(1L));
    }
    @Test
    void rejectsConflictingSlotAndLegacyBindings() {
        WorkflowService workflows = mock(WorkflowService.class);
        DeviceInstancesMapper instances = mock(DeviceInstancesMapper.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(workflows, instances, mock(DeviceModelsMapper.class),
                mock(TaskStepMapper.class), mock(FlowNodeMapper.class));
        stubWorkflow(workflows, 3L, 7L);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.resolveDeviceInstance(3L, "heat", resourceMapWithBindings("3:1", 7L, 55L, "root/heat", 7L, 56L)));

        assertEquals("同一设备绑定槽位存在不一致的别名值: 3:1", error.getMessage());
    }

    @Test
    void acceptsMatchingSlotAndLegacyBindingsWithoutDuplicatingBoundInstances() {
        WorkflowService workflows = mock(WorkflowService.class);
        DeviceInstancesMapper instances = mock(DeviceInstancesMapper.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(workflows, instances, mock(DeviceModelsMapper.class),
                mock(TaskStepMapper.class), mock(FlowNodeMapper.class));
        stubWorkflow(workflows, 3L, 7L);
        when(instances.selectById(55L)).thenReturn(instance(55L, 7L, "IN_USE"));
        ObjectNode map = resourceMapWithBindings("3:1", 7L, 55L, "root/heat", 7L, 55L);

        assertEquals(55L, service.resolveDeviceInstance(3L, "heat", map).getId());
        assertEquals(java.util.Set.of(55L), service.boundDeviceInstanceIds(map));
    }
    @Test
    void requirementsUseNodeRefsForIdentityAndNamesOnlyForDisplay() {
        WorkflowService workflows = mock(WorkflowService.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(
                workflows, mock(DeviceInstancesMapper.class), mock(DeviceModelsMapper.class),
                mock(TaskStepMapper.class), mock(FlowNodeMapper.class));
        stubRequirementsWithRepeatedSubFlow(workflows);

        List<DeviceBindingRequirement> result = service.requirements(1L).bindings();

        assertEquals(List.of("1:12/2:31", "1:18/2:31"),
                result.stream().map(DeviceBindingRequirement::slotId).toList());
        assertEquals(List.of("主流程 / 加热A / 温控", "主流程 / 加热B / 温控"),
                result.stream().map(DeviceBindingRequirement::occurrencePath).toList());
    }
    @Test
    void keepsSeparateBindingPathsWhenTheSameSubFlowModelAppearsTwice() {
        WorkflowService workflows = mock(WorkflowService.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(
                workflows, mock(DeviceInstancesMapper.class), mock(DeviceModelsMapper.class),
                mock(TaskStepMapper.class), mock(FlowNodeMapper.class));
        stubRepeatedSubFlow(workflows);

        List<WorkflowTaskResourceService.DeviceBindingSlot> slots = service.deviceBindingSlots(10L);

        assertEquals(List.of("root/openLidFirst/armUp", "root/openLidSecond/armUp"),
                slots.stream().map(WorkflowTaskResourceService.DeviceBindingSlot::bindingKey).toList());
        assertEquals(List.of(20L, 20L),
                slots.stream().map(WorkflowTaskResourceService.DeviceBindingSlot::flowModelId).toList());
        assertEquals(List.of(7L, 7L),
                slots.stream().map(WorkflowTaskResourceService.DeviceBindingSlot::deviceModelId).toList());
    }

    @Test
    void resolvesNestedDeviceBindingFromTaskStepParentChain() {
        WorkflowService workflows = mock(WorkflowService.class);
        DeviceInstancesMapper instances = mock(DeviceInstancesMapper.class);
        TaskStepMapper steps = mock(TaskStepMapper.class);
        FlowNodeMapper nodes = mock(FlowNodeMapper.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(
                workflows, instances, mock(DeviceModelsMapper.class), steps, nodes);
        stubRepeatedSubFlow(workflows);
        when(instances.selectById(55L)).thenReturn(instance(55L, 7L, "IN_USE"));

        FlowNode parentNode = flowNode(1000L, 10L, 1L, "SUBFLOW_NODE", null);
        FlowNode childNode = flowNode(2000L, 20L, 1L, "DEV_NODE", 7L);
        TaskStep parentStep = step(100L, 1000L, null);
        TaskStep childStep = step(101L, 2000L, 100L);
        when(steps.selectById(100L)).thenReturn(parentStep);
        when(nodes.selectById(1000L)).thenReturn(parentNode);

        Task task = new Task();
        task.setResourceMap(resourceMap("root/openLidFirst/armUp", 7L, 55L));

        assertEquals(55L, service.resolveDeviceInstance(task, childStep, childNode).getId());
    }

    @Test
    void simulationResolveRemapsPhysicalBindingToVirtualInstance() {
        WorkflowService workflows = mock(WorkflowService.class);
        DeviceInstancesMapper instances = mock(DeviceInstancesMapper.class);
        TaskStepMapper steps = mock(TaskStepMapper.class);
        FlowNodeMapper nodes = mock(FlowNodeMapper.class);
        VirtualLeaseService leases = mock(VirtualLeaseService.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(
                workflows, instances, mock(DeviceModelsMapper.class), steps, nodes);
        service.setVirtualLeaseService(leases);
        stubRepeatedSubFlow(workflows);
        when(instances.selectById(55L)).thenReturn(instance(55L, 7L, "IN_USE"));
        DeviceInstances virtual = instance(99L, 7L, "IN_USE");
        when(leases.requireActiveVirtual(55L, 3L)).thenReturn(virtual);

        FlowNode parentNode = flowNode(1000L, 10L, 1L, "SUBFLOW_NODE", null);
        FlowNode childNode = flowNode(2000L, 20L, 1L, "DEV_NODE", 7L);
        TaskStep parentStep = step(100L, 1000L, null);
        TaskStep childStep = step(101L, 2000L, 100L);
        when(steps.selectById(100L)).thenReturn(parentStep);
        when(nodes.selectById(1000L)).thenReturn(parentNode);

        Task task = new Task();
        task.setId(3L);
        task.setExecutionKind(TaskExecutionKind.SIMULATION);
        task.setResourceMap(resourceMap("root/openLidFirst/armUp", 7L, 55L));

        assertEquals(99L, service.resolveDeviceInstance(task, childStep, childNode).getId());
    }

    @Test
    void resolvesTaskDeviceBindingForDevNode() {
        WorkflowService workflows = mock(WorkflowService.class);
        DeviceInstancesMapper instances = mock(DeviceInstancesMapper.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(workflows, instances, mock(DeviceModelsMapper.class),
                mock(TaskStepMapper.class), mock(FlowNodeMapper.class));
        stubWorkflow(workflows, 3L, 7L);
        when(instances.selectById(55L)).thenReturn(instance(55L, 7L, "IN_USE"));

        ObjectNode resourceMap = resourceMap("root/heat", 7L, 55L);

        assertEquals(55L, service.resolveDeviceInstance(3L, "heat", resourceMap).getId());
    }

    @Test
    void rejectsTaskBindingWhoseInstanceModelDoesNotMatchDevNode() {
        WorkflowService workflows = mock(WorkflowService.class);
        DeviceInstancesMapper instances = mock(DeviceInstancesMapper.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(workflows, instances, mock(DeviceModelsMapper.class),
                mock(TaskStepMapper.class), mock(FlowNodeMapper.class));
        stubWorkflow(workflows, 3L, 7L);
        when(instances.selectById(55L)).thenReturn(instance(55L, 8L, "IN_USE"));

        assertThrows(IllegalStateException.class, () -> service.validate(3L, resourceMap("root/heat", 7L, 55L)));
    }

    @Test
    void rejectsMissingAndUnknownTaskBindings() {
        WorkflowService workflows = mock(WorkflowService.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(workflows, mock(DeviceInstancesMapper.class), mock(DeviceModelsMapper.class),
                mock(TaskStepMapper.class), mock(FlowNodeMapper.class));
        stubWorkflow(workflows, 3L, 7L);

        assertThrows(IllegalArgumentException.class, () -> service.validate(3L, JsonNodeSupport.objectNode()));
        assertThrows(IllegalStateException.class, () -> service.validate(3L, resourceMap("root/unknown", 7L, 55L)));
    }

    @Test
    void requirementsExposeCapabilityHolesAndPrepareStoresOnlyFilledHoles() throws Exception {
        WorkflowService workflows = mock(WorkflowService.class);
        DeviceModelsMapper models = mock(DeviceModelsMapper.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(workflows, mock(DeviceInstancesMapper.class), models,
                mock(TaskStepMapper.class), mock(FlowNodeMapper.class));
        stubHeatCapabilityWorkflow(workflows, models, 3L, 7L);

        DeviceBindingRequirement requirement = service.requirements(3L).bindings().get(0);
        assertEquals(List.of("duration", "target"), requirement.capabilityParameters().stream().map(CapabilityParameterRequirement::name).toList());
        assertEquals(List.of(false, true), requirement.capabilityParameters().stream().map(CapabilityParameterRequirement::hole).toList());
        assertEquals("heat", requirement.capabilityName());
        assertEquals("恒温加热", requirement.capabilityDisplayName());

        ObjectNode supplied = JsonNodeSupport.objectNode().put("target", 80).put("duration", 99);
        WorkflowTaskResourceService.PreparedTaskResources prepared = service.prepare(3L, List.of(new TaskDeviceBindingRequest("3:1", 55L, supplied)));
        JsonNode stored = prepared.resourceMap().path("deviceBindings").path("3:1").path("capabilityParameters");
        assertEquals(80, stored.path("target").asInt());
        assertFalse(stored.has("duration"));
        assertTrue(prepared.issues().stream().anyMatch(issue -> "TASK_BINDING_PARAM_UNEXPECTED".equals(issue.code())));
    }

    @Test
    void simulationPrepareRequiresPhysicalInstance() {
        WorkflowService workflows = mock(WorkflowService.class);
        DeviceInstancesMapper instances = mock(DeviceInstancesMapper.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(
                workflows, instances, mock(DeviceModelsMapper.class),
                mock(TaskStepMapper.class), mock(FlowNodeMapper.class));
        stubWorkflow(workflows, 3L, 7L);

        WorkflowTaskResourceService.PreparedTaskResources prepared = service.prepare(
                3L, List.of(), TaskExecutionKind.SIMULATION);

        assertTrue(prepared.issues().stream().anyMatch(issue -> "TASK_BINDING_MISSING".equals(issue.code())));
        assertFalse(prepared.resourceMap().path("deviceBindings").has("3:1"));
    }

    @Test
    void inspectReportsMissingAndTypeMismatchedHoleParameters() throws Exception {
        WorkflowService workflows = mock(WorkflowService.class);
        DeviceModelsMapper models = mock(DeviceModelsMapper.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(workflows, mock(DeviceInstancesMapper.class), models,
                mock(TaskStepMapper.class), mock(FlowNodeMapper.class));
        stubHeatCapabilityWorkflow(workflows, models, 3L, 7L);

        ObjectNode missing = resourceMap("3:1", 7L, 55L);
        assertTrue(service.inspectCapabilityParameters(3L, missing).stream().anyMatch(issue -> "TASK_BINDING_PARAM_MISSING".equals(issue.code())));

        ObjectNode wrongType = resourceMap("3:1", 7L, 55L);
        ((ObjectNode) wrongType.path("deviceBindings").path("3:1")).set("capabilityParameters", JsonNodeSupport.objectNode().put("target", "hot"));
        assertTrue(service.inspectCapabilityParameters(3L, wrongType).stream().anyMatch(issue -> "TASK_BINDING_PARAM_TYPE".equals(issue.code())));
        assertTrue(service.inspectCapabilityParameters(3L, wrongType).stream().noneMatch(issue -> "TASK_BINDING_PARAM_MISSING".equals(issue.code())));
    }

    @Test
    void optionalHoleMayStayBlank() throws Exception {
        WorkflowService workflows = mock(WorkflowService.class);
        DeviceModelsMapper models = mock(DeviceModelsMapper.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(workflows, mock(DeviceInstancesMapper.class), models,
                mock(TaskStepMapper.class), mock(FlowNodeMapper.class));
        stubHeatCapabilityWorkflow(workflows, models, 3L, 7L);
        DeviceModels model = models.selectById(7L);
        ((ObjectNode) model.getCapabilities().get(0).path("parameters").get(1)).put("required", false);

        ObjectNode missing = resourceMap("3:1", 7L, 55L);
        assertTrue(service.inspectCapabilityParameters(3L, missing).stream().noneMatch(issue -> "TASK_BINDING_PARAM_MISSING".equals(issue.code())));

        FlowNode node = flowNode(10L, 3L, 1L, "DEV_NODE", 7L);
        node.setCapability(JsonNodeSupport.MAPPER.readTree("{\"capabilityName\":\"heat\",\"capabilityParameters\":{\"duration\":30}}"));
        Task task = new Task();
        task.setResourceMap(resourceMap("root/heat", 7L, 55L));
        JsonNode effective = service.resolveCapabilityParameters(task, step(1L, 10L, null), node);
        assertEquals(30, effective.path("duration").asInt());
        assertFalse(effective.has("target"));
    }

    @Test
    void fixedMappingsStillExposeDeclaredCapabilityParameters() throws Exception {
        WorkflowService workflows = mock(WorkflowService.class);
        DeviceModelsMapper models = mock(DeviceModelsMapper.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(workflows, mock(DeviceInstancesMapper.class), models,
                mock(TaskStepMapper.class), mock(FlowNodeMapper.class));
        stubHeatCapabilityWorkflow(workflows, models, 3L, 7L);
        ObjectNode capability = (ObjectNode) models.selectById(7L).getCapabilities().get(0);
        capability.putArray("parameterMapping")
                .add(JsonNodeSupport.objectNode().put("commandParamName", "duration").put("isFixedValue", true).put("fixedValue", 1))
                .add(JsonNodeSupport.objectNode().put("commandParamName", "temperature").put("isFixedValue", false).put("capabilityParamName", "target"));

        assertEquals(List.of("duration", "target"), service.requirements(3L).bindings().get(0).capabilityParameters().stream()
                .map(CapabilityParameterRequirement::name).toList());
        ObjectNode resources = resourceMap("3:1", 7L, 55L);
        assertTrue(service.inspectCapabilityParameters(3L, resources).stream()
                .anyMatch(issue -> "TASK_BINDING_PARAM_MISSING".equals(issue.code())));
        ((ObjectNode) resources.path("deviceBindings").path("3:1"))
                .set("capabilityParameters", JsonNodeSupport.objectNode().put("target", 80));
        assertTrue(service.inspectCapabilityParameters(3L, resources).isEmpty());

        FlowNode node = flowNode(10L, 3L, 1L, "DEV_NODE", 7L);
        node.setCapability(JsonNodeSupport.MAPPER.readTree("{\"capabilityName\":\"heat\",\"capabilityParameters\":{\"duration\":30,\"target\":null}}"));
        Task task = new Task();
        task.setResourceMap(resources);
        JsonNode effective = service.resolveCapabilityParameters(task, step(1L, 10L, null), node);
        assertEquals(30, effective.path("duration").asInt());
        assertEquals(80, effective.path("target").asInt());

        capability.putArray("parameterMapping")
                .add(JsonNodeSupport.objectNode().put("commandParamName", "duration").put("isFixedValue", true).put("fixedValue", 1))
                .add(JsonNodeSupport.objectNode().put("commandParamName", "temperature").put("isFixedValue", true).put("fixedValue", 80));
        assertEquals(List.of("duration", "target"), service.requirements(3L).bindings().get(0).capabilityParameters().stream()
                .map(CapabilityParameterRequirement::name).toList());
    }

    @Test
    void resolveCapabilityParametersPrefersModelValuesAndFillsHolesFromSlot() throws Exception {
        WorkflowService workflows = mock(WorkflowService.class);
        DeviceModelsMapper models = mock(DeviceModelsMapper.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(workflows, mock(DeviceInstancesMapper.class), models,
                mock(TaskStepMapper.class), mock(FlowNodeMapper.class));
        stubHeatCapabilityWorkflow(workflows, models, 3L, 7L);
        FlowNode node = flowNode(10L, 3L, 1L, "DEV_NODE", 7L);
        node.setCapability(JsonNodeSupport.MAPPER.readTree("{\"capabilityName\":\"heat\",\"capabilityParameters\":{\"duration\":30,\"target\":null}}"));
        Task task = new Task();
        ObjectNode map = resourceMap("root/heat", 7L, 55L);
        ((ObjectNode) map.path("deviceBindings").path("root/heat"))
                .set("capabilityParameters", JsonNodeSupport.objectNode().put("target", 80).put("duration", 99).put("extra", 1));
        task.setResourceMap(map);

        JsonNode effective = service.resolveCapabilityParameters(task, step(1L, 10L, null), node);

        assertEquals(30, effective.path("duration").asInt());
        assertEquals(80, effective.path("target").asInt());
        assertFalse(effective.has("extra"));
    }

    @Test
    void resolveCapabilityParametersIgnoresSlotKeysWhenContractsAreEmpty() throws Exception {
        WorkflowService workflows = mock(WorkflowService.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(workflows, mock(DeviceInstancesMapper.class), mock(DeviceModelsMapper.class),
                mock(TaskStepMapper.class), mock(FlowNodeMapper.class));
        stubWorkflow(workflows, 3L, 7L);
        FlowNode node = flowNode(10L, 3L, 1L, "DEV_NODE", 7L);
        node.setCapability(JsonNodeSupport.MAPPER.readTree("{\"capabilityName\":\"heat\",\"capabilityParameters\":{\"duration\":30}}"));
        Task task = new Task();
        ObjectNode map = resourceMap("root/heat", 7L, 55L);
        ((ObjectNode) map.path("deviceBindings").path("root/heat"))
                .set("capabilityParameters", JsonNodeSupport.objectNode().put("extra", 1));
        task.setResourceMap(map);

        JsonNode effective = service.resolveCapabilityParameters(task, step(1L, 10L, null), node);

        assertEquals(30, effective.path("duration").asInt());
        assertFalse(effective.has("extra"));
    }

    private ObjectNode resourceMap(String bindingKey, long deviceModelId, long instanceId) {
        ObjectNode result = JsonNodeSupport.objectNode();
        result.put("formatVersion", 1);
        ObjectNode binding = result.putObject("deviceBindings").putObject(bindingKey);
        binding.put("deviceModelId", deviceModelId);
        binding.put("deviceInstanceId", instanceId);
        return result;
    }

    private ObjectNode resourceMapWithBindings(String firstKey, long firstModelId, long firstInstanceId,
                                               String secondKey, long secondModelId, long secondInstanceId) {
        ObjectNode result = resourceMap(firstKey, firstModelId, firstInstanceId);
        ObjectNode binding = result.path("deviceBindings").withObject(secondKey);
        binding.put("deviceModelId", secondModelId);
        binding.put("deviceInstanceId", secondInstanceId);
        return result;
    }
    private void stubWorkflow(WorkflowService workflows, long flowModelId, long deviceModelId) {
        WorkflowDetailResponse detail = new WorkflowDetailResponse();
        detail.setId(flowModelId);
        detail.setInterfaceConnections(JsonNodeSupport.arrayNode());
        ObjectNode node = JsonNodeSupport.objectNode();
        node.put("name", "heat");
        node.put("nodeType", "DEV_NODE");
        node.put("deviceModelId", deviceModelId);
        WorkflowDefinitionCompiler.CompiledWorkflow compiled = new WorkflowDefinitionCompiler.CompiledWorkflow(
                Map.of(1L, node), Map.of(1L, java.util.List.of()), Map.of(1L, java.util.List.of()), Map.of("heat", 1L), 1L, 1L);
        when(workflows.getDefinition(flowModelId)).thenReturn(detail);
        when(workflows.compileDefinition(flowModelId)).thenReturn(compiled);
    }

    private void stubHeatCapabilityWorkflow(WorkflowService workflows, DeviceModelsMapper models, long flowModelId, long deviceModelId) throws Exception {
        stubWorkflow(workflows, flowModelId, deviceModelId);
        ObjectNode node = (ObjectNode) workflows.compileDefinition(flowModelId).nodes().get(1L);
        node.putObject("capability").put("capabilityName", "heat")
                .putObject("capabilityParameters").put("duration", 30).putNull("target");
        DeviceModels model = new DeviceModels();
        model.setCapabilities(JsonNodeSupport.MAPPER.readTree(
                "[{\"capabilityName\":\"heat\",\"displayName\":\"恒温加热\",\"parameters\":["
                        + "{\"name\":\"duration\",\"displayName\":\"时长\",\"dataType\":\"INTEGER\",\"required\":true},"
                        + "{\"name\":\"target\",\"displayName\":\"目标\",\"dataType\":\"DOUBLE\",\"required\":true}]}]")
        );
        when(models.selectById(deviceModelId)).thenReturn(model);
    }

    private void stubRepeatedSubFlow(WorkflowService workflows) {
        ObjectNode first = JsonNodeSupport.objectNode();
        first.put("name", "openLidFirst");
        first.put("nodeType", "SUBFLOW_NODE");
        first.put("subFlowModelId", 20L);
        ObjectNode second = first.deepCopy();
        second.put("name", "openLidSecond");
        WorkflowDefinitionCompiler.CompiledWorkflow root = new WorkflowDefinitionCompiler.CompiledWorkflow(
                Map.of(1L, first, 2L, second), Map.of(), Map.of(),
                Map.of("openLidFirst", 1L, "openLidSecond", 2L), 1L, 2L);

        ObjectNode arm = JsonNodeSupport.objectNode();
        arm.put("name", "armUp");
        arm.put("nodeType", "DEV_NODE");
        arm.put("deviceModelId", 7L);
        arm.putObject("capability").put("capabilityName", "MOVE_UP");
        WorkflowDefinitionCompiler.CompiledWorkflow child = new WorkflowDefinitionCompiler.CompiledWorkflow(
                Map.of(1L, arm), Map.of(), Map.of(), Map.of("armUp", 1L), 1L, 1L);

        WorkflowDetailResponse rootDetail = new WorkflowDetailResponse();
        rootDetail.setId(10L);
        rootDetail.setName("rootFlow");
        WorkflowDetailResponse childDetail = new WorkflowDetailResponse();
        childDetail.setId(20L);
        childDetail.setName("openLid");
        when(workflows.getDefinition(10L)).thenReturn(rootDetail);
        when(workflows.getDefinition(20L)).thenReturn(childDetail);
        when(workflows.compileDefinition(10L)).thenReturn(root);
        when(workflows.compileDefinition(20L)).thenReturn(child);
    }

    private void stubRequirementsWithRepeatedSubFlow(WorkflowService workflows) {
        ObjectNode first = JsonNodeSupport.objectNode();
        first.put("name", "加热A");
        first.put("nodeType", "SUBFLOW_NODE");
        first.put("subFlowModelId", 2L);
        ObjectNode second = first.deepCopy();
        second.put("name", "加热B");
        WorkflowDefinitionCompiler.CompiledWorkflow root = new WorkflowDefinitionCompiler.CompiledWorkflow(
                Map.of(12L, first, 18L, second), Map.of(), Map.of(),
                Map.of("加热A", 12L, "加热B", 18L), 12L, 18L);

        ObjectNode temperature = JsonNodeSupport.objectNode();
        temperature.put("name", "温控");
        temperature.put("nodeType", "DEV_NODE");
        temperature.put("deviceModelId", 7L);
        temperature.putObject("capability").put("capabilityName", "TEMPERATURE_CONTROL");
        WorkflowDefinitionCompiler.CompiledWorkflow child = new WorkflowDefinitionCompiler.CompiledWorkflow(
                Map.of(31L, temperature), Map.of(), Map.of(), Map.of("温控", 31L), 31L, 31L);

        WorkflowDetailResponse rootDetail = new WorkflowDetailResponse();
        rootDetail.setId(1L);
        rootDetail.setName("主流程");
        rootDetail.setVersion(3);
        WorkflowDetailResponse childDetail = new WorkflowDetailResponse();
        childDetail.setId(2L);
        childDetail.setName("加热子流程");
        childDetail.setVersion(4);
        when(workflows.getDefinition(1L)).thenReturn(rootDetail);
        when(workflows.getDefinition(2L)).thenReturn(childDetail);
        when(workflows.compileDefinition(1L)).thenReturn(root);
        when(workflows.compileDefinition(2L)).thenReturn(child);
    }
    @Test
    void fixedDeviceInstanceInWorkflowIsAutoLockedAndRejectsTampering() {
        WorkflowService workflows = mock(WorkflowService.class);
        DeviceInstancesMapper instances = mock(DeviceInstancesMapper.class);
        DeviceModelsMapper models = mock(DeviceModelsMapper.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(
                workflows, instances, models, mock(TaskStepMapper.class), mock(FlowNodeMapper.class));

        WorkflowDetailResponse detail = new WorkflowDetailResponse();
        detail.setId(5L);
        detail.setName("固定设备流程");
        detail.setVersion(1);
        com.fasterxml.jackson.databind.node.ArrayNode connections = JsonNodeSupport.arrayNode();
        ObjectNode out = JsonNodeSupport.objectNode();
        out.put("connectionType", "NODE_TO_DEVICE");
        out.putObject("source").put("nodeName", "heat").put("interfaceName", "Interface_state_out");
        out.putObject("target").put("deviceModelId", 7L).put("interfaceName", "Interface_workflow_in");
        ObjectNode in = JsonNodeSupport.objectNode();
        in.put("connectionType", "DEVICE_TO_NODE");
        in.putObject("source").put("deviceModelId", 7L).put("interfaceName", "Interface_state_out");
        in.putObject("target").put("nodeName", "heat").put("interfaceName", "Interface_state_in");
        connections.add(out).add(in);
        detail.setInterfaceConnections(connections);
        ObjectNode heat = JsonNodeSupport.objectNode();
        heat.put("name", "heat");
        heat.put("nodeType", "DEV_NODE");
        heat.put("deviceModelId", 7L);
        heat.put("deviceInstanceId", 55L);
        heat.putObject("capability").put("capabilityName", "HEAT");
        when(workflows.getDefinition(5L)).thenReturn(detail);
        when(workflows.compileDefinition(5L)).thenReturn(new WorkflowDefinitionCompiler.CompiledWorkflow(
                Map.of(1L, heat), Map.of(), Map.of(), Map.of("heat", 1L), 1L, 1L));
        when(instances.selectById(55L)).thenReturn(instance(55L, 7L, "IN_USE"));
        when(instances.selectById(56L)).thenReturn(instance(56L, 7L, "IN_USE"));
        DeviceModels model = new DeviceModels();
        model.setId(7L);
        model.setCapabilities(JsonNodeSupport.arrayNode().add(JsonNodeSupport.objectNode().put("capabilityName", "HEAT")));
        model.setStateMachineInterfaces(JsonNodeSupport.arrayNode()
                .add(JsonNodeSupport.objectNode().put("name", "Interface_workflow_in").put("direction", "IN").put("interfaceType", "WORKFLOW"))
                .add(JsonNodeSupport.objectNode().put("name", "Interface_state_out").put("direction", "OUT").put("interfaceType", "WORKFLOW")));
        when(models.selectById(7L)).thenReturn(model);

        List<DeviceBindingRequirement> reqs = service.requirements(5L).bindings();
        assertEquals(1, reqs.size());
        assertEquals(55L, reqs.get(0).fixedDeviceInstanceId());

        // Client omits binding -> backend auto-locks fixed instance 55
        WorkflowTaskResourceService.PreparedTaskResources prepared = service.prepare(5L, List.of());
        assertTrue(prepared.issues().isEmpty(), () -> "unexpected issues: " + prepared.issues());
        assertEquals(55L, prepared.resourceMap().path("deviceBindings").path("5:1").path("deviceInstanceId").asLong());

        // Client tampers with another instance 56 -> rejected with TASK_BINDING_FIXED_CONFLICT
        TaskDeviceBindingRequest tampered = new TaskDeviceBindingRequest("5:1", 56L);
        WorkflowTaskResourceService.PreparedTaskResources rejected = service.prepare(5L, List.of(tampered));
        assertTrue(rejected.issues().stream().anyMatch(issue -> "TASK_BINDING_FIXED_CONFLICT".equals(issue.code())));
    }

    @Test
    void dynamicSubflowSlotRequirementsAndPrepareValidateClassAndResolveAtRuntime() {
        WorkflowService workflows = mock(WorkflowService.class);
        DeviceInstancesMapper instances = mock(DeviceInstancesMapper.class);
        DeviceModelsMapper models = mock(DeviceModelsMapper.class);
        TaskStepMapper steps = mock(TaskStepMapper.class);
        FlowNodeMapper flowNodes = mock(FlowNodeMapper.class);
        WorkflowTaskResourceService service = new WorkflowTaskResourceService(workflows, instances, models, steps, flowNodes);

        WorkflowDetailResponse root = new WorkflowDetailResponse();
        root.setId(1L);
        root.setName("主流程");
        root.setStatus("ACTIVE");
        ObjectNode subSlot = JsonNodeSupport.objectNode();
        subSlot.put("name", "拿取石英管槽位");
        subSlot.put("nodeType", "SUBFLOW_NODE");
        subSlot.putNull("subFlowModelId");
        subSlot.put("subFlowModelClass", "拿取石英管");

        WorkflowDetailResponse childOk = new WorkflowDetailResponse();
        childOk.setId(20L);
        childOk.setName("拿取(1,2)石英管");
        childOk.setStatus("ACTIVE");
        childOk.setFlowModelClass("拿取石英管");
        ObjectNode toDev = JsonNodeSupport.objectNode().put("connectionType", "NODE_TO_DEVICE");
        toDev.set("source", JsonNodeSupport.objectNode().put("nodeName", "机械臂抓取").put("interfaceName", "out"));
        toDev.set("target", JsonNodeSupport.objectNode().put("deviceModelId", 7L).put("interfaceName", "Interface_workflow_in"));
        ObjectNode fromDev = JsonNodeSupport.objectNode().put("connectionType", "DEVICE_TO_NODE");
        fromDev.set("source", JsonNodeSupport.objectNode().put("deviceModelId", 7L).put("interfaceName", "Interface_state_out"));
        fromDev.set("target", JsonNodeSupport.objectNode().put("nodeName", "机械臂抓取").put("interfaceName", "in"));
        childOk.setInterfaceConnections(JsonNodeSupport.arrayNode().add(toDev).add(fromDev));
        ObjectNode armNode = JsonNodeSupport.objectNode();
        armNode.put("name", "机械臂抓取");
        armNode.put("nodeType", "DEV_NODE");
        armNode.put("deviceModelId", 7L);
        armNode.set("capability", JsonNodeSupport.objectNode().put("capabilityName", "GRAB"));

        WorkflowDetailResponse childWrongClass = new WorkflowDetailResponse();
        childWrongClass.setId(21L);
        childWrongClass.setName("放回(1,2)石英管");
        childWrongClass.setStatus("ACTIVE");
        childWrongClass.setFlowModelClass("放回石英管");

        when(workflows.getDefinition(1L)).thenReturn(root);
        when(workflows.getDefinition(20L)).thenReturn(childOk);
        when(workflows.getDefinition(21L)).thenReturn(childWrongClass);
        when(workflows.compileDefinition(1L)).thenReturn(new WorkflowDefinitionCompiler.CompiledWorkflow(
                Map.of(2L, subSlot), Map.of(), Map.of(), Map.of("拿取石英管槽位", 2L), 2L, 2L));
        when(workflows.compileDefinition(20L)).thenReturn(new WorkflowDefinitionCompiler.CompiledWorkflow(
                Map.of(5L, armNode), Map.of(), Map.of(), Map.of("机械臂抓取", 5L), 5L, 5L));
        when(workflows.compileDefinition(21L)).thenReturn(new WorkflowDefinitionCompiler.CompiledWorkflow(
                Map.of(), Map.of(), Map.of(), Map.of(), 0L, 0L));

        when(instances.selectById(55L)).thenReturn(instance(55L, 7L, "IN_USE"));
        DeviceModels model = new DeviceModels();
        model.setId(7L);
        model.setCapabilities(JsonNodeSupport.arrayNode().add(JsonNodeSupport.objectNode().put("capabilityName", "GRAB")));
        model.setStateMachineInterfaces(JsonNodeSupport.arrayNode()
                .add(JsonNodeSupport.objectNode().put("name", "Interface_workflow_in").put("direction", "IN").put("interfaceType", "WORKFLOW"))
                .add(JsonNodeSupport.objectNode().put("name", "Interface_state_out").put("direction", "OUT").put("interfaceType", "WORKFLOW")));
        when(models.selectById(7L)).thenReturn(model);

        // 1. Unbound dynamic subflow reports subflowBinding requirement and no nested device bindings yet
        var unboundReq = service.requirements(1L, Map.of());
        assertEquals(1, unboundReq.subflowBindings().size());
        assertEquals("1:2", unboundReq.subflowBindings().get(0).slotId());
        assertEquals("拿取石英管", unboundReq.subflowBindings().get(0).subFlowModelClass());
        assertTrue(unboundReq.bindings().isEmpty());

        // 2. Bound dynamic subflow expands nested DEV_NODE requirement
        var boundReq = service.requirements(1L, Map.of("1:2", 20L));
        assertEquals(1, boundReq.bindings().size());
        assertEquals("1:2/20:5", boundReq.bindings().get(0).slotId());

        // 3. Prepare rejects missing subflow
        var missing = service.prepare(1L, List.of(), TaskExecutionKind.PRODUCTION, Map.of());
        assertTrue(missing.issues().stream().anyMatch(i -> "TASK_SUBFLOW_MISSING".equals(i.code())));

        // 4. Prepare rejects wrong-class subflow
        var wrongClass = service.prepare(1L, List.of(), TaskExecutionKind.PRODUCTION, Map.of("1:2", 21L));
        assertTrue(wrongClass.issues().stream().anyMatch(i -> "TASK_SUBFLOW_CLASS_MISMATCH".equals(i.code())));

        // 5. Prepare succeeds with valid class subflow + nested device binding, and runtime resolves subFlowModelId
        var prepared = service.prepare(1L, List.of(new TaskDeviceBindingRequest("1:2/20:5", 55L)), TaskExecutionKind.PRODUCTION, Map.of("1:2", 20L));
        assertTrue(prepared.issues().isEmpty(), () -> "unexpected issues: " + prepared.issues());
        assertEquals(20L, prepared.resourceMap().path("subflowBindings").path("1:2").asLong());

        Task task = new Task();
        task.setId(99L);
        task.setFlowModelId(1L);
        task.setResourceMap(prepared.resourceMap());
        FlowNode subFlowNode = flowNode(100L, 1L, 2L, "SUBFLOW_NODE", null);
        TaskStep subStep = step(200L, 100L, null);
        assertEquals(20L, service.resolveSubFlowModelId(task, subStep, subFlowNode));
    }

    @Test
    void workflowModelClassDescriptionRoundTripPreservesPlainDescription() {
        String encoded = WorkflowModelDocuments.encodeStoredDescription("拿取石英管", "从料架抓取石英管");
        assertEquals("拿取石英管", WorkflowModelDocuments.decodeFlowModelClass(encoded));
        assertEquals("从料架抓取石英管", WorkflowModelDocuments.decodePlainDescription(encoded));

        String withoutClass = WorkflowModelDocuments.encodeStoredDescription("  ", "普通描述");
        assertEquals("普通描述", withoutClass);
        assertEquals(null, WorkflowModelDocuments.decodeFlowModelClass(withoutClass));
        assertEquals("普通描述", WorkflowModelDocuments.decodePlainDescription(withoutClass));
    }

    private FlowNode flowNode(long id, long flowModelId, long nodeIdRef, String nodeType, Long deviceModelId) {
        FlowNode result = new FlowNode();
        result.setId(id);
        result.setFlowModelId(flowModelId);
        result.setNodeIdRef(nodeIdRef);
        result.setNodeType(nodeType);
        result.setDeviceModelId(deviceModelId);
        return result;
    }

    private TaskStep step(long id, long flowNodeId, Long parentStepId) {
        TaskStep result = new TaskStep();
        result.setId(id);
        result.setFlowNodeId(flowNodeId);
        result.setParentStepId(parentStepId);
        return result;
    }

    private DeviceInstances instance(long id, long modelId, String lifecycle) {
        DeviceInstances result = new DeviceInstances();
        result.setId(id);
        result.setDeviceModelId(modelId);
        result.setLifecycleStatus(lifecycle);
        return result;
    }
}
