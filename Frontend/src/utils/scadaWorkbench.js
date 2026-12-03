export const SCADA_STORAGE_KEY = 'smartlab.scada.screens.v1'

export const SCADA_PALETTE_GROUPS = [
  {
    key: 'control',
    label: '控制',
    items: [
      { type: 'control-panel', label: '参数控制板' },
      { type: 'action-btn', label: '控制按钮' },
      { type: 'circle-btn', label: '圆形启停' },
    ],
  },
  {
    key: 'monitor',
    label: '监控',
    items: [
      { type: 'digital-readout', label: '数显表' },
      { type: 'bar-gauge', label: '进度 / 液位' },
      { type: 'multi-monitor', label: '多参数看板' },
      { type: 'status-lamp', label: '状态指示灯' },
    ],
  },
  {
    key: 'process',
    label: '工艺',
    items: [
      { type: 'container', label: '工艺分区' },
      { type: 'pipe-h', label: '水平管路' },
      { type: 'pipe-v', label: '垂直管路' },
      { type: 'label', label: '文本标签' },
    ],
  },
]

export const SCADA_SHAPES = SCADA_PALETTE_GROUPS.flatMap(g => g.items)

export function snapToGrid(value, gridSize = 8, enabled = true) {
  const num = Number(value) || 0
  if (!enabled || gridSize <= 1) return Math.round(num)
  return Math.round(num / gridSize) * gridSize
}

export function displayNameOf(item, fallbackKey = '') {
  if (!item) return fallbackKey
  return String(item.displayName || item.label || item.name || item.attributeName || item.paramName || item.capabilityName || fallbackKey)
}

export function createScadaWidget(type, x = 80, y = 80) {
  const id = `w_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 6)}`
  const base = {
    id,
    type,
    x: snapToGrid(x),
    y: snapToGrid(y),
    w: 160,
    h: 72,
    label: '',
    accentColor: '#2563eb',
    fill: '',
    stroke: '',
    textColor: '',
    fontSize: 13,
    bindingType: 'none', // 'none' | 'attribute' | 'attributes' | 'capability' | 'status'
    deviceInstanceId: null,
    attributeName: '',
    attributeNames: [],
    unit: '',
    decimals: null,
    minValue: 0,
    maxValue: 100,
    warnHigh: null,
    alarmHigh: null,
    capabilityName: '',
    capabilityParameters: {},
    confirmBeforeRun: false,
    promptParamsOnRun: false,
  }

  switch (type) {
    case 'control-panel':
      return { ...base, w: 340, h: 280, label: '设备控制', bindingType: 'capability', accentColor: '#2563eb' }
    case 'action-btn':
      return { ...base, w: 128, h: 42, label: '启动', bindingType: 'capability', accentColor: '#2563eb', fontSize: 13 }
    case 'circle-btn':
      return { ...base, w: 80, h: 80, label: '启动', bindingType: 'capability', accentColor: '#16a34a', fontSize: 13 }
    case 'digital-readout':
      return { ...base, w: 164, h: 72, label: '实时数值', bindingType: 'attribute', fontSize: 22 }
    case 'bar-gauge':
      return { ...base, w: 184, h: 72, label: '液位 / 进度', bindingType: 'attribute', minValue: 0, maxValue: 100, accentColor: '#2563eb' }
    case 'multi-monitor':
      return { ...base, w: 260, h: 200, label: '参数监控', bindingType: 'attributes' }
    case 'status-lamp':
      return { ...base, w: 128, h: 40, label: '设备状态', bindingType: 'status', fontSize: 12 }
    case 'container':
      return { ...base, w: 360, h: 240, label: '工艺工位', bindingType: 'none', fontSize: 12 }
    case 'pipe-h':
      return { ...base, w: 160, h: 16, label: '', bindingType: 'none', accentColor: '#64748b' }
    case 'pipe-v':
      return { ...base, w: 16, h: 140, label: '', bindingType: 'none', accentColor: '#64748b' }
    case 'label':
      return { ...base, w: 120, h: 30, label: '工位标题', bindingType: 'none', fontSize: 14 }
    default:
      return base
  }
}

/** Migrate legacy prototype widget types cleanly so existing localStorage screens keep working. */
export function normalizeScadaWidget(widget) {
  if (!widget || typeof widget !== 'object') return createScadaWidget('digital-readout')
  const typeMap = {
    rect: widget.bindingType === 'capability' ? 'action-btn' : (widget.bindingType === 'attribute' ? 'digital-readout' : 'container'),
    circle: 'circle-btn',
    pill: 'action-btn',
    gauge: 'digital-readout',
    indicator: 'status-lamp',
    text: 'label',
    line: Number(widget.h) > Number(widget.w) ? 'pipe-v' : 'pipe-h',
  }
  const normalizedType = typeMap[widget.type] || widget.type
  return {
    ...createScadaWidget(normalizedType, widget.x, widget.y),
    ...widget,
    type: normalizedType,
    attributeNames: Array.isArray(widget.attributeNames) ? widget.attributeNames : [],
    capabilityParameters: widget.capabilityParameters && typeof widget.capabilityParameters === 'object'
      ? { ...widget.capabilityParameters }
      : {},
  }
}

