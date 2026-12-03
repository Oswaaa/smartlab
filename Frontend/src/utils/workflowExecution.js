import { buildWorkflowAutoLayout } from './workflowCanvas.js'
import { capabilityInputParameters } from './deviceCapabilityParameters.js'

export function interfaceDefinitionForSnapshot(node, row) {
  const interfaces = node?.interfaces || []
  const name = row?.interfaceName
  const direction = row?.direction
  return interfaces.find(item => item.name === name && item.direction === direction)
    || interfaces.find(item => item.name === name)
    || null
}

export function isExecutableWorkflow(workflow) {
  return String(workflow?.status || '').trim().toUpperCase() === 'ACTIVE'
}

export function filterExecutableWorkflows(workflows) {
  if (!Array.isArray(workflows)) return []
  const active = workflows.filter(isExecutableWorkflow)
  const supersededActiveIds = new Set()
  for (const item of active) {
    const predId = Number(item?.predecessorId)
    if (Number.isInteger(predId) && predId > 0) supersededActiveIds.add(predId)
  }
  return active.filter(item => !supersededActiveIds.has(Number(item?.id)))
}

export function normalizeInterfaceSnapshot(snapshot, direction) {
  if (snapshot == null) return []
  if (!Array.isArray(snapshot)) throw new Error('接口快照格式不符合当前协议')
  return snapshot.map((item) => {
    const signalName = item?.signalName
    if (!item || typeof item !== 'object' || Array.isArray(item) || typeof item.interfaceName !== 'string' || (signalName !== null && typeof signalName !== 'string')) {
      throw new Error('接口快照格式不符合当前协议')
    }
    return {
      direction,
      interfaceName: item.interfaceName,
      signalName,
      payload: Object.hasOwn(item, 'payload') ? item.payload : undefined,
    }
  })
}

export function normalizePortSnapshot(snapshot, direction) {
  if (snapshot == null) return []
  if (!Array.isArray(snapshot)) throw new Error('端口快照格式不符合当前协议')
  return snapshot.map((item) => {
    if (!item || typeof item !== 'object' || Array.isArray(item) || typeof item.portName !== 'string') {
      throw new Error('端口快照格式不符合当前协议')
    }
    return {
      direction,
      portName: item.portName,
      value: Object.hasOwn(item, 'value') ? item.value : null,
    }
  })
}

export function isSnapshotScalar(value) {
  return value == null || typeof value === 'string' || typeof value === 'number' || typeof value === 'boolean'
}

export function formatSnapshotScalar(value) {
  if (value === null || value === undefined) return '—'
  if (typeof value === 'boolean') return value ? 'true' : 'false'
  if (value === '') return '""'
  return String(value)
}

export function snapshotObjectEntries(value) {
  if (value == null || typeof value !== 'object' || Array.isArray(value)) return []
  return Object.entries(value)
}

export function hasSnapshotPayload(value) {
  if (value === undefined || value === null) return false
  if (typeof value === 'object') {
    if (Array.isArray(value)) return value.length > 0
    return Object.keys(value).length > 0
  }
  return true
}

export function visibleVariableEntries(variableSpace, node = null) {
  if (!variableSpace || typeof variableSpace !== 'object' || Array.isArray(variableSpace)) return []
  const declared = Array.isArray(node?.internalVariables)
    ? node.internalVariables
    : Array.isArray(node?.inVariables)
      ? node.inVariables
      : null
  if (declared) {
    const seen = new Set()
    const entries = []
    for (const item of declared) {
      const name = typeof item?.name === 'string' ? item.name.trim() : ''
      if (!name || name.startsWith('_') || seen.has(name)) continue
      seen.add(name)
      entries.push([name, Object.hasOwn(variableSpace, name) ? variableSpace[name] : null])
    }
    return entries
  }
  return Object.entries(variableSpace).filter(([name]) => !String(name).startsWith('_'))
}

