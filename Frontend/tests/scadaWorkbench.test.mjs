import test from 'node:test'
import assert from 'node:assert/strict'
import {
  SCADA_PALETTE_GROUPS,
  buildScadaCapabilityPayload,
  computeBarPercent,
  createDefaultScreen,
  createScadaWidget,
  displayNameOf,
  evaluateAlarmLevel,
  formatScadaAttributeValue,
  generateDeviceStationWidgets,
  isScadaSceneRecord,
  loadScadaScreens,
  normalizeScadaWidget,
  resolveWidgetStatusTone,
  saveScadaScreens,
  scadaScreenToScenePayload,
  sceneMainToScadaScreen,
  snapToGrid,
} from '../src/utils/scadaWorkbench.js'

test('snaps widget coordinates to grid when enabled', () => {
  assert.equal(snapToGrid(13, 8, true), 16)
  assert.equal(snapToGrid(11, 8, true), 8)
  assert.equal(snapToGrid(13.4, 8, false), 13)
})

test('exposes industrial palette groups and creates default industrial widgets', () => {
  assert.deepEqual(SCADA_PALETTE_GROUPS.map(g => g.key), ['control', 'monitor', 'process'])

  const panel = createScadaWidget('control-panel', 42, 61)
  assert.equal(panel.type, 'control-panel')
  assert.equal(panel.bindingType, 'capability')
  assert.equal(panel.x, 40)
  assert.equal(panel.y, 64)

  const circle = createScadaWidget('circle-btn', 16, 16)
  assert.equal(circle.type, 'circle-btn')
  assert.equal(circle.label, '启动')
  assert.equal(circle.bindingType, 'capability')

  const monitor = createScadaWidget('multi-monitor', 16, 16)
  assert.equal(monitor.bindingType, 'attributes')
})

test('prefers displayName over raw identifier keys', () => {
  assert.equal(displayNameOf({ name: 'temp1', displayName: '目标温度1' }), '目标温度1')
  assert.equal(displayNameOf({ attributeName: 'current_temp', displayName: '当前温度' }), '当前温度')
  assert.equal(displayNameOf({ capabilityName: 'HEAT', displayName: '十段加热' }), '十段加热')
  assert.equal(displayNameOf({ name: 'fallback_only' }), 'fallback_only')
})

test('formats live device attributes and computes bar percent and alarm levels', () => {
  assert.equal(formatScadaAttributeValue(37.456, { unit: '℃', decimals: 1 }), '37.5 ℃')
  assert.equal(formatScadaAttributeValue(true), 'ON')
  assert.equal(formatScadaAttributeValue(null), '--')

  assert.equal(computeBarPercent(50, 0, 100), 50)
  assert.equal(computeBarPercent(150, 0, 100), 100)
  assert.equal(computeBarPercent(-10, 0, 100), 0)

  assert.equal(evaluateAlarmLevel(70, { warnHigh: 80, alarmHigh: 95 }), 'normal')
  assert.equal(evaluateAlarmLevel(85, { warnHigh: 80, alarmHigh: 95 }), 'warn')
  assert.equal(evaluateAlarmLevel(96, { warnHigh: 80, alarmHigh: 95 }), 'alarm')
})

test('resolves device status tone from snapshot and instance', () => {
  assert.deepEqual(resolveWidgetStatusTone(null, { onlineStatus: 'OFFLINE' }), { tone: 'offline', text: '离线' })
  assert.deepEqual(resolveWidgetStatusTone({ onlineStatus: 'ONLINE', currentCommandState: 'IDLE' }, {}), { tone: 'online', text: '在线' })
  assert.deepEqual(resolveWidgetStatusTone({ onlineStatus: 'ONLINE', currentCommandState: 'EXECUTING' }, {}), { tone: 'running', text: '运行中' })
  assert.deepEqual(resolveWidgetStatusTone({ onlineStatus: 'ONLINE', currentOperationState: { exception: ['OVER_TEMP'] } }, {}), { tone: 'error', text: 'OVER_TEMP' })
})

