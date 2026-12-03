<template>
  <section class="resource-binding-panel">
    <el-alert v-if="view.errors.length" type="error" :closable="false" title="流程图与设备绑定要求不一致">
      <template #default><div v-for="error in view.errors" :key="error">{{ error }}</div></template>
    </el-alert>

    <div class="binding-workspace">
      <section class="graph-panel">
        <div class="canvas-toolbar">
          <nav class="flow-breadcrumb" aria-label="流程路径">
            <button
              v-for="(group, index) in groupTrail"
              :key="group.groupKey"
              type="button"
              :class="{ current: index === groupTrail.length - 1 }"
              @click="openGroup(group.groupKey)"
            >{{ group.flowName }}</button>
          </nav>

          <div class="binding-progress">
            <span class="progress-summary">
              <b>已绑定 {{ boundCount }}/{{ requirements.length }}</b>
              <template v-if="unboundSubflowCount"> · 待选子流程 {{ unboundSubflowCount }}</template>
              <template v-if="unboundCount"> · 待绑定 {{ unboundCount }}</template>
              <template v-if="missingParamEntries.length"> · 待填参 {{ missingParamEntries.length }}</template>
            </span>
            <div v-if="unboundSubflowCount || unboundCount || missingParamEntries.length" class="progress-actions">
              <button v-if="unboundSubflowCount" class="toolbar-action-btn" type="button" @click="locateNextUnboundSubflow">定位待选子流程</button>
              <button v-if="unboundCount" class="toolbar-action-btn" type="button" @click="locateNextUnbound">定位待绑定</button>
              <button v-if="missingParamEntries.length" class="toolbar-action-btn" type="button" @click="locateNextMissingParam">定位待填参</button>
            </div>
          </div>
        </div>

        <div v-if="canvasReady" class="graph-stage">
          <WorkflowStageGraph
            :key="currentGroup?.groupKey || 'empty'"
            :nodes="currentGroup?.nodes || []"
            :models="models"
            :interface-connections="currentGroup?.interfaceConnections || []"
            :port-connections="currentGroup?.portConnections || []"
            :selected-node-name="selectedNodeName"
            :min-zoom="0.45"
            :max-zoom="1.35"
            :overlay-for="bindingOverlay"
            :capabilities-for="capabilitiesFor"
            :issues-for="issuesFor"
            :legend-items="legendItems"
            @node-click="handleNodeClick"
          />
        </div>
        <div v-else class="graph-empty">正在加载流程图</div>
      </section>
    </div>

    <el-drawer
      v-model="nodeDrawerVisible"
      size="420px"
      append-to-body
      class="node-binding-drawer"
      :with-header="true"
      @closed="handleDrawerClosed"
    >
      <template #header>
        <div v-if="selectedSubflowRequirement" class="drawer-node-head">
          <div class="drawer-node-title">
            <strong>{{ selectedSubflowRequirement.nodeName }}</strong>
            <span>{{ selectedSubflowRequirement.occurrencePath }}</span>
          </div>
          <el-tag :type="selectedSubflowId ? 'success' : 'warning'" size="small" effect="plain">
            {{ selectedSubflowId ? '已选子流程' : '待选子流程' }}
          </el-tag>
        </div>
        <div v-else-if="selectedRequirement" class="drawer-node-head">
          <div class="drawer-node-title">
            <strong>{{ selectedRequirement.nodeName }}</strong>
            <span>{{ selectedRequirement.occurrencePath }}</span>
          </div>
          <el-tag :type="selectedInstanceId ? 'success' : 'warning'" size="small" effect="plain">
            {{ selectedInstanceId ? (isSelectedFixedBinding ? '流程已写死' : '已绑定') : '待绑定' }}
          </el-tag>
        </div>
        <span v-else class="drawer-fallback-title">节点配置</span>
      </template>

      <div v-if="selectedSubflowRequirement" class="node-drawer-body">
        <section class="drawer-section">
          <dl class="binding-details">
            <div><dt>流程类别</dt><dd>{{ selectedSubflowRequirement.subFlowModelClass || '全部启用流程' }}</dd></div>
          </dl>

          <div class="instance-field">
            <div class="instance-field-head">
              <label>选择子流程</label>
            </div>
            <el-select
              :model-value="selectedSubflowId"
              filterable
              clearable
              placeholder="从该类别下选择已启用的子流程"
              @change="setSubflowBinding"
            >
              <el-option
                v-for="wf in subflowCandidates"
                :key="wf.id"
                :label="workflowOptionLabel(wf)"
                :value="Number(wf.id)"
              />
            </el-select>
            <small v-if="!subflowCandidates.length" class="field-warning">
              当前类别下没有已启用的子流程，请先在流程设计器中设置流程类别并发布启用
            </small>
            <p v-if="selectedSubflowId && selectedSubflowNode?.childGroupKey" class="sync-hint">
              已展开该子流程内部节点。
              <button class="btn-link" type="button" @click="enterChildFlow(selectedSubflowNode)">进入子流程查看/绑定设备</button>
            </p>
          </div>
        </section>
      </div>

      <div v-else-if="selectedRequirement" class="node-drawer-body">
        <section class="drawer-section">
          <dl class="binding-details">
            <div><dt>设备模型</dt><dd>{{ modelName(selectedRequirement.deviceModelId) }}</dd></div>
          </dl>

          <div class="instance-field">
            <div class="instance-field-head">
              <label>绑定设备实例</label>
              <span v-if="isSelectedFixedBinding" class="fixed-binding-badge">流程已写死，不可更改</span>
            </div>
            <el-select
              :model-value="selectedInstanceId"
              filterable
              :clearable="!isSelectedFixedBinding"
              :disabled="isSelectedFixedBinding"
              placeholder="选择兼容的设备实例"
              @change="setBinding"
            >
              <el-option
                v-for="instance in selectedInstances"
                :key="instance.id"
                :label="instanceName(instance)"
                :value="Number(instance.id)"
              >
                <span>{{ instanceName(instance) }}</span>
                <small class="instance-status">{{ instanceStatusLabel(instance) }}</small>
              </el-option>
            </el-select>
            <small v-if="!selectedInstances.length && !isSelectedFixedBinding" class="field-warning">没有兼容且可用的设备实例</small>
            <p v-if="selectedInstanceId && sameModelUnboundCount" class="sync-hint">
              还有 {{ sameModelUnboundCount }} 个同设备模型节点未绑定实例。
              <button class="btn-link" type="button" @click="applyToSameModel">同步到其余节点</button>
            </p>
          </div>
        </section>

        <section class="drawer-section">
          <dl class="binding-details">
            <div><dt>设备能力</dt><dd>{{ capabilityLabel(selectedRequirement) }}</dd></div>
          </dl>

          <div v-if="selectedParameters.length" class="parameter-field">
            <label>能力参数</label>

            <div v-if="parameterGroups.required.length" class="parameter-section">
              <div v-for="parameter in parameterGroups.required" :key="parameter.name" class="parameter-row">
                <div class="parameter-label">
                  <strong>{{ parameter.displayName || parameter.name }}</strong>
                  <span :class="isParameterFilled(parameter) ? 'param-tag filled' : 'param-tag required'">
                    {{ isParameterFilled(parameter) ? '已填写' : '必填' }}
                  </span>
                </div>
                <WorkflowTypedValueInput
                  :model-value="parameterDisplayValue(parameter)"
                  :disabled="false"
                  :nullable="true"
                  :data-type="parameter.dataType || 'STRING'"
                  :options="parameter.allowedValues || parameter.enumValues || parameter.options || []"
                  @update:model-value="setParameter(parameter.name, $event)"
                />
              </div>
            </div>

            <div v-if="parameterGroups.optional.length" class="collapsible-group">
              <button
                type="button"
                class="group-toggle"
                :aria-expanded="optionalExpanded"
                @click="optionalExpanded = !optionalExpanded"
              >
                <span class="group-title">
                  <span class="group-caret">{{ optionalExpanded ? '▾' : '▸' }}</span>
                  可选参数
                </span>
                <span class="group-meta">
                  {{ optionalFilledCount ? `已填 ${optionalFilledCount}/${parameterGroups.optional.length}` : `${parameterGroups.optional.length} 项 · 可不填` }}
                </span>
              </button>
              <div v-if="optionalExpanded" class="group-body">
                <div v-for="parameter in parameterGroups.optional" :key="parameter.name" class="parameter-row">
                  <div class="parameter-label">
                    <strong>{{ parameter.displayName || parameter.name }}</strong>
                    <span>可以不填</span>
                  </div>
                  <WorkflowTypedValueInput
                    :model-value="parameterDisplayValue(parameter)"
                    :disabled="false"
                    :nullable="true"
                    :data-type="parameter.dataType || 'STRING'"
                    :options="parameter.allowedValues || parameter.enumValues || parameter.options || []"
                    @update:model-value="setParameter(parameter.name, $event)"
                  />
                </div>
              </div>
            </div>

            <div v-if="parameterGroups.fixed.length" class="parameter-section">
              <div v-for="parameter in parameterGroups.fixed" :key="parameter.name" class="parameter-row">
                <div class="parameter-label">
                  <strong>{{ parameter.displayName || parameter.name }}</strong>
                  <span class="param-tag fixed">流程已写死</span>
                </div>
                <WorkflowTypedValueInput
                  :model-value="parameterDisplayValue(parameter)"
                  :disabled="true"
                  :nullable="true"
                  :data-type="parameter.dataType || 'STRING'"
                  :options="parameter.allowedValues || parameter.enumValues || parameter.options || []"
                />
              </div>
            </div>
          </div>
          <div v-else class="no-param-hint">该能力无需额外填写参数</div>
        </section>
      </div>

      <template #footer>
        <div class="node-drawer-footer">
          <div class="footer-left-actions">
            <button v-if="unboundSubflowCount" class="drawer-btn" type="button" @click="locateNextUnboundSubflow">下一个待选子流程</button>
            <button v-else-if="unboundCount" class="drawer-btn" type="button" @click="locateNextUnbound">下一个待绑定</button>
            <button v-else-if="missingParamEntries.length" class="drawer-btn" type="button" @click="locateNextMissingParam">下一个待填参</button>
          </div>
          <button class="drawer-btn primary" type="button" @click="nodeDrawerVisible = false">完成</button>
        </div>
      </template>
    </el-drawer>
  </section>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { buildBindingWorkflowView, compatibleInstances, effectiveDeviceInstanceId, groupBindingParameters, isFixedDeviceBinding, isParameterHole, missingParameterRequirements, presentCapabilityDisplayName } from '../../../../utils/taskResourceBindings.js'
