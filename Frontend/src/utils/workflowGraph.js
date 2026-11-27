/** Frontend mirror of backend workflow reachability and legacy loop checks. */
export function analyzeWorkflowGraph(nodes = [], connections = []) {
  const names = nodes.map(node => node.name).filter(Boolean)
  const nodeSet = new Set(names)
  const edges = connections.map((connection, index) => ({
    id: connection.id || `edge-${index}`,
    source: connection.source?.nodeName,
    target: connection.target?.nodeName,
    loop: connection.loop,
    index,
  })).filter(edge => nodeSet.has(edge.source) && nodeSet.has(edge.target))
  const issues = []
  const add = (code, edge, message) => issues.push({ code, edgeIndex: edge?.index, message })
  if (nodeSet.size !== names.length) issues.push({ code: 'NODE_NAME_DUPLICATE', message: '工作流节点名称重复。' })
  connections.forEach((connection, index) => {
    if (Object.hasOwn(connection || {}, 'loop') && connection.connectionType !== 'NODE_TO_NODE') {
      issues.push({
        code: 'LOOP_EDGE_TYPE_INVALID',
        edgeIndex: index,
        message: '循环策略只能声明在 NODE_TO_NODE 执行连接上。',
      })
    }
  })
  const edgeIds = new Set()
  for (const edge of edges) {
    if (edgeIds.has(edge.id)) add('EDGE_ID_DUPLICATE', edge, '执行连接标识重复。')
    edgeIds.add(edge.id)
  }
  const loops = new Map()
  const feedback = new Set()

  for (const edge of edges) {
    if (!edge.loop) continue
    const id = typeof edge.loop.id === 'string' ? edge.loop.id.trim() : ''
    const limit = edge.loop.maxTraversals
    if (!id || !Number.isInteger(limit) || limit < 1) {
      add('LOOP_POLICY_INVALID', edge, '循环标识不能为空，最大返回次数必须是正整数。')
      continue
    }
    const policy = loops.get(id) || { id, limit, edges: [], header: edge.target }
    if (policy.limit !== limit) add('LOOP_LIMIT_MISMATCH', edge, `循环 ${id} 的最大返回次数配置不一致。`)
    if (policy.header !== edge.target) add('LOOP_HEADER_MISMATCH', edge, `循环 ${id} 的所有返回边必须指向同一个入口节点。`)
    policy.edges.push(edge)
    loops.set(id, policy)
    feedback.add(edge.id)
  }

  const outgoing = new Map([...nodeSet].map(name => [name, []]))
  const incoming = new Map([...nodeSet].map(name => [name, []]))
  edges.forEach(edge => {
    outgoing.get(edge.source).push(edge)
    incoming.get(edge.target).push(edge)
  })
  const start = nodes.find(node => node.functionType === 'START')?.name
  const end = nodes.find(node => node.functionType === 'END')?.name
  if (start && end) {
    const reachable = graphReachable(start, outgoing, () => true)
    const reverseOutgoing = new Map([...nodeSet].map(name => [name, incoming.get(name).map(edge => ({ ...edge, target: edge.source }))]))
    const canReachEnd = graphReachable(end, reverseOutgoing, () => true)
    for (const name of nodeSet) {
      if (!reachable.has(name)) issues.push({ code: 'NODE_UNREACHABLE', message: `节点 ${name} 无法从 START 到达。` })
      if (!canReachEnd.has(name)) issues.push({ code: 'NODE_CANNOT_REACH_END', message: `节点 ${name} 没有可到达 END 的路径。` })
    }
  }
  const components = stronglyConnectedComponents([...nodeSet], outgoing)
  const covered = new Set()

  for (const component of components) {
    const members = new Set(component)
    const internal = edges.filter(edge => members.has(edge.source) && members.has(edge.target))
    const cyclic = component.length > 1 || internal.some(edge => edge.source === edge.target)
    if (!cyclic) continue
    const declarations = new Set(internal.filter(edge => feedback.has(edge.id)).map(edge => edge.loop.id))
    // Ordinary execution connections may form cycles; node triggers control re-entry.
    if (declarations.size === 0) continue
    if (declarations.size !== 1) {
      add('UNDECLARED_CYCLE', internal[0], '每个循环必须由唯一一个显式循环策略声明。')
      continue
    }
    const [loopId] = declarations
    const policy = loops.get(loopId)
    if (!policy) continue
    covered.add(loopId)
    if (internal.some(edge => feedback.has(edge.id) && edge.loop.id !== loopId)) {
      add('UNSUPPORTED_LOOP_SHAPE', internal.find(edge => feedback.has(edge.id)), '第一版不支持嵌套或交叠循环。')
    }
    const entries = new Set()
    for (const name of component) {
      for (const edge of incoming.get(name) || []) {
        if (!members.has(edge.source) && !feedback.has(edge.id)) entries.add(name)
      }
    }
    if (entries.size > 1 || (entries.size === 1 && !entries.has(policy.header))) {
      add('LOOP_MULTIPLE_ENTRY', policy.edges[0], '循环只能有一个外部入口，且必须进入循环 header。')
    }
    const canReachHeader = graphReachable(policy.header, outgoing, edge => !feedback.has(edge.id))
    if (policy.edges.some(edge => !canReachHeader.has(edge.source))) {
      add('LOOP_FEEDBACK_NOT_REACHABLE', policy.edges[0], '循环 header 必须能沿非回边到达每条返回边的起点。')
    }
  }
  for (const policy of loops.values()) {
    if (!covered.has(policy.id)) add('LOOP_EDGE_NOT_CYCLIC', policy.edges[0], `循环 ${policy.id} 的返回边没有构成循环。`)
  }

  return { valid: issues.length === 0, issues, components }
}

function graphReachable(start, outgoing, includeEdge) {
  const visited = new Set()
  const queue = [start]
  while (queue.length) {
    const current = queue.shift()
    if (visited.has(current)) continue
    visited.add(current)
    for (const edge of outgoing.get(current) || []) {
      if (includeEdge(edge)) queue.push(edge.target)
    }
  }
  return visited
}

function stronglyConnectedComponents(nodes, outgoing) {
  let nextIndex = 0
  const indices = new Map()
  const low = new Map()
  const stack = []
  const onStack = new Set()
  const components = []
  const connect = node => {
    indices.set(node, nextIndex)
    low.set(node, nextIndex++)
    stack.push(node)
    onStack.add(node)
    for (const edge of outgoing.get(node) || []) {
      const target = edge.target
      if (!indices.has(target)) {
        connect(target)
        low.set(node, Math.min(low.get(node), low.get(target)))
      } else if (onStack.has(target)) low.set(node, Math.min(low.get(node), indices.get(target)))
    }
    if (low.get(node) === indices.get(node)) {
      const component = []
      let member
      do {
        member = stack.pop()
        onStack.delete(member)
        component.push(member)
      } while (member !== node)
      components.push(component)
    }
  }
  for (const node of nodes) if (!indices.has(node)) connect(node)
  return components
}