export function triggerStatesOf(variableSpace) {
  const states = variableSpace?._triggerStates
  return states && typeof states === 'object' && !Array.isArray(states) ? states : {}
}

export function workflowTriggerIndexKey(interfaceName, index) {
  return `${interfaceName || ''}::__i::${index}`
}

export function isWorkflowTriggerFired(triggerStates, interfaceName, index) {
  return Boolean(triggerStates?.[workflowTriggerIndexKey(interfaceName, index)])
}

function isPlainRecord(value) {
  return Boolean(value) && typeof value === 'object' && !Array.isArray(value)
}

function hasParameterValue(value) {
  return value !== undefined && value !== null && value !== ''
}

function formatCapabilityParameterValue(value, unit = '') {
  if (!hasParameterValue(value)) return '—'
  let text
  if (typeof value === 'object') {
    try {
      text = JSON.stringify(value)
    } catch {
      text = '—'
    }
  } else {
    text = formatSnapshotScalar(value)
  }
  const suffix = typeof unit === 'string' ? unit.trim() : ''
  return suffix ? `${text} ${suffix}` : text
}

function emittedStatePayloadOf(step) {
  const snapshot = Array.isArray(step?.interfaceOutSnapshot) ? step.interfaceOutSnapshot : []
  const stateOut = snapshot.find(item => item?.interfaceName === 'Interface_state_out' && isPlainRecord(item?.payload))
    || snapshot.find(item => isPlainRecord(item?.payload?.parameters))
  return stateOut?.payload || null
}

function taskBindingParametersOf(node, binding, task) {
  if (isPlainRecord(binding?.boundCapabilityParameters)) return binding.boundCapabilityParameters
  const slotId = binding?.slotId || binding?.bindingKey || node?.slotId || node?.bindingKey
  const fromTask = slotId != null ? task?.resourceMap?.deviceBindings?.[slotId]?.capabilityParameters : null
  if (isPlainRecord(fromTask)) return fromTask
  if (isPlainRecord(binding?.capabilityParameters)) return binding.capabilityParameters
  return {}
}

export function resolveRuntimeCapabilityDisplay(node, { capabilities = [], step = null, binding = null, task = null } = {}) {
  if (node?.nodeType !== 'DEV_NODE') return null
  const capability = isPlainRecord(node?.capability) ? node.capability : {}
  const emittedPayload = emittedStatePayloadOf(step)
  const capabilityName = capability.capabilityName || emittedPayload?.capabilityName || ''
  if (!capabilityName) return { capabilityName: '', title: '未选择能力', parameters: [] }
  const definition = (capabilities || []).find(item => item?.capabilityName === capabilityName) || null
  const title = capability.displayName
    || capability.capabilityDisplayName
    || definition?.displayName
    || capabilityName
  const nodeParams = isPlainRecord(capability.capabilityParameters) ? capability.capabilityParameters : {}
  const bindingParams = taskBindingParametersOf(node, binding, task)
  const emittedParams = isPlainRecord(emittedPayload?.parameters) ? emittedPayload.parameters : {}

  const mergedValues = {}
  for (const source of [nodeParams, bindingParams, emittedParams]) {
    for (const [key, value] of Object.entries(source)) {
      if (hasParameterValue(value)) mergedValues[key] = value
      else if (!Object.hasOwn(mergedValues, key)) mergedValues[key] = value
    }
  }

  const baseDefinitions = definition
    ? capabilityInputParameters(definition)
    : Object.keys(mergedValues).map(name => ({ name, displayName: name }))
  const seen = new Set()
  const parameters = []
  for (const param of baseDefinitions) {
    const name = typeof param?.name === 'string' ? param.name : ''
    if (!name || seen.has(name)) continue
    seen.add(name)
    const value = Object.hasOwn(mergedValues, name) ? mergedValues[name] : undefined
    const hasValue = hasParameterValue(value)
    const unit = typeof param?.unit === 'string' ? param.unit.trim() : ''
    parameters.push({
      name,
      label: param?.displayName || name,
      value: hasValue ? value : null,
      unit,
      hasValue,
      displayValue: formatCapabilityParameterValue(value, unit),
    })
  }
  for (const [name, value] of Object.entries(emittedParams)) {
    if (seen.has(name) || !hasParameterValue(value)) continue
    seen.add(name)
    parameters.push({
      name,
      label: name,
      value,
      unit: '',
      hasValue: true,
      displayValue: formatCapabilityParameterValue(value),
    })
  }
  return { capabilityName, title, parameters }
}