import { capabilityInputParameters } from '../../../../utils/deviceCapabilityParameters.js'
import WorkflowStageGraph from '../../components/WorkflowStageGraph.vue'
import WorkflowTypedValueInput from '../../WorkflowDesigner/components/inspector/WorkflowTypedValueInput.vue'

type Item = Record<string, any>
const props = withDefaults(defineProps<{
  requirements?: Item[]
  subflowRequirements?: Item[]
  groups?: Item[]
  errors?: string[]
  modelValue: Record<string, number | null>
  subflowBindings?: Record<string, number | null>
  parameterBindings?: Record<string, Record<string, unknown>>
  instances?: Item[]
  models?: Item[]
  workflows?: Item[]
  canvasReady?: boolean
}>(), { requirements: () => [], subflowRequirements: () => [], groups: () => [], errors: () => [], subflowBindings: () => ({}), parameterBindings: () => ({}), instances: () => [], models: () => [], workflows: () => [], canvasReady: true })

const emit = defineEmits<{
  'update:modelValue': [value: Record<string, number | null>]
  'update:subflowBindings': [value: Record<string, number | null>]
  'update:parameterBindings': [value: Record<string, Record<string, unknown>>]
}>()
const activeGroupKey = ref('root')
const selectedSlotId = ref('')
const selectedSubflowSlotId = ref('')
const nodeDrawerVisible = ref(false)
const optionalExpanded = ref(false)
const fixedExpanded = ref(false)
const view = computed(() => buildBindingWorkflowView({ groups: props.groups, errors: props.errors }, props.requirements))
const groupsByKey = computed(() => new Map(view.value.groups.map(group => [group.groupKey, group])))
const currentGroup = computed(() => groupsByKey.value.get(activeGroupKey.value) || view.value.groups[0] || null)
const selectedRequirement = computed(() => props.requirements.find(requirement => String(requirement.slotId) === selectedSlotId.value) || null)
const selectedSubflowRequirement = computed(() => props.subflowRequirements.find(requirement => String(requirement.slotId) === selectedSubflowSlotId.value) || null)
const selectedSubflowId = computed(() => {
  if (!selectedSubflowRequirement.value) return null
  const raw = props.subflowBindings?.[selectedSubflowRequirement.value.slotId]
  return raw != null && raw !== '' && Number(raw) > 0 ? Number(raw) : null
})
const selectedSubflowNode = computed(() => {
  if (!selectedSubflowSlotId.value) return null
  return (currentGroup.value?.nodes || []).find((item: Item) => item.subflowSlotId != null && String(item.subflowSlotId) === selectedSubflowSlotId.value) || null
})
const subflowCandidates = computed(() => {
  if (!selectedSubflowRequirement.value) return []
  const requiredClass = String(selectedSubflowRequirement.value.subFlowModelClass || '').trim()
  return (props.workflows || []).filter((wf: Item) => {
    const status = String(wf.status || '').toUpperCase()
    if (status && status !== 'ACTIVE') return false
    if (!requiredClass) return true
    return String(wf.flowModelClass || '').trim() === requiredClass
  })
})
const unboundSubflowCount = computed(() => (props.subflowRequirements || []).filter(req => {
  const chosen = props.subflowBindings?.[req.slotId]
  return chosen == null || chosen === '' || Number(chosen) <= 0
}).length)
const selectedNodeName = computed(() => {
  if (selectedSubflowSlotId.value) {
    return selectedSubflowNode.value?.name || null
  }
  const node = (currentGroup.value?.nodes || []).find((item: Item) => item.slotId != null && String(item.slotId) === selectedSlotId.value)
  return node?.name || null
})
const selectedParameters = computed(() => {
  const requirement = selectedRequirement.value
  const parameters = requirement?.capabilityParameters || []
  if (!requirement) return []
  const model = props.models.find(item => Number(item.id ?? item.modelId) === Number(requirement.deviceModelId))
  const capability = (model?.capabilities || []).find((item: Item) => item.capabilityName === requirement.capabilityName)
  if (!capability) return parameters
  const visible = new Set(capabilityInputParameters(capability).map((item: Item) => item.name))
  return parameters.filter((parameter: Item) => visible.has(parameter.name))
})
const parameterGroups = computed(() => groupBindingParameters(selectedParameters.value))
const optionalFilledCount = computed(() => parameterGroups.value.optional.filter(parameter => isParameterFilled(parameter)).length)
const isSelectedFixedBinding = computed(() => isFixedDeviceBinding(selectedRequirement.value))
const selectedInstanceId = computed(() => selectedRequirement.value ? effectiveDeviceInstanceId(selectedRequirement.value, props.modelValue) : null)
const requirementsBySlot = computed(() => new Map(props.requirements.map(item => [String(item.slotId), item])))
const boundCount = computed(() => props.requirements.filter(requirement => effectiveDeviceInstanceId(requirement, props.modelValue) != null).length)
const unboundCount = computed(() => props.requirements.length - boundCount.value)
const missingParamEntries = computed(() => missingParameterRequirements(props.requirements, props.parameterBindings))
const missingParamsBySlot = computed(() => new Map(missingParamEntries.value.map(entry => [String(entry.requirement.slotId), entry.missingParameters])))
const selectedInstances = computed(() => {
  if (!selectedRequirement.value) return []
  const list = compatibleInstances(selectedRequirement.value, props.instances, props.models)
  const fixedId = isSelectedFixedBinding.value ? Number(selectedRequirement.value.fixedDeviceInstanceId) : null
  if (fixedId && !list.some((item: Item) => Number(item.id) === fixedId)) {
    const fixed = props.instances.find((item: Item) => Number(item.id) === fixedId)
    if (fixed) return [fixed, ...list]
  }
  return list
})
const sameModelUnboundCount = computed(() => selectedRequirement.value == null ? 0 : props.requirements.filter(requirement =>
  Number(requirement.deviceModelId) === Number(selectedRequirement.value.deviceModelId)
  && !isFixedDeviceBinding(requirement)
  && effectiveDeviceInstanceId(requirement, props.modelValue) == null
).length)
const legendItems = [
  { label: '执行流', className: 'workflow' },
  { label: '数据流', className: 'data' },
  { label: '设备节点可绑定', className: 'device' },
  { label: '点击进入子流程', className: 'subflow' },
]
const groupTrail = computed(() => {
  const trail: Item[] = []
  let group = currentGroup.value
  while (group) {
    trail.unshift(group)
    group = group.parentGroupKey ? groupsByKey.value.get(group.parentGroupKey) : null
  }
  return trail
})

