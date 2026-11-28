import test from 'node:test'
import assert from 'node:assert/strict'
import {
  adoptPreparedWorkflow,
  indexWorkflowIssues,
  parseImportedWorkflowJson,
  toDesignerWorkflow,
  toWorkflowModelDocument,
  workflowModelDisplayName,
  workflowModelName,
  workflowNodes,
} from '../src/utils/workflowAuthoring.js'
import { analyzeWorkflowGraph } from '../src/utils/workflowGraph.js'

test('issues are indexed by model element instead of raw JSON path', () => {
  const index = indexWorkflowIssues([{ elementType: 'PORT', elementId: 'temperatureOut', blocking: true }])
  assert.equal(index.byElement.PORT.temperatureOut.length, 1)
})

test('designer form converts to schema model document without version or system markers', () => {
  const document = toWorkflowModelDocument({
    id: 9,
    name: '恒温反应',
    description: '说明',
    version: 3,
    status: 'ACTIVE',
    nodesDef: [{
      name: 'start1',
      nodeType: 'FUNC_NODE',
      _system: true,
      _systemKey: 'start.lifecycle',
      lifecycle: { initialStateName: 'PENDING', _system: true },
    }],
    interfaceConnections: [],
    portConnections: [],
  })

  assert.deepEqual(document.metadata, {
    flowModelId: 9,
    flowModelName: '恒温反应',
    description: '说明',
  })
  assert.equal(document.nodes[0].name, 'start1')
  assert.equal(document.nodes[0]._system, undefined)
  assert.equal(document.nodes[0].lifecycle._system, undefined)
  assert.equal(document.version, undefined)
  assert.equal(document.status, undefined)
  assert.equal(document.nodesDef, undefined)
})

test('cycle policy round-trips without changing existing workflow connections', () => {
  const existing = {
    connectionType: 'NODE_TO_NODE',
    source: { nodeName: 'camera', interfaceName: 'workflow-out' },
    target: { nodeName: 'aggregate', interfaceName: 'workflow-in' },
  }
  const feedback = {
    connectionType: 'NODE_TO_NODE',
    source: { nodeName: 'check', interfaceName: 'workflow-out' },
    target: { nodeName: 'aggregate', interfaceName: 'workflow-in-retry' },
    loop: { id: 'close-retry', maxTraversals: 3 },
  }
  const input = {
    id: 17,
    name: '闭合重试',
    nodesDef: [{ name: 'camera' }, { name: 'aggregate' }, { name: 'check' }],
    interfaceConnections: [existing, feedback],
  }

  const saved = toWorkflowModelDocument(input)
  const loaded = toDesignerWorkflow({
    metadata: saved.metadata,
    nodes: saved.nodes,
    interfaceConnections: saved.interfaceConnections,
  })

  assert.deepEqual(saved.interfaceConnections, [existing, feedback])
  assert.deepEqual(loaded.interfaceConnections, [existing, feedback])
})

test('accepts a cycle made only from ordinary execution connections', () => {
  const result = analyzeWorkflowGraph([
    { name: 'start', functionType: 'START' },
    { name: 'branch', functionType: 'BRANCH' },
    { name: 'prepare', functionType: 'BRANCH' },
    { name: 'end', functionType: 'END' },
  ], [
    connection('start', 'branch'),
    connection('branch', 'prepare'),
    connection('prepare', 'branch'),
    connection('branch', 'end'),
  ])

  assert.equal(result.valid, true, JSON.stringify(result.issues))
})

function connection(source, target) {
  return {
    connectionType: 'NODE_TO_NODE',
    source: { nodeName: source, interfaceName: 'workflow-out' },
    target: { nodeName: target, interfaceName: 'workflow-in' },
  }
}

test('detail view and preparation response hydrate the designer form', () => {
  const designer = toDesignerWorkflow({
    metadata: { flowModelId: 4, flowModelName: '测试流程', description: '' },
    nodes: [{ name: 'start1' }],
    interfaceConnections: [],
    portConnections: [],
    version: 2,
    status: 'ACTIVE',
  })
  assert.equal(designer.id, 4)
  assert.equal(designer.name, '测试流程')
  assert.equal(designer.version, 2)
  assert.equal(designer.status, 'ACTIVE')
  assert.equal(designer.nodesDef[0].name, 'start1')

  const adopted = adoptPreparedWorkflow({
    definition: {
      metadata: { flowModelId: 4, flowModelName: '测试流程', description: '' },
      nodes: [{ name: 'end1' }],
      interfaceConnections: [],
      portConnections: [],
    },
    version: 2,
    status: 'DRAFT',
  })
  assert.equal(adopted.name, '测试流程')
  assert.equal(adopted.status, 'DRAFT')
  assert.equal(adopted.nodesDef[0].name, 'end1')
})

test('workflow display helpers read unified flowModelName', () => {
  assert.equal(workflowModelName({ flowModelName: 'A' }), 'A')
  assert.equal(workflowModelName({ metadata: { flowModelName: 'B' } }), 'B')
  assert.equal(workflowModelName({ name: 'C' }), 'C')
  assert.equal(workflowNodes({ nodes: [{ name: 'n' }] })[0].name, 'n')
  assert.equal(workflowNodes({ nodesDef: [{ name: 'n2' }] })[0].name, 'n2')
})

test('workflow display name includes the version when it is known', () => {
  assert.equal(workflowModelDisplayName({ name: '恒温反应', version: 3 }), '恒温反应 v3')
  assert.equal(workflowModelDisplayName({ name: '恒温反应', version: 0 }), '恒温反应')
  assert.equal(workflowModelDisplayName({ flowModelName: '流程' }), '流程')
})

test('parseImportedWorkflowJson loads exported model JSON as an unsaved draft', () => {
  const raw = JSON.stringify({
    metadata: { flowModelId: 130, flowModelName: '将1#通道气密连接器打开', description: '导出的流程' },
    nodes: [{ name: 'start1', nodeType: 'FUNC_NODE', functionType: 'START' }],
    interfaceConnections: [{ connectionType: 'NODE_TO_NODE', source: { nodeName: 'start1', interfaceName: 'out' }, target: { nodeName: 'end1', interfaceName: 'in' } }],
    portConnections: [],
  })

  const imported = parseImportedWorkflowJson(raw, '将1#通道气密连接器打开_V1 (6).json')
  assert.equal(imported.id, null)
  assert.equal(imported.status, 'DRAFT')
  assert.equal(imported.version, 1)
  assert.equal(imported.name, '将1#通道气密连接器打开')
  assert.equal(imported.description, '导出的流程')
  assert.equal(imported.nodesDef.length, 1)
  assert.equal(imported.interfaceConnections.length, 1)
})

test('parseImportedWorkflowJson falls back to file name and rejects invalid documents', () => {
  const imported = parseImportedWorkflowJson(JSON.stringify({ nodes: [] }), '加热流程_V2 (1).json')
  assert.equal(imported.name, '加热流程')
  assert.deepEqual(imported.nodesDef, [])

  assert.throws(() => parseImportedWorkflowJson('{bad json'), /无法解析/)
  assert.throws(() => parseImportedWorkflowJson(JSON.stringify({ metadata: {} })), /nodes/)
})