export function createDefaultScreen(name = '主控组态画面') {
  return {
    id: `scr_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 6)}`,
    dbId: null,
    name,
    theme: 'light', // 'light' | 'dark'
    width: 1280,
    height: 720,
    backgroundImage: '',
    widgets: [],
    updatedAt: Date.now(),
  }
}

export function isScadaSceneRecord(sceneMain) {
  if (!sceneMain || typeof sceneMain.description !== 'string') return false
  const trimmed = sceneMain.description.trim()
  if (!trimmed.startsWith('{')) return false
  try {
    const parsed = JSON.parse(trimmed)
    return parsed && parsed.__scada__ === true
  } catch {
    return false
  }
}

export function sceneMainToScadaScreen(sceneMain) {
  const base = createDefaultScreen(sceneMain?.sceneName || '主控组态画面')
  let parsed = {}
  try {
    parsed = JSON.parse(sceneMain?.description || '{}')
  } catch {
    parsed = {}
  }
  return {
    ...base,
    id: sceneMain?.id != null ? `db_${sceneMain.id}` : base.id,
    dbId: sceneMain?.id != null ? Number(sceneMain.id) : null,
    name: sceneMain?.sceneName || base.name,
    theme: parsed.theme === 'dark' ? 'dark' : 'light',
    width: Number(parsed.width) || 1280,
    height: Number(parsed.height) || 720,
    backgroundImage: sceneMain?.scenePicture || parsed.backgroundImage || '',
    widgets: Array.isArray(parsed.widgets) ? parsed.widgets.map(normalizeScadaWidget) : [],
    updatedAt: sceneMain?.updateTime ? Date.parse(sceneMain.updateTime) || Date.now() : Date.now(),
  }
}

export function scadaScreenToScenePayload(screen) {
  const payloadJson = JSON.stringify({
    __scada__: true,
    version: 1,
    theme: screen?.theme === 'dark' ? 'dark' : 'light',
    width: Number(screen?.width) || 1280,
    height: Number(screen?.height) || 720,
    widgets: Array.isArray(screen?.widgets) ? screen.widgets : [],
  })
  const seenInstances = new Set()
  const details = []
  for (const w of Array.isArray(screen?.widgets) ? screen.widgets : []) {
    const instId = Number(w?.deviceInstanceId)
    if (!Number.isInteger(instId) || instId <= 0 || seenInstances.has(instId)) continue
    seenInstances.add(instId)
    details.push({
      deviceInstanceId: instId,
      posX: Number(w.x) || 0,
      posY: Number(w.y) || 0,
      posZ: 0,
    })
  }
  return {
    scene: {
      id: screen?.dbId != null ? Number(screen.dbId) : null,
      sceneName: String(screen?.name || '主控组态画面').trim() || '主控组态画面',
      scenePicture: String(screen?.backgroundImage || ''),
      description: payloadJson,
    },
    details,
  }
}

export function generateDeviceStationWidgets(instance, model, originX = 48, originY = 48, capabilities = []) {
  const instId = Number(instance?.id ?? instance?.instanceId)
  const instName = instance?.instanceName || instance?.deviceName || `设备 #${instId}`
  const attrs = Array.isArray(model?.attributes || model?.capabilitySpec?.attributes)
    ? (model?.attributes || model?.capabilitySpec?.attributes)
    : []
  const attrKeys = attrs.map(a => String(a?.name || a?.attributeName || '')).filter(Boolean)
  const caps = Array.isArray(capabilities) ? capabilities : []
  const firstCap = caps[0] || null

  const x = snapToGrid(originX)
  const y = snapToGrid(originY)
  const hasAttrs = attrKeys.length > 0
  const hasCap = Boolean(firstCap)
  const panelWidth = hasAttrs && hasCap ? 640 : 368
  const panelHeight = hasCap ? 336 : (hasAttrs ? 264 : 112)

  const result = []
  const container = createScadaWidget('container', x, y)
  container.w = panelWidth
  container.h = panelHeight
  container.label = instName
  result.push(container)

  const lamp = createScadaWidget('status-lamp', x + 16, y + 32)
  lamp.w = 152
  lamp.h = 36
  lamp.label = instName
  lamp.deviceInstanceId = instId
  result.push(lamp)

  let nextX = x + 16
  if (hasAttrs) {
    const monitor = createScadaWidget('multi-monitor', nextX, y + 80)
    monitor.w = hasCap ? 264 : 336
    monitor.h = panelHeight - 96
    monitor.label = `${instName} · 实时参数`
    monitor.deviceInstanceId = instId
    monitor.attributeNames = attrKeys
    result.push(monitor)
    nextX += monitor.w + 16
  }

  if (hasCap) {
    const ctrl = createScadaWidget('control-panel', nextX, y + 32)
    ctrl.w = hasAttrs ? 328 : 336
    ctrl.h = panelHeight - 48
    ctrl.label = displayNameOf(firstCap)
    ctrl.deviceInstanceId = instId
    ctrl.capabilityName = firstCap.capabilityName
    result.push(ctrl)
  }

  return result
}