watch(() => props.groups, groups => {
  if (!groups.some(group => group.groupKey === activeGroupKey.value)) activeGroupKey.value = groups[0]?.groupKey || 'root'
  if (selectedSlotId.value && !props.requirements.some(requirement => String(requirement.slotId) === selectedSlotId.value)) {
    selectedSlotId.value = ''
    if (!selectedSubflowSlotId.value) nodeDrawerVisible.value = false
  }
  if (selectedSubflowSlotId.value && !props.subflowRequirements.some(requirement => String(requirement.slotId) === selectedSubflowSlotId.value)) {
    selectedSubflowSlotId.value = ''
    if (!selectedSlotId.value) nodeDrawerVisible.value = false
  }
}, { immediate: true, deep: true })

watch(selectedSlotId, () => {
  optionalExpanded.value = false
  fixedExpanded.value = false
})

function bindingOverlay(node: Item) {
  if (node.nodeType === 'SUBFLOW_NODE' && node.isDynamicSubflow) {
    const chosenId = node.subflowSlotId == null ? null : props.subflowBindings?.[node.subflowSlotId]
    const bound = chosenId != null && chosenId !== '' && Number(chosenId) > 0
    return {
      mode: 'binding',
      showBinding: true,
      bound,
      boundLabel: bound ? workflowLabelById(chosenId) : '',
      unboundLabel: '待选子流程',
    }
  }
  if (node.nodeType !== 'DEV_NODE') return { mode: 'binding' }
  const requirement = node.slotId == null ? null : requirementsBySlot.value.get(String(node.slotId))
  const instanceId = requirement
    ? effectiveDeviceInstanceId(requirement, props.modelValue)
    : (node.slotId == null ? null : props.modelValue[node.slotId])
  return {
    mode: 'binding',
    bound: node.slotId != null && Boolean(instanceId),
    boundLabel: instanceId == null ? '' : instanceNameById(instanceId),
  }
}

