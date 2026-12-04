<template>
  <section class="business-panel">
    <template v-if="node.nodeType === 'DEV_NODE'">
      <section class="capability-config-card">
        <div class="panel-section-heading">
          <div class="heading-text">
            <h4>设备能力配置</h4>
            <p>选择设备模型提供的业务能力，并配置本次调用参数。</p>
          </div>
          <span class="param-count-badge">{{ inputParameters.length }} 项参数</span>
        </div>

        <div class="capability-selector-row">
          <div class="field-description">
            <strong>绑定设备实例</strong>
            <span>（可选，留空则创建任务时绑定；选定后创建任务不可更改）</span>
          </div>
          <el-select
            :model-value="node.deviceInstanceId ?? null"
            filterable
            clearable
            :disabled="readonly"
            placeholder="留空（创建任务时再绑定）"
            @update:model-value="updateDeviceInstance"
          >
            <el-option
              v-for="inst in deviceInstances"
              :key="inst.id"
              :label="inst.instanceName || inst.deviceName || `设备实例 #${inst.id}`"
              :value="Number(inst.id)"
            />
          </el-select>
        </div>

        <div class="capability-selector-row">
          <div class="field-description">
            <strong>执行能力</strong>
            <span>（选择当前节点在运行时调用的设备能力）</span>
          </div>
          <el-select
            :model-value="node.capability?.capabilityName"
            filterable
            :disabled="readonly || !contractReady"
            placeholder="请选择设备能力"
            @update:model-value="changeCapability"
          >
            <el-option
              v-for="item in deviceCapabilities"
              :key="item.capabilityName"
              :label="item.displayName || item.capabilityName"
              :value="item.capabilityName"
            />
          </el-select>
        </div>

        <div class="parameter-subheading">
          <strong>能力参数</strong>
            <span>（已填写的值随流程发布）</span>
        </div>

        <div v-if="inputParameters.length" class="capability-parameter-form">
          <div v-for="parameter in inputParameters" :key="parameter.name" class="parameter-form-row">
            <div class="parameter-description">
              <div class="param-label-group">
                <strong class="param-name">{{ parameter.displayName || parameter.name }}</strong>
                <span class="param-desc">{{ parameter.required === false ? '可以不写' : '留空则创建任务时填写' }}</span>
              </div>
              <el-tag size="small" type="info" class="param-type-tag">{{ parameter.dataType }}</el-tag>
            </div>
            <div class="parameter-control">
              <WorkflowTypedValueInput
                :model-value="node.capability?.capabilityParameters?.[parameter.name]"
                :disabled="readonly"
                :nullable="true"
                :data-type="parameter.dataType"
                :options="parameter.allowedValues || parameter.enumValues || parameter.options || []"
                @update:model-value="updateParameter(parameter.name, $event)"
              />
            </div>
          </div>
        </div>
        <WorkflowConfigurationEmpty v-else title="该能力无需配置参数" description="当前能力不需要额外输入，运行时将直接使用能力定义。" />
      </section>
    </template>

    <template v-else-if="node.nodeType === 'SUBFLOW_NODE'">
      <section class="capability-config-card">
        <div class="panel-section-heading">
          <div class="heading-text">
            <h4>子流程调用配置</h4>
            <p>支持固定引用某个子流程，或按流程类别留空为动态槽位（创建任务时选择）。</p>
          </div>
        </div>
        <div class="capability-selector-row">
          <div class="field-description">
            <strong>绑定方式</strong>
            <span>（固定子流程，或按类别在创建任务时动态选择）</span>
          </div>
          <el-radio-group
            :model-value="isDynamicSubflow ? 'dynamic' : 'fixed'"
            size="small"
            :disabled="readonly"
            @update:model-value="switchSubflowMode"
          >
            <el-radio-button value="fixed">固定子流程</el-radio-button>
            <el-radio-button value="dynamic">按类别动态选择</el-radio-button>
          </el-radio-group>
        </div>

        <div v-if="isDynamicSubflow" class="capability-selector-row">
          <div class="field-description">
            <strong>限定流程类别</strong>
            <span>（创建任务时只列出该类别下已启用的子流程）</span>
          </div>
          <el-autocomplete
            :model-value="node.subFlowModelClass || ''"
            :fetch-suggestions="queryFlowClasses"
            :trigger-on-focus="true"
            clearable
            maxlength="60"
            :disabled="readonly"
            placeholder="直接输入或选择流程类别，如：拿取石英管"
            @update:model-value="updateSubflowClass"
            @select="item => updateSubflowClass(item?.value)"
          />
        </div>

        <div v-else class="capability-selector-row">
          <div class="field-description">
            <strong>固定子流程</strong>
            <span>（任务执行时直接调用该子流程）</span>
          </div>
          <el-select
            :model-value="node.subFlowModelId ?? null"
            filterable
            clearable
            :disabled="readonly"
            placeholder="选择已启用的子流程"
            @update:model-value="updateFixedSubflow"
          >
            <el-option
              v-for="wf in activeWorkflows"
              :key="wf.id"
              :label="`${wf.flowModelName || wf.flowName || wf.name} v${wf.version || 1}${wf.flowModelClass ? ` · ${wf.flowModelClass}` : ''}`"
              :value="Number(wf.id)"
            />
          </el-select>
        </div>

        <dl class="property-list">
          <div>
            <dt>当前配置</dt>
            <dd>
              <template v-if="isDynamicSubflow">
                动态槽位 · 类别「{{ node.subFlowModelClass || '未指定' }}」
              </template>
              <template v-else>
                {{ node.subFlowModelName
                  ? `${node.subFlowModelName}${node.subFlowModelVersion ? ` (v${node.subFlowModelVersion})` : ''}`
                  : `ID ${node.subFlowModelId || '-'}` }}
              </template>
            </dd>
          </div>
          <div><dt>进入条件</dt><dd>父节点进入运行状态后，由引擎创建子流程执行上下文</dd></div>
          <div><dt>完成条件</dt><dd>子流程到达结束节点后，由引擎通知父节点</dd></div>
        </dl>
      </section>
    </template>

    <template v-else-if="['BRANCH', 'AGGREGATE'].includes(node.functionType)">
      <section class="calculation-rule-card">
        <div class="panel-section-heading">
          <div class="heading-text">
            <h4>计算规则配置</h4>
            <p>将计算结果写入内部变量，控制接口触发器可继续引用该变量。</p>
          </div>
          <span class="param-count-badge">可选配置</span>
        </div>
        <div class="calculation-editor">
          <WorkflowExpressionEditor
            variant="spacious"
            :model-value="node.expression"
            :readonly="readonly"
            :variables="node.internalVariables || []"
            :assignment="true"
            :temporal="true"
            @update:model-value="updateBasic('expression', $event)"
          />
        </div>
      </section>
    </template>

    <div v-else class="semantic-card">
      <strong>{{ guidance.title }}</strong>
      <span>{{ guidance.detail }}</span>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import WorkflowTypedValueInput from './WorkflowTypedValueInput.vue'