test('migrates legacy prototype widget types seamlessly on load', () => {
  assert.equal(normalizeScadaWidget({ type: 'circle', label: '启动' }).type, 'circle-btn')
  assert.equal(normalizeScadaWidget({ type: 'gauge', label: '温度' }).type, 'digital-readout')
  assert.equal(normalizeScadaWidget({ type: 'indicator', label: '状态' }).type, 'status-lamp')
  assert.equal(normalizeScadaWidget({ type: 'line', w: 120, h: 16 }).type, 'pipe-h')
  assert.equal(normalizeScadaWidget({ type: 'line', w: 16, h: 120 }).type, 'pipe-v')
})

test('builds manual control capability payload with typed parameters', () => {
  const payload = buildScadaCapabilityPayload(
    'HEAT',
    { temp1: '85.5', time1: '30', note: '' },
    [
      { name: 'temp1', dataType: 'DOUBLE', required: true },
      { name: 'time1', dataType: 'INTEGER', required: true },
      { name: 'note', dataType: 'STRING', required: false },
    ]
  )
  assert.deepEqual(payload, {
    capabilityName: 'HEAT',
    signalName: 'MANUAL_EXECUTE_START',
    parameters: { temp1: 85.5, time1: 30 },
  })
})

test('persists and restores SCADA screens from storage', () => {
  const store = new Map()
  const storage = {
    getItem: key => store.get(key) ?? null,
    setItem: (key, val) => store.set(key, val),
  }
  const initial = loadScadaScreens(storage)
  assert.equal(initial.length, 1)
  const custom = createDefaultScreen('反应釜中控')
  custom.theme = 'dark'
  custom.widgets.push(createScadaWidget('control-panel', 24, 32))
  assert.equal(saveScadaScreens([custom], storage), true)
  const reloaded = loadScadaScreens(storage)
  assert.equal(reloaded.length, 1)
  assert.equal(reloaded[0].name, '反应釜中控')
  assert.equal(reloaded[0].theme, 'dark')
  assert.equal(reloaded[0].widgets[0].type, 'control-panel')
})

test('serializes and restores SCADA screen via SCENE_MAIN + SCENE_DETAIL payload', () => {
  const screen = createDefaultScreen('反应釜中控')
  screen.dbId = 12
  screen.theme = 'dark'
  screen.backgroundImage = 'https://example.com/bg.png'
  const w = createScadaWidget('digital-readout', 100, 120)
  w.deviceInstanceId = 55
  w.attributeName = 'temp1'
  screen.widgets.push(w)

  const payload = scadaScreenToScenePayload(screen)
  assert.equal(payload.scene.id, 12)
  assert.equal(payload.scene.sceneName, '反应釜中控')
  assert.equal(payload.scene.scenePicture, 'https://example.com/bg.png')
  assert.equal(isScadaSceneRecord(payload.scene), true)
  assert.equal(isScadaSceneRecord({ description: '普通场景描述' }), false)
  assert.deepEqual(payload.details, [{ deviceInstanceId: 55, posX: 104, posY: 120, posZ: 0 }])

  const restored = sceneMainToScadaScreen(payload.scene)
  assert.equal(restored.dbId, 12)
  assert.equal(restored.name, '反应釜中控')
  assert.equal(restored.theme, 'dark')
  assert.equal(restored.widgets.length, 1)
  assert.equal(restored.widgets[0].deviceInstanceId, 55)
})

test('generates a complete industrial station cluster for a device instance', () => {
  const widgets = generateDeviceStationWidgets(
    { id: 55, instanceName: '加热套#1' },
    { attributes: [{ name: 'temp1', displayName: '当前温度' }] },
    40,
    40,
    [{ capabilityName: 'HEAT', displayName: '十段加热' }]
  )
  assert.deepEqual(widgets.map(w => w.type), ['container', 'status-lamp', 'multi-monitor', 'control-panel'])
  assert.equal(widgets[2].deviceInstanceId, 55)
  assert.deepEqual(widgets[2].attributeNames, ['temp1'])
  assert.equal(widgets[3].capabilityName, 'HEAT')
  assert.equal(widgets[3].label, '十段加热')
})