function capabilitiesFor(node: Item) {
  if (node?.nodeType !== 'DEV_NODE') return []
  return props.models.find(model => Number(model.id ?? model.modelId) === Number(node.deviceModelId))?.capabilities || []
}

function issuesFor(node: Item) {
  const issues: Item[] = []
  if (node.bindingInvalid) issues.push({ message: '流程图与设备绑定要求不一致' })
  if (node.nodeType === 'DEV_NODE' && node.slotId != null) {
    const missing = missingParamsBySlot.value.get(String(node.slotId))
    if (missing?.length) {
      issues.push({ message: `缺少必填能力参数：${missing.map((p: Item) => p.displayName || p.name).join('、')}` })
    }
  }
  return issues
}

function handleNodeClick(node: Item) {
  if (node.nodeType === 'DEV_NODE' && node.slotId && !node.bindingInvalid) {
    selectedSubflowSlotId.value = ''
    selectedSlotId.value = String(node.slotId)
    nodeDrawerVisible.value = true
    return
  }
  if (node.nodeType === 'SUBFLOW_NODE') {
    if (node.isDynamicSubflow && node.subflowSlotId) {
      selectedSlotId.value = ''
      selectedSubflowSlotId.value = String(node.subflowSlotId)
      nodeDrawerVisible.value = true
      return
    }
    enterChildFlow(node)
  }
}