import WorkflowConfigurationEmpty from './WorkflowConfigurationEmpty.vue'
import WorkflowExpressionEditor from './WorkflowExpressionEditor.vue'
import { replaceCapability } from '../../../../../utils/workflowNodeDefinition.js'
import { capabilityInputParameters } from '../../../../../utils/deviceCapabilityParameters.js'

type Item = Record<string, any>
const props = withDefaults(defineProps<{ node: Item, readonly?: boolean, contractReady?: boolean, deviceCapabilities?: Item[], deviceInstances?: Item[], workflowClasses?: string[], activeWorkflows?: Item[], guidance?: Item }>(), {
  readonly: false,
  contractReady: false,
  deviceCapabilities: () => [],
  deviceInstances: () => [],
  workflowClasses: () => [],
  activeWorkflows: () => [],
  guidance: () => ({ title: '节点配置', detail: '配置节点业务参数。' }),
})
const emit = defineEmits<{ 'update:node': [node: Item] }>()
const selectedCapability = computed(() => props.deviceCapabilities.find(item => item.capabilityName === props.node.capability?.capabilityName))
const inputParameters = computed(() => capabilityInputParameters(selectedCapability.value))
const isDynamicSubflow = computed(() => props.node?.subFlowModelId == null || Number(props.node?.subFlowModelId) <= 0)

function publish(next: Item) { if (!props.readonly) emit('update:node', next) }
function updateBasic(field: string, value: unknown) { publish({ ...props.node, [field]: value }) }
function switchSubflowMode(mode: string) {
  if (mode === 'dynamic') {
    const next = { ...props.node, subFlowModelId: null }
    delete next.subFlowModelName
    delete next.subFlowModelVersion
    publish(next)
  } else {
    const first = props.activeWorkflows.find(w => !props.node.subFlowModelClass || w.flowModelClass === props.node.subFlowModelClass) || props.activeWorkflows[0]
    if (first) updateFixedSubflow(Number(first.id))
  }
}
function queryFlowClasses(queryString: string, cb: (results: Array<{ value: string }>) => void) {
  const q = String(queryString || '').trim().toLowerCase()
  const list = (props.workflowClasses || [])
    .filter(cls => !q || cls.toLowerCase().includes(q))
    .map(cls => ({ value: cls }))
  cb(list)
}
function updateSubflowClass(value: unknown) {
  publish({ ...props.node, subFlowModelId: null, subFlowModelClass: value == null ? '' : String(value) })
}
function updateFixedSubflow(value: unknown) {
  const id = Number(value)
  if (!Number.isInteger(id) || id <= 0) {
    switchSubflowMode('dynamic')
    return
  }
  const matched = props.activeWorkflows.find(w => Number(w.id) === id)
  publish({
    ...props.node,
    subFlowModelId: id,
    subFlowModelName: matched ? (matched.flowModelName || matched.flowName || matched.name || '') : '',
    subFlowModelVersion: matched?.version || 1,
    subFlowModelClass: matched?.flowModelClass || props.node.subFlowModelClass || null,
  })
}
function changeCapability(name: string) {
  if (!props.contractReady) return
  const capability = props.deviceCapabilities.find(item => item.capabilityName === name)
  if (capability) publish(replaceCapability(props.node, capability, props.node.capability))
}
function updateParameter(name: string, value: unknown) {
  publish({ ...props.node, capability: { ...props.node.capability, capabilityParameters: { ...props.node.capability?.capabilityParameters, [name]: value } } })
}
function updateDeviceInstance(value: unknown) {
  const next = { ...props.node }
  if (value == null || value === '' || Number(value) <= 0) {
    delete next.deviceInstanceId
  } else {
    next.deviceInstanceId = Number(value)
  }
  publish(next)
}
</script>