export function summarizeRuntimeParamChips(chips = [], maxVisible = 2) {
  const list = Array.isArray(chips) ? chips.filter(item => item?.label) : []
  const limit = Math.max(1, Number(maxVisible) || 2)
  const allLines = list.map(item => item.text || (item.value ? `${item.label}: ${item.value}` : item.label))
  if (list.length <= limit) {
    return { visible: list, hiddenCount: 0, allLines }
  }
  return {
    visible: list.slice(0, limit),
    hiddenCount: list.length - limit,
    allLines,
  }
}

export function countDistinctBoundDeviceInstances(task) {
  const raw = task?.resourceMap?.deviceBindings
  if (!raw || typeof raw !== 'object') return 0
  const entries = Array.isArray(raw) ? raw : Object.values(raw)
  const ids = new Set()
  for (const item of entries) {
    const id = item && typeof item === 'object' ? item.deviceInstanceId : item
    if (id != null && id !== '') ids.add(String(id))
  }
  return ids.size
}

export function groupBindingsByDeviceInstance(bindings = []) {
  if (!Array.isArray(bindings) || !bindings.length) return []
  const groups = new Map()
  for (const binding of bindings) {
    if (!binding || typeof binding !== 'object') continue
    const hasInstance = binding.deviceInstanceId != null && binding.deviceInstanceId !== ''
    const key = hasInstance
      ? `instance:${binding.deviceInstanceId}`
      : `unbound:${binding.deviceModelId ?? binding.deviceModelName ?? ''}`
    if (!groups.has(key)) {
      groups.set(key, {
        key,
        deviceModelId: binding.deviceModelId ?? null,
        deviceModelName: binding.deviceModelName || '',
        deviceInstanceId: hasInstance ? binding.deviceInstanceId : null,
        instanceName: binding.instanceName || binding.deviceInstanceName || '',
        nodes: [],
      })
    }
    const group = groups.get(key)
    if (!group.deviceModelName && binding.deviceModelName) group.deviceModelName = binding.deviceModelName
    if (!group.instanceName && (binding.instanceName || binding.deviceInstanceName)) {
      group.instanceName = binding.instanceName || binding.deviceInstanceName
    }
    group.nodes.push(binding)
  }
  return Array.from(groups.values())
}

function snapshotHasValue(value) {
  return value !== null && value !== undefined
}

export function runtimeNodeToNodeConnections(connections = []) {
  return (connections || []).flatMap((connection) => {
    if (connection?.connectionType && connection.connectionType !== 'NODE_TO_NODE') return []
    if (connection?.target?.deviceModelId && !connection?.target?.nodeName) return []
    if (!connection?.source?.nodeName || !connection?.target?.nodeName) return []
    return [{ ...connection, connectionType: connection.connectionType || 'NODE_TO_NODE' }]
  })
}

export function buildStepTree(steps) {
  const nodes = new Map((steps ?? []).map(step => [step.id, { ...step, children: [] }]))
  const roots = []
  for (const step of nodes.values()) {
    const parent = nodes.get(step.parentStepId)
    if (parent) parent.children.push(step)
    else roots.push(step)
  }
  return roots
}