function handleDrawerClosed() {
  selectedSlotId.value = ''
  selectedSubflowSlotId.value = ''
}

function enterChildFlow(node: Item) {
  if (!node?.childGroupKey || !groupsByKey.value.has(node.childGroupKey)) return
  activeGroupKey.value = node.childGroupKey
  selectedSlotId.value = ''
  selectedSubflowSlotId.value = ''
  nodeDrawerVisible.value = false
}

function openGroup(groupKey: string) {
  if (!groupsByKey.value.has(groupKey)) return
  activeGroupKey.value = groupKey
  selectedSlotId.value = ''
  selectedSubflowSlotId.value = ''
  nodeDrawerVisible.value = false
}

function locateSlot(slotId: string | number | null | undefined) {
  if (slotId == null || slotId === '') return false
  const targetId = String(slotId)
  const subflowGroup = view.value.groups.find(item => item.nodes.some((node: Item) => node.subflowSlotId != null && String(node.subflowSlotId) === targetId))
  if (subflowGroup || props.subflowRequirements.some(req => String(req.slotId) === targetId)) {
    if (subflowGroup) activeGroupKey.value = subflowGroup.groupKey
    selectedSlotId.value = ''
    selectedSubflowSlotId.value = targetId
    nodeDrawerVisible.value = true
    return true
  }
  const group = view.value.groups.find(item => item.nodes.some((node: Item) => String(node.slotId) === targetId))
  if (group) activeGroupKey.value = group.groupKey
  selectedSubflowSlotId.value = ''
  selectedSlotId.value = targetId
  nodeDrawerVisible.value = true
  return true
}

