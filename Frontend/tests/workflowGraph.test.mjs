import test from 'node:test'
import assert from 'node:assert/strict'
import { analyzeWorkflowGraph } from '../src/utils/workflowGraph.js'

const nodes = [
  { name: 'start', functionType: 'START' },
  { name: 'header' },
  { name: 'body' },
  { name: 'end', functionType: 'END' },
]

function connections(loop) {
  return [
    { connectionType: 'NODE_TO_NODE', source: { nodeName: 'start' }, target: { nodeName: 'header' } },
    { connectionType: 'NODE_TO_NODE', source: { nodeName: 'header' }, target: { nodeName: 'body' } },
    { connectionType: 'NODE_TO_NODE', source: { nodeName: 'body' }, target: { nodeName: 'header' }, loop },
    { connectionType: 'NODE_TO_NODE', source: { nodeName: 'body' }, target: { nodeName: 'end' } },
  ]
}

test('accepts a string loop id and a positive integer traversal limit', () => {
  const result = analyzeWorkflowGraph(nodes, connections({ id: 'retry', maxTraversals: 3 }))

  assert.equal(result.valid, true, result.issues.map(issue => issue.code).join(', '))
})

test('rejects a string traversal limit instead of coercing it to a number', () => {
  const result = analyzeWorkflowGraph(nodes, connections({ id: 'retry', maxTraversals: '3' }))

  assert.equal(result.valid, false)
  assert.ok(result.issues.some(issue => issue.code === 'LOOP_POLICY_INVALID'))
})

test('rejects a numeric loop id instead of coercing it to text', () => {
  const result = analyzeWorkflowGraph(nodes, connections({ id: 3, maxTraversals: 3 }))

  assert.equal(result.valid, false)
  assert.ok(result.issues.some(issue => issue.code === 'LOOP_POLICY_INVALID'))
})

test('rejects loop policy on a non-node-to-node connection', () => {
  const result = analyzeWorkflowGraph(nodes, [
    {
      connectionType: 'NODE_TO_DEVICE',
      source: { nodeName: 'body' },
      target: { deviceModelId: 42 },
      loop: { id: 'retry', maxTraversals: 1 },
    },
  ])

  assert.equal(result.valid, false)
  assert.ok(result.issues.some(issue => issue.code === 'LOOP_EDGE_TYPE_INVALID'))
})