const RUNTIME_STATUSES = new Set(['PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'TERMINATING', 'TERMINATED'])

function runtimeStatus(status) {
  const normalized = String(status || '').toUpperCase()
  if (normalized === 'COMPLETED') return 'SUCCEEDED'
  if (normalized === 'ABORTED') return 'TERMINATED'
  return RUNTIME_STATUSES.has(normalized) ? normalized : 'WAITING'
}

function stepNodeName(step) {
  return step?.nodeName ?? step?.flowNodeName ?? step?.node?.name ?? null
}

function nodeIdRefsByName(workflow) {
  const map = new Map()
  const refs = workflow?.nodeIdRefs
  const list = Array.isArray(refs) ? refs : []
  for (const item of list) {
    if (item?.nodeName == null || item?.nodeIdRef == null) continue
    map.set(String(item.nodeName), String(item.nodeIdRef))
  }
  return map
}

function definitionIdRef(node, refsByName) {
  const direct = node?.nodeIdRef ?? node?.idRef ?? node?.flowNodeId
  if (direct != null && String(direct) !== '') return String(direct)
  return refsByName.get(String(node?.name || '')) ?? null
}

export function workflowNodeNameByIdRef(workflow, nodeIdRef) {
  if (nodeIdRef == null || workflow == null) return null
  const key = String(nodeIdRef)
  const refs = Array.isArray(workflow.nodeIdRefs) ? workflow.nodeIdRefs : []
  for (const item of refs) {
    if (String(item?.nodeIdRef) === key && item?.nodeName) return item.nodeName
  }
  const nodes = workflow.nodesDef || workflow.nodes || []
  const matched = nodes.find(node => String(node?.nodeIdRef ?? node?.idRef ?? '') === key)
  return matched?.name || null
}

function latestStep(steps) {
  return [...steps].sort((left, right) => Number(right?.id ?? 0) - Number(left?.id ?? 0))[0] || null
}

export const UNSTARTED_PARENT_STEP_ID = 'unstarted'

export function sameStepParent(step, parentStepId) {
  if (parentStepId === UNSTARTED_PARENT_STEP_ID) return false
  const raw = step?.parentStepId
  const actual = raw == null || raw === '' ? null : Number(raw)
  if (parentStepId == null || parentStepId === '') return actual == null || Number.isNaN(actual)
  return actual === Number(parentStepId)
}

export function stepsForLayer(steps, parentStepId) {
  return (Array.isArray(steps) ? steps : []).filter(step => sameStepParent(step, parentStepId))
}

export function matchLayerStep(definition, layerSteps, refsByName = new Map()) {
  const name = definition?.name
  const named = (layerSteps || []).filter(step => stepNodeName(step) && stepNodeName(step) === name)
  if (named.length) return latestStep(named)
  const idRef = definitionIdRef(definition, refsByName)
  if (idRef == null || idRef === '') return null
  const keyed = (layerSteps || []).filter(step => step?.nodeIdRef != null && String(step.nodeIdRef) === String(idRef))
  return latestStep(keyed)
}

export function workflowDocumentFromGroup(group) {
  if (!group) return { nodesDef: [], interfaceConnections: [], portConnections: [] }
  const nodes = group.nodes || []
  return {
    nodesDef: nodes,
    nodes,
    interfaceConnections: group.interfaceConnections || [],
    portConnections: group.portConnections || [],
    nodeIdRefs: nodes.map(node => ({ nodeName: node.name, nodeIdRef: node.nodeIdRef })),
  }
}

export function runtimeGroupTrail(groups, groupKey) {
  const list = Array.isArray(groups) ? groups : []
  const byKey = new Map(list.map(group => [group.groupKey, group]))
  const trail = []
  let key = groupKey || list[0]?.groupKey || 'root'
  const seen = new Set()
  while (key && byKey.has(key) && !seen.has(key)) {
    seen.add(key)
    const group = byKey.get(key)
    trail.unshift(group)
    key = group.parentGroupKey
  }
  return trail
}

export function runtimeTrailLabel(group, index) {
  if (!group) return '流程'
  if (index === 0) return group.flowName || '主流程'
  const segments = String(group.occurrencePath || '').split(/\s+\/\s+/).filter(Boolean)
  return segments[segments.length - 1] || group.flowName || '子流程'
}

export function runtimeParentStepId(groups, steps, groupKey) {
  if (!groupKey || groupKey === 'root') return null
  const list = Array.isArray(groups) ? groups : []
  const byKey = new Map(list.map(group => [group.groupKey, group]))
  const group = byKey.get(groupKey)
  if (!group) return null
  const parentKey = group.parentGroupKey
  if (!parentKey) return null
  const parentStepId = runtimeParentStepId(groups, steps, parentKey)
  const parentGroup = byKey.get(parentKey)
  const caller = (parentGroup?.nodes || []).find(node => node.childGroupKey === groupKey)
  if (!caller) return UNSTARTED_PARENT_STEP_ID
  const step = matchLayerStep(
    caller,
    stepsForLayer(steps, parentStepId),
    nodeIdRefsByName(workflowDocumentFromGroup(parentGroup)),
  )
  return step?.id ?? UNSTARTED_PARENT_STEP_ID
}

export function buildRuntimeGraph(workflow, steps, options = {}) {
  const parentStepId = Object.prototype.hasOwnProperty.call(options, 'parentStepId')
    ? options.parentStepId
    : null
  const definitions = workflow?.nodesDef ?? workflow?.nodes ?? []
  const allSteps = Array.isArray(steps) ? steps : []
  const layerSteps = stepsForLayer(allSteps, parentStepId)
  const stepTree = buildStepTree(allSteps)
  const treeById = new Map()
  const indexTree = (items) => items.forEach(item => { treeById.set(item.id, item); indexTree(item.children || []) })
  indexTree(stepTree)
  const refsByName = nodeIdRefsByName(workflow)

  const nodes = definitions.map((definition, index) => {
    const name = definition?.name ?? `node-${index + 1}`
    const step = matchLayerStep(definition, layerSteps, refsByName)
    return {
      ...definition,
      name,
      status: step ? runtimeStatus(step.nodeStatus ?? step.status) : 'WAITING',
      stepId: step?.id ?? null,
      step: step || null,
      children: step ? (treeById.get(step.id)?.children || []) : [],
    }
  })
  const layout = buildWorkflowAutoLayout(
    nodes,
    workflow?.interfaceConnections ?? [],
    workflow?.portConnections ?? [],
  )
  for (const node of nodes) {
    node.position = layout[node.name] || { x: 80, y: 120 }
  }
  const runtimeNodeByName = new Map(nodes.map(node => [node.name, node]))

  const interfaceEdges = runtimeNodeToNodeConnections(workflow?.interfaceConnections).map((connection, index) => {
    const sourceName = connection?.source?.interfaceName
    const targetName = connection?.target?.interfaceName
    const targetNode = runtimeNodeByName.get(connection?.target?.nodeName)
    const targetSnapshot = Array.isArray(targetNode?.step?.interfaceInSnapshot)
      ? targetNode.step.interfaceInSnapshot
      : []
    const accepted = targetSnapshot.find(item => item?.interfaceName === targetName)
    return {
      id: `interface-${index}`,
      kind: 'INTERFACE',
      source: connection?.source?.nodeName,
      target: connection?.target?.nodeName,
      sourceName,
      targetName,
      sourceHandle: `interface:${sourceName}`,
      targetHandle: `interface:${targetName}`,
      used: typeof accepted?.signalName === 'string' && accepted.signalName.length > 0,
      targetStatus: targetNode?.status ?? 'WAITING',
    }
  }).filter(edge => edge.source && edge.target)
  const portEdges = (workflow?.portConnections ?? []).map((connection, index) => {
    const targetNode = runtimeNodeByName.get(connection?.target?.nodeName)
    const targetSnapshot = Array.isArray(targetNode?.step?.portInSnapshot)
      ? targetNode.step.portInSnapshot
      : []
    const accepted = targetSnapshot.find(item => item?.portName === connection?.target?.portName)
    return {
      id: `port-${index}`,
      kind: 'PORT',
      source: connection?.source?.nodeName,
      target: connection?.target?.nodeName,
      sourceName: connection?.source?.portName,
      targetName: connection?.target?.portName,
      sourceHandle: `port:${connection?.source?.portName}`,
      targetHandle: `port:${connection?.target?.portName}`,
      used: snapshotHasValue(accepted?.value),
      targetStatus: targetNode?.status ?? 'WAITING',
    }
  }).filter(edge => edge.source && edge.target)
  return { nodes, edges: [...interfaceEdges, ...portEdges] }
}

const TECHNICAL_EVENT_PATTERN = /轮询|线程池|调度器|队列领取|心跳|锁续期|扫描完成/

export function businessExecutionEvents(logs) {
  return (logs ?? []).filter(log =>
    log?.sourceType !== 'SYSTEM' && !TECHNICAL_EVENT_PATTERN.test(String(log?.logInfo ?? '')))
}

function nodeNameFromLogInfo(info) {
  const text = String(info || '')
  const created = text.match(/^节点已创建:\s*(.+?)(?:\s*\(#\d+\))?\s*$/)
  if (created) return created[1].trim()
  const named = text.match(/^节点\s+(.+?)(?:\s*\(#\d+\))?\s+(?:生命周期|接口)/)
  if (named) return named[1].trim()
  return null
}

export function businessEventNodeName(log, steps = [], workflow = null) {
  const step = (steps || []).find(item => log?.taskStepId != null && item?.id === log.taskStepId)
  if (step) {
    const fromStep = step.nodeName || workflowNodeNameByIdRef(workflow, step.nodeIdRef)
    if (fromStep) return fromStep
  }
  return nodeNameFromLogInfo(log?.logInfo)
}

export function groupBusinessExecutionEvents(logs, steps = [], workflow = null, options = {}) {
  const scoped = Object.prototype.hasOwnProperty.call(options, 'parentStepId')
  const parentStepId = options.parentStepId
  const layerSteps = scoped ? stepsForLayer(steps, parentStepId) : (steps || [])
  const layerStepIds = new Set(layerSteps.map(step => step?.id).filter(id => id != null))
  const nodes = options.nodes || workflow?.nodesDef || workflow?.nodes || []
  const nodeByName = new Map(nodes.filter(node => node?.name).map(node => [node.name, node]))
  const layerNames = new Set(nodeByName.keys())
  for (const step of layerSteps) {
    const name = stepNodeName(step)
    if (name) layerNames.add(name)
  }
  const groups = []
  const index = new Map()
  for (const event of businessExecutionEvents(logs)) {
    if (scoped) {
      if (event?.taskStepId != null) {
        if (!layerStepIds.has(event.taskStepId)) continue
      } else {
        const parsedName = nodeNameFromLogInfo(event?.logInfo)
        if (parsedName) {
          if (!layerNames.has(parsedName)) continue
        } else if (parentStepId != null) {
          continue
        }
      }
    }
    const nodeName = businessEventNodeName(event, steps, workflow)
    const key = nodeName || (
      event?.sourceType === 'CONSTRAINT' ? '__constraint__'
        : event?.sourceType === 'TASK' || event?.sourceType === 'MANUAL' ? '__task__'
          : '__other__'
    )
    const definition = nodeName ? nodeByName.get(nodeName) : null
    const label = nodeName
      || (key === '__constraint__' ? '任务约束' : key === '__task__' ? '任务' : '其他')
    if (!index.has(key)) {
      index.set(key, groups.length)
      groups.push({
        key,
        nodeName: nodeName || null,
        label,
        childGroupKey: definition?.childGroupKey || null,
        nodeType: definition?.nodeType || null,
        stepId: nodeName ? (matchLayerStep(definition || { name: nodeName }, layerSteps)?.id ?? null) : null,
        events: [],
      })
    }
    groups[index.get(key)].events.push(event)
  }
  return groups
}