function locateNextUnboundSubflow() {
  const candidates = (props.subflowRequirements || []).filter(req => {
    const chosen = props.subflowBindings?.[req.slotId]
    return chosen == null || chosen === '' || Number(chosen) <= 0
  })
  if (!candidates.length) return
  const currentIndex = candidates.findIndex(item => String(item.slotId) === selectedSubflowSlotId.value)
  const next = candidates[(currentIndex + 1) % candidates.length]
  locateSlot(next.slotId)
}

function locateNextUnbound() {
  const candidates = props.requirements.filter(item => effectiveDeviceInstanceId(item, props.modelValue) == null)
  if (!candidates.length) return
  const currentIndex = candidates.findIndex(item => String(item.slotId) === selectedSlotId.value)
  const next = candidates[(currentIndex + 1) % candidates.length]
  locateSlot(next.slotId)
}

function locateNextMissingParam() {
  const candidates = missingParamEntries.value.map(entry => entry.requirement)
  if (!candidates.length) return
  const currentIndex = candidates.findIndex(item => String(item.slotId) === selectedSlotId.value)
  const next = candidates[(currentIndex + 1) % candidates.length]
  locateSlot(next.slotId)
}

defineExpose({
  locateSlot,
  locateNextUnbound,
  locateNextUnboundSubflow,
  locateNextMissingParam,
})

function workflowOptionLabel(wf: Item) {
  const name = wf.flowModelName || wf.flowName || `流程 #${wf.id}`
  return wf.version ? `${name} v${wf.version}` : name
}

function workflowLabelById(id: unknown) {
  const wf = (props.workflows || []).find(item => Number(item.id) === Number(id))
  return wf ? (wf.flowModelName || wf.flowName || `流程 #${wf.id}`) : `流程 #${id}`
}

function setSubflowBinding(value: number | null) {
  if (!selectedSubflowRequirement.value) return
  emit('update:subflowBindings', {
    ...(props.subflowBindings || {}),
    [selectedSubflowRequirement.value.slotId]: value == null ? null : Number(value),
  })
}

function modelName(id: unknown) {
  return props.models.find(model => Number(model.id ?? model.modelId) === Number(id))?.modelName || `设备模型 #${id}`
}

function capabilityLabel(requirement: Item) {
  const node = (currentGroup.value?.nodes || []).find((item: Item) => String(item.slotId) === String(requirement.slotId))
  return presentCapabilityDisplayName(requirement, props.models, node)
}

function instanceName(instance: Item) {
  return instance.instanceName || instance.deviceName || `设备实例 #${instance.id}`
}

function instanceNameById(id: unknown) {
  const instance = props.instances.find(item => Number(item.id) === Number(id))
  return instance ? instanceName(instance) : ''
}

function instanceStatusLabel(instance: Item) {
  const status = String(instance.onlineStatus || instance.lifecycleStatus || '').toUpperCase()
  return ({ ONLINE: '在线', OFFLINE: '离线', IN_USE: '可用', RETIRED: '已停用', BUSY: '忙碌' } as Record<string, string>)[status] || '状态未知'
}

function setBinding(value: number | null) {
  if (!selectedRequirement.value || isSelectedFixedBinding.value) return
  emit('update:modelValue', { ...props.modelValue, [selectedRequirement.value.slotId]: value == null ? null : Number(value) })
}

function isParameterFilled(parameter: Item) {
  return !isParameterHole(parameterDisplayValue(parameter))
}

function formatFixedValue(value: unknown) {
  if (value === undefined || value === null || value === '') return '—'
  if (typeof value === 'boolean') return value ? 'true' : 'false'
  if (typeof value === 'object') {
    try {
      return JSON.stringify(value)
    } catch {
      return '—'
    }
  }
  return String(value)
}

function parameterDisplayValue(parameter: Item) {
  if (!parameter.hole) return parameter.modelValue
  return props.parameterBindings[selectedRequirement.value?.slotId]?.[parameter.name]
}

function setParameter(name: string, value: unknown) {
  if (!selectedRequirement.value) return
  const slotId = selectedRequirement.value.slotId
  emit('update:parameterBindings', {
    ...props.parameterBindings,
    [slotId]: {
      ...(props.parameterBindings[slotId] || {}),
      [name]: value
    }
  })
}