export function formatScadaAttributeValue(rawValue, { unit = '', decimals = null } = {}) {
  if (rawValue === undefined || rawValue === null || rawValue === '') return '--'
  if (typeof rawValue === 'boolean') return rawValue ? 'ON' : 'OFF'
  if (typeof rawValue === 'number' || (typeof rawValue === 'string' && rawValue.trim() !== '' && !Number.isNaN(Number(rawValue)))) {
    const num = Number(rawValue)
    const formatted = decimals != null && Number.isInteger(Number(decimals)) && Number(decimals) >= 0
      ? num.toFixed(Number(decimals))
      : String(rawValue)
    return unit ? `${formatted} ${unit}` : formatted
  }
  if (typeof rawValue === 'object') {
    try {
      return JSON.stringify(rawValue)
    } catch {
      return '--'
    }
  }
  return unit ? `${rawValue} ${unit}` : String(rawValue)
}

export function computeBarPercent(rawValue, minValue = 0, maxValue = 100) {
  const num = Number(rawValue)
  const min = Number(minValue)
  const max = Number(maxValue)
  if (Number.isNaN(num) || Number.isNaN(min) || Number.isNaN(max) || max <= min) return 0
  return Math.max(0, Math.min(100, ((num - min) / (max - min)) * 100))
}

export function evaluateAlarmLevel(rawValue, { warnHigh = null, alarmHigh = null } = {}) {
  const num = Number(rawValue)
  if (rawValue === undefined || rawValue === null || rawValue === '' || Number.isNaN(num)) return 'normal'
  if (alarmHigh != null && alarmHigh !== '' && num >= Number(alarmHigh)) return 'alarm'
  if (warnHigh != null && warnHigh !== '' && num >= Number(warnHigh)) return 'warn'
  return 'normal'
}

export function resolveWidgetStatusTone(snapshot, instance) {
  const onlineStatus = String(snapshot?.onlineStatus || instance?.onlineStatus || '').toUpperCase()
  const isOnline = onlineStatus === 'ONLINE' || instance?.isOnline === true || instance?.online === true
  if (!isOnline) return { tone: 'offline', text: '离线' }

  const opState = snapshot?.currentOperationState
  if (opState && typeof opState === 'object') {
    const exceptions = Object.entries(opState)
      .filter(([region]) => /exception|error|alarm|fault/i.test(region))
      .flatMap(([, states]) => (Array.isArray(states) ? states : []))
      .filter(state => state && !/^(NORMAL|NONE|OK)$/i.test(String(state)))
    if (exceptions.length) return { tone: 'error', text: String(exceptions[0]) }
  }

  const cmdState = String(snapshot?.currentCommandState || 'IDLE').toUpperCase()
  if (cmdState && cmdState !== 'IDLE') return { tone: 'running', text: '运行中' }
  return { tone: 'online', text: '在线' }
}

export function buildScadaCapabilityPayload(capabilityName, paramValues = {}, paramDefs = [], signalName = 'MANUAL_EXECUTE_START') {
  const parameters = {}
  for (const def of Array.isArray(paramDefs) ? paramDefs : []) {
    const key = def.name || def.paramName
    if (!key) continue
    const raw = paramValues[key]
    if (def.required === false && (raw === undefined || raw === null || raw === '')) continue
    const type = String(def.dataType || '').toUpperCase()
    if (type === 'INTEGER' || type === 'INT' || type === 'LONG') {
      parameters[key] = raw === '' || raw == null ? 0 : Number.parseInt(String(raw), 10)
    } else if (type === 'DOUBLE' || type === 'FLOAT' || type === 'NUMBER' || type === 'DECIMAL') {
      parameters[key] = raw === '' || raw == null ? 0 : Number(raw)
    } else {
      parameters[key] = raw
    }
  }
  return {
    capabilityName,
    signalName,
    parameters,
  }
}

export function loadScadaScreens(storage = globalThis.localStorage) {
  try {
    const raw = storage?.getItem(SCADA_STORAGE_KEY)
    if (!raw) return [createDefaultScreen()]
    const parsed = JSON.parse(raw)
    if (!Array.isArray(parsed) || !parsed.length) return [createDefaultScreen()]
    return parsed.map(scr => ({
      ...createDefaultScreen(scr?.name || '主控组态画面'),
      ...scr,
      theme: scr?.theme === 'dark' ? 'dark' : 'light',
      widgets: Array.isArray(scr?.widgets) ? scr.widgets.map(normalizeScadaWidget) : [],
    }))
  } catch {
    return [createDefaultScreen()]
  }
}

export function saveScadaScreens(screens, storage = globalThis.localStorage) {
  try {
    storage?.setItem(SCADA_STORAGE_KEY, JSON.stringify(screens))
    return true
  } catch {
    return false
  }
}