<style scoped>
.business-panel {
  display: grid;
  gap: 12px;
  padding: 0;
  background: transparent;
}
.business-panel :deep(.el-select),
.business-panel :deep(.el-autocomplete),
.business-panel :deep(.el-input-number) {
  width: 100%;
}
.capability-config-card,
.calculation-rule-card {
  border: 1px solid var(--sl-border-base, #e2e8f0);
  border-radius: var(--sl-radius-sm, 6px);
  background: #ffffff;
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.02);
  overflow: hidden;
}
.panel-section-heading {
  min-height: 44px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 14px;
  border-bottom: 1px solid var(--sl-border-subtle, #f1f5f9);
  background: #ffffff;
}
.heading-text {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.panel-section-heading h4 {
  margin: 0;
  color: var(--sl-text-heading, #0f172a);
  font-size: 13px;
  font-weight: 700;
}
.panel-section-heading p {
  margin: 0;
  color: var(--sl-text-secondary, #64748b);
  font-size: 11px;
  line-height: 16px;
}
.param-count-badge {
  font-size: 10.5px;
  font-weight: 600;
  color: var(--sl-primary, #2563eb);
  background: var(--sl-primary-light, #eff6ff);
  padding: 1px 6px;
  border-radius: 4px;
  flex: none;
}
.capability-selector-row {
  display: grid;
  gap: 6px;
  padding: 10px 14px;
  border-bottom: 1px solid var(--sl-border-subtle, #f1f5f9);
}
.field-description {
  display: flex;
  align-items: baseline;
  gap: 6px;
}
.field-description strong {
  color: var(--sl-text-heading, #0f172a);
  font-size: 12px;
  font-weight: 600;
}
.field-description span {
  color: var(--sl-text-secondary, #64748b);
  font-size: 10.5px;
}
.parameter-subheading {
  display: flex;
  align-items: baseline;
  gap: 6px;
  padding: 10px 14px 6px;
  background: #ffffff;
}
.parameter-subheading strong {
  font-size: 12px;
  font-weight: 600;
  color: var(--sl-text-heading, #0f172a);
}
.parameter-subheading span {
  color: var(--sl-text-secondary, #64748b);
  font-size: 10.5px;
}
.capability-parameter-form {
  display: flex;
  flex-direction: column;
}
.parameter-form-row {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 8px 14px 10px;
  border-bottom: 1px solid var(--sl-border-subtle, #f1f5f9);
  transition: background-color 0.15s ease;
}
.parameter-form-row:last-child {
  border-bottom: none;
}
.parameter-form-row:hover {
  background: var(--sl-bg-hover, #f8fafc);
}
.parameter-description {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}
.param-label-group {
  display: flex;
  align-items: baseline;
  gap: 6px;
  flex-wrap: wrap;
}
.param-name {
  color: var(--sl-text-heading, #0f172a);
  font-size: 11.5px;
  font-weight: 600;
}
.param-desc {
  color: var(--sl-text-secondary, #64748b);
  font-size: 10.5px;
}
.param-type-tag {
  font-size: 10px;
  font-family: var(--sl-font-mono);
  margin-left: auto;
  flex: none;
}
.parameter-control {
  width: 100%;
}
.calculation-editor {
  padding: 12px 14px;
}
.semantic-card {
  display: grid;
  gap: 6px;
  padding: 14px;
  border: 1px solid var(--sl-border-base, #e2e8f0);
  border-radius: var(--sl-radius-sm, 6px);
  background: #ffffff;
}
.semantic-card strong {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--sl-text-heading, #0f172a);
}
.semantic-card span {
  color: var(--sl-text-body, #334155);
  font-size: 11.5px;
  line-height: 1.6;
}
.property-list {
  margin: 0;
  border-top: 1px solid var(--sl-border-subtle, #f1f5f9);
}
.property-list > div {
  display: grid;
  grid-template-columns: 120px 1fr;
  border-bottom: 1px solid var(--sl-border-subtle, #f1f5f9);
}
.property-list > div:last-child {
  border-bottom: none;
}
.property-list dt,
.property-list dd {
  margin: 0;
  padding: 10px 14px;
  font-size: 11.5px;
  line-height: 1.6;
}
.property-list dt {
  background: var(--sl-bg-hover, #f8fafc);
  color: var(--sl-text-secondary, #64748b);
}
.property-list dd {
  color: var(--sl-text-heading, #0f172a);
}
</style>