function applyToSameModel() {
  if (!selectedRequirement.value) return
  const instanceId = selectedInstanceId.value
  if (!instanceId) return
  const next = { ...props.modelValue }
  for (const requirement of props.requirements) {
    if (
      Number(requirement.deviceModelId) === Number(selectedRequirement.value.deviceModelId)
      && !isFixedDeviceBinding(requirement)
      && effectiveDeviceInstanceId(requirement, next) == null
    ) {
      next[requirement.slotId] = instanceId
    }
  }
  emit('update:modelValue', next)
}
</script>

<style scoped>
.resource-binding-panel {
  overflow: hidden;
  background: #ffffff;
}

.resource-binding-panel > .el-alert {
  margin: 8px 14px;
  width: auto;
}

.binding-workspace {
  display: block;
}

.graph-panel {
  min-width: 0;
}

.canvas-toolbar {
  min-height: 36px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 12px;
  padding: 4px 12px;
  border-bottom: 1px solid var(--sl-border-base, #e2e8f0);
  background: #f8fafc;
}

.flow-breadcrumb {
  display: flex;
  align-items: center;
  gap: 0;
  min-width: 0;
}
.flow-breadcrumb button {
  position: relative;
  padding: 0 18px 0 4px;
  border: 0;
  background: transparent;
  color: var(--sl-text-secondary, #64748b);
  font-size: 11.5px;
  cursor: pointer;
}
.flow-breadcrumb button::after {
  content: '›';
  position: absolute;
  right: 6px;
  color: var(--sl-text-disabled, #94a3b8);
}
.flow-breadcrumb button:last-child::after {
  display: none;
}
.flow-breadcrumb button.current {
  color: var(--sl-text-heading, #0f172a);
  font-weight: 600;
  cursor: default;
}

.graph-stage {
  position: relative;
  height: 460px;
  overflow: hidden;
  isolation: isolate;
}
.graph-empty {
  height: 460px;
  display: grid;
  place-items: center;
  color: var(--sl-text-disabled, #94a3b8);
  font-size: 11.5px;
}

.binding-progress {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 10px;
  font-size: 11.5px;
  color: var(--sl-text-secondary, #64748b);
}
.progress-summary b {
  color: var(--sl-text-heading, #0f172a);
  font-weight: 600;
}
.progress-actions {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.toolbar-action-btn {
  height: 24px;
  padding: 0 8px;
  border: 1px solid var(--sl-border-input, #cbd5e1);
  border-radius: 3px;
  background: #ffffff;
  color: var(--sl-primary, #2563eb);
  font-size: 11px;
  font-weight: 500;
  cursor: pointer;
}
.toolbar-action-btn:hover {
  border-color: var(--sl-primary, #2563eb);
  background: #eff6ff;
}

.drawer-node-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  width: 100%;
  padding-right: 8px;
}
.drawer-node-title {
  display: grid;
  gap: 2px;
  min-width: 0;
}
.drawer-node-title strong {
  overflow: hidden;
  color: var(--sl-text-heading, #0f172a);
  font-size: 13px;
  font-weight: 700;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.drawer-node-title span {
  color: var(--sl-text-secondary, #64748b);
  font-size: 11px;
  line-height: 1.4;
}
.drawer-fallback-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--sl-text-heading, #0f172a);
}

.node-drawer-body {
  display: flex;
  flex-direction: column;
  gap: 0;
}
.drawer-section {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px 16px;
  border-bottom: 1px solid var(--sl-border-base, #e2e8f0);
}
.drawer-section:last-child {
  border-bottom: none;
}
.no-param-hint {
  font-size: 11.5px;
  color: var(--sl-text-secondary, #64748b);
  padding: 8px 10px;
  background: #f8fafc;
  border: 1px solid var(--sl-border-base, #e2e8f0);
  border-radius: 4px;
}

.node-drawer-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.footer-left-actions {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.drawer-btn {
  height: 28px;
  padding: 0 12px;
  border: 1px solid var(--sl-border-input, #cbd5e1);
  border-radius: 4px;
  background: #ffffff;
  color: var(--sl-text-body, #334155);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
}
.drawer-btn:hover {
  border-color: #94a3b8;
  background: #f8fafc;
}
.drawer-btn.primary {
  border-color: var(--sl-primary, #2563eb);
  background: var(--sl-primary, #2563eb);
  color: #ffffff;
}
.drawer-btn.primary:hover {
  border-color: var(--sl-primary-hover, #1d4ed8);
  background: var(--sl-primary-hover, #1d4ed8);
}

.binding-details {
  display: grid;
  margin: 0;
}
.capability-detail-row {
  padding-top: 8px;
  border-top: 1px solid var(--sl-border-subtle, #f1f5f9);
}
.binding-details > div {
  display: grid;
  grid-template-columns: 64px 1fr;
  gap: 8px;
  padding: 3px 0;
  font-size: 11.5px;
}
.binding-details dt {
  color: var(--sl-text-secondary, #64748b);
  margin: 0;
}
.binding-details dd {
  color: var(--sl-text-heading, #0f172a);
  font-weight: 500;
  margin: 0;
}

.instance-field,
.parameter-field {
  display: grid;
  gap: 6px;
}
.instance-field-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.fixed-binding-badge {
  color: #475569;
  font-size: 10.5px;
  background: #f1f5f9;
  border: 1px solid #cbd5e1;
  border-radius: 3px;
  padding: 1px 6px;
}
.instance-field label,
.parameter-field > label {
  color: var(--sl-text-secondary, #64748b);
  font-size: 11px;
  font-weight: 600;
}
.instance-field :deep(.el-select) {
  width: 100%;
}
.instance-status {
  float: right;
  margin-left: 12px;
  color: var(--sl-text-secondary, #64748b);
}
.field-warning {
  color: var(--sl-warning, #d97706);
  font-size: 10px;
}
.sync-hint {
  margin: 2px 0 0;
  color: var(--sl-text-secondary, #64748b);
  font-size: 11px;
  line-height: 1.5;
}

.parameter-section {
  display: grid;
  gap: 8px;
}
.parameter-row {
  display: grid;
  gap: 4px;
}
.parameter-label {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}
.parameter-label strong {
  color: var(--sl-text-heading, #0f172a);
  font-size: 11px;
}
.parameter-label span {
  color: var(--sl-text-secondary, #64748b);
  font-size: 9.5px;
}
.param-tag {
  padding: 0 5px;
  border-radius: 3px;
  font-weight: 600;
  line-height: 16px;
}
.param-tag.required {
  background: #fff7ed;
  color: #c2410c;
}
.param-tag.filled {
  background: #f0fdf4;
  color: #15803d;
}
.param-tag.fixed {
  background: #f1f5f9;
  color: #64748b;
}
.collapsible-group {
  border: 1px solid var(--sl-border-base, #e2e8f0);
  border-radius: 6px;
  background: #f8fafc;
  overflow: hidden;
}
.group-toggle {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 7px 10px;
  border: 0;
  background: transparent;
  color: var(--sl-text-heading, #0f172a);
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
  text-align: left;
}
.group-toggle:hover {
  background: #f1f5f9;
}
.group-title {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.group-caret {
  width: 10px;
  color: var(--sl-text-secondary, #64748b);
  font-size: 10px;
}
.group-meta {
  color: var(--sl-text-secondary, #64748b);
  font-size: 10.5px;
  font-weight: 500;
}
.group-body {
  display: grid;
  gap: 8px;
  padding: 8px 10px 10px;
  border-top: 1px solid var(--sl-border-base, #e2e8f0);
  background: #ffffff;
}
.fixed-param-list {
  display: flex;
  flex-direction: column;
  border-top: 1px solid var(--sl-border-base, #e2e8f0);
  background: #ffffff;
}
.fixed-param-row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  padding: 5px 10px;
  border-bottom: 1px solid var(--sl-border-subtle, #f1f5f9);
  font-size: 11px;
}
.fixed-param-row:last-child {
  border-bottom: 0;
}
.fixed-param-name {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--sl-text-secondary, #475569);
}
.fixed-param-val {
  flex: none;
  max-width: 120px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--sl-text-heading, #0f172a);
  font-weight: 600;
  font-family: var(--sl-font-mono, ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace);
}

@media (max-width: 760px) {
  .graph-stage, .graph-empty {
    height: 390px;
  }
}
</style>

<style>
.node-binding-drawer .el-drawer__header {
  margin-bottom: 0;
  padding: 12px 16px;
  border-bottom: 1px solid var(--sl-border-base, #e2e8f0);
  background: #ffffff;
}
.node-binding-drawer .el-drawer__body {
  padding: 0;
  background: #ffffff;
}
.node-binding-drawer .el-drawer__footer {
  padding: 10px 16px;
  border-top: 1px solid var(--sl-border-base, #e2e8f0);
  background: #f8fafc;
}
</style>
