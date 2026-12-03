<template>
  <div class="scada-workbench" :class="[`theme-${activeScreen.theme || 'light'}`, { 'is-run-mode': mode === 'run' }]">
    <!-- 顶部工业控制栏 -->
    <header class="scada-topbar">
      <div class="topbar-left">
        <button class="btn-eng" type="button" @click="goHome">返回</button>
        <span class="topbar-sep"></span>
        <el-select v-model="activeScreenId" size="small" class="screen-select" @change="selectedWidgetId = ''">
          <el-option v-for="scr in screens" :key="scr.id" :label="scr.name" :value="scr.id" />
        </el-select>
        <template v-if="mode === 'edit'">
          <button class="btn-eng" type="button" @click="createScreen">新建</button>
          <button class="btn-eng" type="button" @click="renameActiveScreen">重命名</button>
          <button v-if="screens.length > 1" class="btn-eng danger" type="button" @click="deleteActiveScreen">删除</button>
        </template>
      </div>

      <div class="topbar-center">
        <div class="mode-switch" role="tablist">
          <button type="button" class="mode-btn" :class="{ active: mode === 'run' }" @click="switchMode('run')">运行</button>
          <button type="button" class="mode-btn" :class="{ active: mode === 'edit' }" @click="switchMode('edit')">编辑</button>
        </div>
      </div>

      <div class="topbar-right">
        <div class="zoom-group">
          <button class="btn-eng xs" type="button" @click="adjustZoom(-0.1)">-</button>
          <button class="btn-eng xs zoom-label" type="button" @click="zoom = 1">{{ Math.round(zoom * 100) }}%</button>
          <button class="btn-eng xs" type="button" @click="adjustZoom(0.1)">+</button>
        </div>
        <button class="btn-eng" type="button" @click="toggleTheme">
          {{ activeScreen.theme === 'dark' ? '浅色盘面' : '深色盘面' }}
        </button>
        <template v-if="mode === 'edit'">
          <label class="grid-toggle">
            <input v-model="showGrid" type="checkbox" />
            <span>网格</span>
          </label>
          <button class="btn-eng" type="button" :disabled="!undoStack.length" title="撤销 (Ctrl+Z)" @click="undo">撤销</button>
          <button class="btn-eng" type="button" @click="exportScreenJson">导出</button>
          <button class="btn-eng" type="button" @click="triggerImportJson">导入</button>
          <input ref="importInputRef" type="file" accept=".json,application/json" class="hidden-file-input" @change="handleImportJson" />
          <button class="btn-eng primary" type="button" :disabled="saving" @click="saveActiveScreenToDb(true)">
            {{ saving ? '保存中...' : (dirty ? '保存 *' : '保存') }}
          </button>
        </template>
        <span v-else class="live-indicator">
          <i class="live-dot"></i>
          在线 {{ runtimeStats.online }}/{{ boundInstanceIds.length }}
          <template v-if="runtimeStats.running"> · 运行 {{ runtimeStats.running }}</template>
          <template v-if="runtimeStats.error"> · 告警 {{ runtimeStats.error }}</template>
        </span>
      </div>
    </header>

    <!-- 主工作区 -->
    <div class="scada-body">
      <!-- 左侧紧凑工业图元库（仅编辑模式） -->
      <aside v-if="mode === 'edit'" class="scada-palette">
        <div class="quick-station-box">
          <div class="palette-group-title">一键生成工位</div>
          <el-select v-model="quickStationDeviceId" size="small" filterable clearable placeholder="选择设备实例">
            <el-option v-for="inst in deviceInstances" :key="inst.id" :label="instanceOptionLabel(inst)" :value="Number(inst.id)" />
          </el-select>
          <button class="btn-eng primary full-btn" type="button" :disabled="!quickStationDeviceId" @click="addDeviceStation">生成设备工位</button>
        </div>

        <div v-for="group in SCADA_PALETTE_GROUPS" :key="group.key" class="palette-group">
          <div class="palette-group-title">{{ group.label }}</div>
          <div class="palette-grid">
            <div
              v-for="item in group.items"
              :key="item.type"
              class="palette-tile"
              draggable="true"
              @dragstart="onPaletteDragStart($event, item.type)"
              @click="addWidgetToCenter(item.type)"
            >
              <span class="tile-icon" v-html="TILE_ICONS[item.type]"></span>
              <span class="tile-label">{{ item.label }}</span>
            </div>
          </div>
        </div>
      </aside>

      <!-- 中央工业组态画布 -->
      <main class="scada-canvas-wrap" @click="onCanvasBackdropClick">
        <div
          class="scada-canvas-scaler"
          :style="{ width: `${activeScreen.width * zoom}px`, height: `${activeScreen.height * zoom}px` }"
        >
        <div
          ref="canvasRef"
          class="scada-canvas"
          :class="{ 'with-grid': mode === 'edit' && showGrid }"
          :style="{
            width: `${activeScreen.width}px`,
            height: `${activeScreen.height}px`,
            transform: `scale(${zoom})`,
            transformOrigin: 'top left',
          }"
          @dragover.prevent
          @drop="onCanvasDrop"
        >
          <img
            v-if="activeScreen.backgroundImage"
            :src="activeScreen.backgroundImage"
            class="canvas-bg-img"
            alt=""
          />
          <div
            v-for="widget in activeScreen.widgets"
            :key="widget.id"
            class="scada-widget"
            :class="[
              `wtype-${widget.type}`,
              {
                selected: mode === 'edit' && selectedWidgetId === widget.id,
                'is-clickable': mode === 'run' && (widget.type === 'action-btn' || widget.type === 'circle-btn') && widget.deviceInstanceId && widget.capabilityName,
                'is-executing': Boolean(executingWidgets[widget.id]),
              }
            ]"
            :style="widgetBoxStyle(widget)"
            @pointerdown="onWidgetPointerDown($event, widget)"
            @click.stop="onWidgetClick(widget)"
          >
            <!-- 1. 参数控制面板（直接展示全部执行参数，如10段加热） -->
            <template v-if="widget.type === 'control-panel'">
              <div class="hmi-panel">
                <div class="hmi-panel-head">
                  <div class="hmi-panel-title">
                    <i v-if="widget.deviceInstanceId" class="status-dot-sm" :class="`tone-${widgetStatus(widget).tone}`"></i>
                    <strong>{{ widget.label || capabilityDisplayName(widget) || '参数控制' }}</strong>
                  </div>
                  <span class="hmi-panel-dev">{{ instanceDisplayName(widget.deviceInstanceId) || '未绑定设备' }}</span>
                </div>
                <div class="hmi-panel-params" @pointerdown.stop>
                  <template v-if="widgetCapabilityParams(widget).length">
                    <div
                      v-for="param in widgetCapabilityParams(widget)"
                      :key="paramKeyOf(param)"
                      class="hmi-param-cell"
                    >
                      <label :title="displayNameOf(param)">{{ displayNameOf(param) }}</label>
                      <div class="hmi-param-input-wrap">
                        <input
                          v-if="isNumericParam(param)"
                          type="number"
                          class="hmi-input"
                          :value="widget.capabilityParameters?.[paramKeyOf(param)] ?? ''"
                          :step="isIntegerParam(param) ? '1' : 'any'"
                          :placeholder="param.required === false ? '可选' : ''"
                          @input="setWidgetParam(widget, paramKeyOf(param), ($event.target as HTMLInputElement).value, param)"
                        />
                        <select
                          v-else-if="isBooleanParam(param)"
                          class="hmi-input"
                          :value="String(widget.capabilityParameters?.[paramKeyOf(param)] ?? 'false')"
                          @change="setWidgetParam(widget, paramKeyOf(param), ($event.target as HTMLSelectElement).value === 'true', param)"
                        >
                          <option value="true">开启</option>
                          <option value="false">关闭</option>
                        </select>
                        <input
                          v-else
                          type="text"
                          class="hmi-input"
                          :value="widget.capabilityParameters?.[paramKeyOf(param)] ?? ''"
                          :placeholder="param.required === false ? '可选' : ''"
                          @input="setWidgetParam(widget, paramKeyOf(param), ($event.target as HTMLInputElement).value, param)"
                        />
                        <span v-if="param.unit" class="hmi-unit">{{ param.unit }}</span>
                      </div>
                    </div>
                  </template>
                  <div v-else class="hmi-empty-cell">
                    {{ widget.capabilityName ? '无外部参数' : '请选择设备与功能' }}
                  </div>
                </div>
                <div class="hmi-panel-foot" @pointerdown.stop>
                  <span class="hmi-cmd-state" :class="`tone-${widgetStatus(widget).tone}`">
                    {{ widget.deviceInstanceId ? widgetStatus(widget).text : '未连接' }}
                  </span>
                  <div class="hmi-foot-btns">
                    <button
                      v-if="mode === 'run' && canAbortWidget(widget)"
                      type="button"
                      class="hmi-exec-btn abort"
                      :disabled="Boolean(executingWidgets[widget.id])"
                      @click.stop="abortWidgetCapability(widget)"
                    >中止</button>
                    <button
                      type="button"
                      class="hmi-exec-btn"
                      :style="{ backgroundColor: widget.accentColor || '#2563eb' }"
                      :disabled="mode !== 'run' || Boolean(executingWidgets[widget.id]) || !widget.deviceInstanceId || !widget.capabilityName"
                      @click.stop="executeWidgetCapability(widget)"
                    >{{ executingWidgets[widget.id] ? '执行中' : '执行' }}</button>
                  </div>
                </div>
              </div>
            </template>

            <!-- 2. 工业控制按钮 -->
            <template v-else-if="widget.type === 'action-btn'">
              <div class="hmi-action-btn" :style="{ backgroundColor: widget.accentColor || '#2563eb', fontSize: `${widget.fontSize || 13}px` }">
                <i v-if="widget.deviceInstanceId" class="btn-state-dot" :class="`tone-${widgetStatus(widget).tone}`"></i>
                <span>{{ executingWidgets[widget.id] ? '执行中...' : (widget.label || capabilityDisplayName(widget) || '执行') }}</span>
              </div>
            </template>

            <!-- 3. 工业圆形启停按钮 -->
            <template v-else-if="widget.type === 'circle-btn'">
              <div class="hmi-circle-btn" :style="{ '--btn-accent': widget.accentColor || '#16a34a', fontSize: `${widget.fontSize || 13}px` }">
                <span>{{ executingWidgets[widget.id] ? '...' : (widget.label || '启动') }}</span>
              </div>
            </template>

            <!-- 4. 工业数显表 -->
            <template v-else-if="widget.type === 'digital-readout'">
              <div class="hmi-readout" :class="`alarm-${widgetAlarmLevel(widget)}`">
                <div class="readout-head">
                  <span class="readout-title">{{ widget.label || attributeDisplayName(widget, widget.attributeName) || '数值' }}</span>
                  <span v-if="widget.deviceInstanceId" class="readout-dev">{{ instanceDisplayName(widget.deviceInstanceId) }}</span>
                </div>
                <div class="readout-val" :style="{ fontSize: `${widget.fontSize || 22}px` }">
                  {{ widgetAttributeValue(widget, widget.attributeName, widget.unit, widget.decimals) }}
                </div>
              </div>
            </template>

            <!-- 5. 工业进度 / 液位条 -->
            <template v-else-if="widget.type === 'bar-gauge'">
              <div class="hmi-bar" :class="`alarm-${widgetAlarmLevel(widget)}`">
                <div class="bar-head">
                  <span class="bar-title">{{ widget.label || attributeDisplayName(widget, widget.attributeName) || '进度' }}</span>
                  <strong class="bar-val">{{ widgetAttributeValue(widget, widget.attributeName, widget.unit, widget.decimals) }}</strong>
                </div>
                <div class="bar-track">
                  <div
                    class="bar-fill"
                    :style="{
                      width: `${widgetBarPercent(widget)}%`,
                      backgroundColor: widgetAlarmLevel(widget) === 'alarm' ? '#dc2626' : (widgetAlarmLevel(widget) === 'warn' ? '#d97706' : (widget.accentColor || '#2563eb'))
                    }"
                  ></div>
                </div>
                <div class="bar-scale">
                  <span>{{ widget.minValue ?? 0 }}</span>
                  <span>{{ widget.maxValue ?? 100 }}</span>
                </div>
              </div>
            </template>

            <!-- 6. 多参数监控看板 -->
            <template v-else-if="widget.type === 'multi-monitor'">
              <div class="hmi-monitor">
                <div class="hmi-panel-head">
                  <div class="hmi-panel-title">
                    <i v-if="widget.deviceInstanceId" class="status-dot-sm" :class="`tone-${widgetStatus(widget).tone}`"></i>
                    <strong>{{ widget.label || instanceDisplayName(widget.deviceInstanceId) || '参数监控' }}</strong>
                  </div>
                  <span class="hmi-panel-dev">{{ widget.deviceInstanceId ? widgetStatus(widget).text : '未绑定' }}</span>
                </div>
                <div class="monitor-grid">
                  <template v-if="widgetMonitorRows(widget).length">
                    <div v-for="row in widgetMonitorRows(widget)" :key="row.name" class="monitor-row">
                      <span class="mon-name" :title="row.displayName">{{ row.displayName }}</span>
                      <strong class="mon-val">{{ row.value }}</strong>
                    </div>
                  </template>
                  <div v-else class="hmi-empty-cell">请选择设备与监控参数</div>
                </div>
              </div>
            </template>

            <!-- 7. 状态指示灯 -->
            <template v-else-if="widget.type === 'status-lamp'">
              <div class="hmi-lamp">
                <span class="lamp-bulb" :class="`tone-${widgetStatus(widget).tone}`"></span>
                <div class="lamp-meta">
                  <strong :style="{ fontSize: `${widget.fontSize || 12}px` }">{{ widget.label || instanceDisplayName(widget.deviceInstanceId) || '状态' }}</strong>
                  <span>{{ widget.deviceInstanceId ? widgetStatus(widget).text : '未绑定' }}</span>
                </div>
              </div>
            </template>

            <!-- 8. 工艺分区 -->
            <template v-else-if="widget.type === 'container'">
              <div class="hmi-container">
                <div class="container-head">{{ widget.label || '工艺分区' }}</div>
              </div>
            </template>

            <!-- 9. 水平 / 垂直管路 -->
            <template v-else-if="widget.type === 'pipe-h' || widget.type === 'pipe-v'">
              <div
                class="hmi-pipe"
                :class="[widget.type === 'pipe-v' ? 'vertical' : 'horizontal', { flowing: mode === 'run' && widget.deviceInstanceId && widgetStatus(widget).tone === 'running' }]"
                :style="{ '--pipe-color': widget.accentColor || '#64748b' }"
              ></div>
            </template>

            <!-- 10. 文本标签 -->
            <template v-else-if="widget.type === 'label'">
              <div class="hmi-text-label" :style="{ fontSize: `${widget.fontSize || 14}px`, color: widget.textColor || undefined }">
                {{ widget.label || '标签' }}
              </div>
            </template>

            <!-- 编辑态缩放手柄 -->
            <span
              v-if="mode === 'edit' && selectedWidgetId === widget.id"
              class="resize-handle"
              @pointerdown.stop="onResizePointerDown($event, widget)"
            ></span>
          </div>

          <div v-if="!activeScreen.widgets.length" class="canvas-empty-hint">
            <template v-if="mode === 'run'">
              <strong>当前画面暂无组件</strong>
              <button class="btn-eng primary" type="button" @click="switchMode('edit')">进入编辑模式</button>
            </template>
            <template v-else>
              <strong>拖拽左侧组件到画布，或左上角一键生成设备工位</strong>
            </template>
          </div>
        </div>
        </div>
      </main>

      <!-- 右侧极简属性面板（仅编辑模式） -->
      <aside v-if="mode === 'edit'" class="scada-inspector">
        <template v-if="selectedWidget">
          <div class="panel-head">
            <strong>属性配置</strong>
            <div class="head-actions">
              <button class="btn-link-sm" type="button" @click="duplicateSelected">复制</button>
              <button class="btn-link-sm danger" type="button" @click="deleteSelected">删除</button>
            </div>
          </div>

          <div class="inspector-scroll">
            <!-- 设备绑定（置顶，傻瓜式操作） -->
            <section v-if="selectedWidget.type !== 'container' && selectedWidget.type !== 'label'" class="insp-section">
              <div class="insp-section-title">设备绑定</div>
              <div class="insp-field">
                <label>设备实例</label>
                <el-select
                  v-model="selectedWidget.deviceInstanceId"
                  size="small"
                  filterable
                  clearable
                  placeholder="选择设备"
                  @change="onWidgetInstanceChange"
                >
                  <el-option
                    v-for="inst in deviceInstances"
                    :key="inst.id"
                    :label="instanceOptionLabel(inst)"
                    :value="Number(inst.id)"
                  />
                </el-select>
              </div>

              <!-- 单属性（数显表 / 进度条） -->
              <template v-if="(selectedWidget.type === 'digital-readout' || selectedWidget.type === 'bar-gauge') && selectedWidget.deviceInstanceId">
                <div class="insp-field">
                  <label>显示参数</label>
                  <el-select
                    v-model="selectedWidget.attributeName"
                    size="small"
                    filterable
                    clearable
                    placeholder="选择参数"
                    @change="onSingleAttributeChange"
                  >
                    <el-option
                      v-for="attr in selectedModelAttributes"
                      :key="attrKeyOf(attr)"
                      :label="displayNameOf(attr)"
                      :value="attrKeyOf(attr)"
                    />
                  </el-select>
                </div>
                <div class="insp-grid-2">
                  <div class="insp-field">
                    <label>单位</label>
                    <el-input v-model="selectedWidget.unit" size="small" placeholder="自动" />
                  </div>
                  <div class="insp-field">
                    <label>小数位</label>
                    <el-input-number v-model="selectedWidget.decimals" size="small" :min="0" :max="6" :controls="false" />
                  </div>
                </div>
                <div v-if="selectedWidget.type === 'bar-gauge'" class="insp-grid-2">
                  <div class="insp-field">
                    <label>量程下限</label>
                    <el-input-number v-model="selectedWidget.minValue" size="small" :controls="false" />
                  </div>
                  <div class="insp-field">
                    <label>量程上限</label>
                    <el-input-number v-model="selectedWidget.maxValue" size="small" :controls="false" />
                  </div>
                </div>
                <div class="insp-grid-2">
                  <div class="insp-field">
                    <label>预警上限</label>
                    <el-input-number v-model="selectedWidget.warnHigh" size="small" :controls="false" placeholder="无" />
                  </div>
                  <div class="insp-field">
                    <label>告警上限</label>
                    <el-input-number v-model="selectedWidget.alarmHigh" size="small" :controls="false" placeholder="无" />
                  </div>
                </div>
              </template>

              <!-- 多属性（多参数看板） -->
              <template v-if="selectedWidget.type === 'multi-monitor' && selectedWidget.deviceInstanceId">
                <div class="insp-field">
                  <div class="field-head-row">
                    <label>监控参数</label>
                    <button class="btn-link-sm" type="button" @click="selectAllAttributes">全选</button>
                  </div>
                  <el-select
                    v-model="selectedWidget.attributeNames"
                    size="small"
                    multiple
                    collapse-tags
                    collapse-tags-tooltip
                    filterable
                    placeholder="勾选要显示的参数"
                  >
                    <el-option
                      v-for="attr in selectedModelAttributes"
                      :key="attrKeyOf(attr)"
                      :label="displayNameOf(attr)"
                      :value="attrKeyOf(attr)"
                    />
                  </el-select>
                </div>
              </template>

              <!-- 设备能力（参数控制板 / 控制按钮 / 圆形启停） -->
              <template v-if="isCapabilityWidget(selectedWidget) && selectedWidget.deviceInstanceId">
                <div class="insp-field">
                  <label>绑定功能</label>
                  <el-select
                    v-model="selectedWidget.capabilityName"
                    size="small"
                    filterable
                    clearable
                    placeholder="选择功能"
                    @change="onWidgetCapabilityChange"
                  >
                    <el-option
                      v-for="cap in selectedModelCapabilities"
                      :key="cap.capabilityName"
                      :label="displayNameOf(cap)"
                      :value="cap.capabilityName"
                    />
                  </el-select>
                </div>

                <!-- 按钮类的预设参数（控制面板直接在画布上填写，按钮在侧栏预填或运行弹窗填写） -->
                <template v-if="selectedWidget.type !== 'control-panel' && selectedCapabilityParams.length">
                  <label class="check-row">
                    <input v-model="selectedWidget.promptParamsOnRun" type="checkbox" />
                    <span>点击时弹出参数确认框</span>
                  </label>
                  <div class="cap-params-box">
                    <div class="cap-params-head">默认执行参数（{{ selectedCapabilityParams.length }} 项）</div>
                    <div v-for="param in selectedCapabilityParams" :key="paramKeyOf(param)" class="insp-field">
                      <label>{{ displayNameOf(param) }}</label>
                      <WorkflowTypedValueInput
                        :model-value="selectedWidget.capabilityParameters?.[paramKeyOf(param)]"
                        :disabled="false"
                        :nullable="true"
                        :data-type="param.dataType || 'STRING'"
                        :options="param.allowedValues || param.enumValues || param.options || []"
                        @update:model-value="setWidgetParam(selectedWidget, paramKeyOf(param), $event, param)"
                      />
                    </div>
                  </div>
                </template>

                <label class="check-row">
                  <input v-model="selectedWidget.confirmBeforeRun" type="checkbox" />
                  <span>执行前二次确认</span>
                </label>
              </template>
            </section>

            <!-- 外观与位置 -->
            <section class="insp-section">
              <div class="insp-section-title">外观</div>
              <div class="insp-field">
                <label>标题</label>
                <el-input v-model="selectedWidget.label" size="small" />
              </div>
              <div class="insp-grid-2">
                <div class="insp-field">
                  <label>主题色</label>
                  <div class="color-swatches">
                    <button
                      v-for="c in ACCENT_PRESETS"
                      :key="c"
                      type="button"
                      class="swatch"
                      :class="{ active: selectedWidget.accentColor === c }"
                      :style="{ backgroundColor: c }"
                      @click="selectedWidget.accentColor = c"
                    ></button>
                    <input v-model="selectedWidget.accentColor" type="color" class="color-picker-mini" />
                  </div>
                </div>
                <div class="insp-field">
                  <label>字号</label>
                  <el-input-number v-model="selectedWidget.fontSize" size="small" :min="10" :max="40" :controls="false" />
                </div>
              </div>
              <div class="insp-grid-4">
                <div class="insp-field"><label>X</label><el-input-number v-model="selectedWidget.x" size="small" :controls="false" :min="0" /></div>
                <div class="insp-field"><label>Y</label><el-input-number v-model="selectedWidget.y" size="small" :controls="false" :min="0" /></div>
                <div class="insp-field"><label>W</label><el-input-number v-model="selectedWidget.w" size="small" :controls="false" :min="16" /></div>
                <div class="insp-field"><label>H</label><el-input-number v-model="selectedWidget.h" size="small" :controls="false" :min="12" /></div>
              </div>
              <div class="layer-btns">
                <button class="btn-eng xs" type="button" @click="moveLayer('top')">置顶</button>
                <button class="btn-eng xs" type="button" @click="moveLayer('bottom')">置底</button>
              </div>
            </section>
          </div>
        </template>

        <template v-else>
          <div class="panel-head"><strong>画布设置</strong></div>
          <div class="inspector-scroll">
            <section class="insp-section">
              <div class="insp-field">
                <label>画面名称</label>
                <el-input v-model="activeScreen.name" size="small" />
              </div>
              <div class="insp-grid-2">
                <div class="insp-field"><label>宽 (px)</label><el-input-number v-model="activeScreen.width" size="small" :min="800" :max="2400" :controls="false" /></div>
                <div class="insp-field"><label>高 (px)</label><el-input-number v-model="activeScreen.height" size="small" :min="480" :max="1600" :controls="false" /></div>
              </div>
              <div class="insp-field">
                <label>工艺底图</label>
                <el-input v-model="activeScreen.backgroundImage" size="small" placeholder="图片 URL 或上传本地图" clearable />
                <div class="layer-btns">
                  <button class="btn-eng xs" type="button" @click="triggerBgUpload">上传底图</button>
                  <button v-if="activeScreen.backgroundImage" class="btn-eng xs danger" type="button" @click="activeScreen.backgroundImage = ''">清除底图</button>
                </div>
                <input ref="bgInputRef" type="file" accept="image/*" class="hidden-file-input" @change="handleBgUpload" />
              </div>
              <button class="btn-eng danger" type="button" @click="clearCanvas">清空画布</button>
            </section>
          </div>
        </template>
      </aside>
    </div>

    <!-- 运行态按钮执行参数弹窗（勾选 promptParamsOnRun 时触发） -->
    <el-dialog v-model="runDialogVisible" :title="runDialogTitle" width="520px" append-to-body>
      <div v-if="runDialogWidget" class="run-dialog-grid">
        <div v-for="param in widgetCapabilityParams(runDialogWidget)" :key="paramKeyOf(param)" class="insp-field">
          <label>{{ displayNameOf(param) }}</label>
          <WorkflowTypedValueInput
            :model-value="runDialogWidget.capabilityParameters?.[paramKeyOf(param)]"
            :disabled="false"
            :nullable="true"
            :data-type="param.dataType || 'STRING'"
            :options="param.allowedValues || param.enumValues || param.options || []"
            @update:model-value="setWidgetParam(runDialogWidget, paramKeyOf(param), $event, param)"
          />
        </div>
      </div>
      <template #footer>
        <button class="btn-eng" type="button" @click="runDialogVisible = false">取消</button>
        <button class="btn-eng primary" type="button" @click="confirmRunDialog">开始执行</button>
      </template>
    </el-dialog>

    <!-- 底部极简状态条 -->
    <footer class="scada-statusbar">
      <span>{{ statusMessage }}</span>
      <span>组件 {{ activeScreen.widgets.length }} · 设备 {{ boundInstanceIds.length }}</span>
    </footer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import axios from 'axios'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useDeviceSnapshotStore } from '../../stores/deviceSnapshotStore'
import { controlInstance } from '../device/components/deviceInstance/deviceInstanceApi'
import { normalizeManualControlCapabilities } from '../../utils/manualControlCapabilities.js'
import WorkflowTypedValueInput from '../task/WorkflowDesigner/components/inspector/WorkflowTypedValueInput.vue'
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
  resolveWidgetStatusTone,
  saveScadaScreens,
  scadaScreenToScenePayload,
  sceneMainToScadaScreen,
  snapToGrid,
} from '../../utils/scadaWorkbench.js'

type Item = Record<string, any>

const ACCENT_PRESETS = ['#2563eb', '#16a34a', '#d97706', '#dc2626', '#475569']

const TILE_ICONS: Record<string, string> = {
  'control-panel': '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><rect x="3" y="3" width="18" height="18" rx="2"/><path d="M3 8h18M7 12h4M13 12h4M7 16h4M13 16h4"/></svg>',
  'action-btn': '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><rect x="3" y="7" width="18" height="10" rx="3"/><path d="M9 12h6"/></svg>',
  'circle-btn': '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><circle cx="12" cy="12" r="8"/><circle cx="12" cy="12" r="3" fill="currentColor"/></svg>',
  'digital-readout': '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><rect x="3" y="5" width="18" height="14" rx="2"/><path d="M7 15V9l3 3 3-3v6M16 15h2"/></svg>',
  'bar-gauge': '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><rect x="3" y="8" width="18" height="8" rx="2"/><rect x="5" y="10" width="9" height="4" fill="currentColor" stroke="none"/></svg>',
  'multi-monitor': '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><rect x="3" y="4" width="18" height="16" rx="2"/><path d="M3 9h18M3 14h18M12 9v11"/></svg>',
  'status-lamp': '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><circle cx="9" cy="12" r="4" fill="currentColor"/><path d="M15 10h5M15 14h4"/></svg>',
  container: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><rect x="3" y="4" width="18" height="16" rx="2" stroke-dasharray="3 2"/><path d="M3 9h18"/></svg>',
  'pipe-h': '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4"><path d="M2 12h20"/><path d="M4 9v6M20 9v6" stroke-width="1.8"/></svg>',
  'pipe-v': '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4"><path d="M12 2v20"/><path d="M9 4h6M9 20h6" stroke-width="1.8"/></svg>',
  label: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><path d="M4 7V5h16v2M12 5v14M9 19h6"/></svg>',
}

const router = useRouter()
const deviceSnapshotStore = useDeviceSnapshotStore()

// 默认进入运行模式
const mode = ref<'run' | 'edit'>('run')
const showGrid = ref(true)
const zoom = ref(1)
const saving = ref(false)
const dirty = ref(false)
const suppressDirtyWatch = ref(false)
const undoStack = ref<string[]>([])
const quickStationDeviceId = ref<number | null>(null)
const screens = ref<Item[]>(loadScadaScreens())
const activeScreenId = ref<string>(screens.value[0]?.id || '')
const selectedWidgetId = ref<string>('')
const deviceInstances = ref<Item[]>([])
const deviceModels = ref<Item[]>([])
const executingWidgets = reactive<Record<string, boolean>>({})
const statusMessage = ref('运行模式')
const canvasRef = ref<HTMLElement | null>(null)
const importInputRef = ref<HTMLInputElement | null>(null)
const bgInputRef = ref<HTMLInputElement | null>(null)

const runDialogVisible = ref(false)
const runDialogWidget = ref<Item | null>(null)
const runDialogTitle = computed(() => {
  if (!runDialogWidget.value) return '执行参数'
  const dev = instanceDisplayName(runDialogWidget.value.deviceInstanceId)
  const cap = capabilityDisplayName(runDialogWidget.value)
  return [dev, cap].filter(Boolean).join(' · ') || '执行参数'
})

const activeScreen = computed<Item>(() => screens.value.find(s => s.id === activeScreenId.value) || screens.value[0])
const selectedWidget = computed<Item | null>(() => activeScreen.value?.widgets.find((w: Item) => w.id === selectedWidgetId.value) || null)

const boundInstanceIds = computed<number[]>(() => {
  const set = new Set<number>()
  for (const w of activeScreen.value?.widgets || []) {
    const id = Number(w.deviceInstanceId)
    if (Number.isInteger(id) && id > 0) set.add(id)
  }
  return Array.from(set)
})

const runtimeStats = computed(() => {
  let online = 0
  let running = 0
  let error = 0
  for (const id of boundInstanceIds.value) {
    const tone = resolveWidgetStatusTone(deviceSnapshotStore.snapshotOf(id), instanceById(id)).tone
    if (tone === 'online') online++
    else if (tone === 'running') { online++; running++ }
    else if (tone === 'error') { online++; error++ }
  }
  return { online, running, error }
})

function instanceById(id: unknown) {
  return deviceInstances.value.find(inst => Number(inst.id) === Number(id)) || null
}

function modelForInstance(id: unknown) {
  const inst = instanceById(id)
  const modelId = Number(inst?.deviceModelId ?? inst?.modelId)
  if (!modelId) return null
  return deviceModels.value.find(m => Number(m.id ?? m.modelId) === modelId) || null
}

function modelAttributesOf(instanceId: unknown): Item[] {
  const model = modelForInstance(instanceId)
  const raw = model?.attributes || model?.capabilitySpec?.attributes || []
  return Array.isArray(raw) ? raw : []
}

function modelCapabilitiesOf(instanceId: unknown): Item[] {
  const model = modelForInstance(instanceId)
  const raw = model?.capabilities || model?.capabilitySpec?.capabilities || []
  return normalizeManualControlCapabilities(Array.isArray(raw) ? raw : [])
}

const selectedModelAttributes = computed(() => modelAttributesOf(selectedWidget.value?.deviceInstanceId))
const selectedModelCapabilities = computed(() => modelCapabilitiesOf(selectedWidget.value?.deviceInstanceId))
const selectedCapabilityParams = computed(() => selectedWidget.value ? widgetCapabilityParams(selectedWidget.value) : [])

function attrKeyOf(attr: Item) {
  return String(attr?.name || attr?.attributeName || '')
}

function paramKeyOf(param: Item) {
  return String(param?.name || param?.paramName || '')
}

function isCapabilityWidget(widget: Item) {
  return ['control-panel', 'action-btn', 'circle-btn'].includes(widget?.type)
}

function isIntegerParam(param: Item) {
  return ['INTEGER', 'INT', 'LONG'].includes(String(param?.dataType || '').toUpperCase())
}

function isNumericParam(param: Item) {
  return ['INTEGER', 'INT', 'LONG', 'DOUBLE', 'FLOAT', 'NUMBER', 'DECIMAL'].includes(String(param?.dataType || '').toUpperCase())
}

function isBooleanParam(param: Item) {
  return ['BOOLEAN', 'BOOL'].includes(String(param?.dataType || '').toUpperCase())
}

function widgetCapabilityDef(widget: Item): Item | null {
  if (!widget?.deviceInstanceId || !widget?.capabilityName) return null
  return modelCapabilitiesOf(widget.deviceInstanceId).find(c => c.capabilityName === widget.capabilityName) || null
}

function widgetCapabilityParams(widget: Item): Item[] {
  const cap = widgetCapabilityDef(widget)
  if (!cap) return []
  const params = Array.isArray(cap.parameters) ? cap.parameters.filter((p: Item) => !p.internal) : []
  const mappings = Array.isArray(cap.parameterMapping) ? cap.parameterMapping : []
  if (!mappings.length) return params
  const boundNames = new Set(
    mappings
      .filter((m: Item) => !(m?.isFixedValue === true || String(m?.isFixedValue ?? '').toLowerCase() === 'true'))
      .map((m: Item) => String(m.capabilityParamName || ''))
      .filter(Boolean)
  )
  return params.filter((p: Item) => boundNames.has(paramKeyOf(p)))
}

function instanceDisplayName(id: unknown) {
  const inst = instanceById(id)
  if (!inst) return ''
  return inst.instanceName || inst.deviceName || `设备 #${inst.id}`
}

function instanceOptionLabel(inst: Item) {
  const model = deviceModels.value.find(m => Number(m.id ?? m.modelId) === Number(inst.deviceModelId ?? inst.modelId))
  const name = inst.instanceName || inst.deviceName || `设备 #${inst.id}`
  return model?.modelName ? `${name} · ${model.modelName}` : name
}

function attributeDisplayName(widget: Item, attrKey: string) {
  if (!attrKey) return ''
  const attr = modelAttributesOf(widget.deviceInstanceId).find(a => attrKeyOf(a) === attrKey)
  return displayNameOf(attr, attrKey)
}

function capabilityDisplayName(widget: Item) {
  const cap = widgetCapabilityDef(widget)
  return cap ? displayNameOf(cap) : ''
}

function widgetStatus(widget: Item) {
  return resolveWidgetStatusTone(deviceSnapshotStore.snapshotOf(widget.deviceInstanceId), instanceById(widget.deviceInstanceId))
}

function widgetRawAttribute(widget: Item, attrKey: string) {
  if (!widget?.deviceInstanceId || !attrKey) return undefined
  return deviceSnapshotStore.snapshotOf(widget.deviceInstanceId)?.latestAttributes?.[attrKey]
}

function widgetAttributeValue(widget: Item, attrKey: string, unit = '', decimals: number | null = null) {
  const raw = widgetRawAttribute(widget, attrKey)
  return formatScadaAttributeValue(raw, { unit, decimals })
}

function widgetBarPercent(widget: Item) {
  return computeBarPercent(widgetRawAttribute(widget, widget.attributeName), widget.minValue, widget.maxValue)
}

function widgetAlarmLevel(widget: Item) {
  return evaluateAlarmLevel(widgetRawAttribute(widget, widget.attributeName), {
    warnHigh: widget.warnHigh,
    alarmHigh: widget.alarmHigh,
  })
}

function widgetMonitorRows(widget: Item) {
  if (!widget?.deviceInstanceId) return []
  const attrs = modelAttributesOf(widget.deviceInstanceId)
  const keys: string[] = Array.isArray(widget.attributeNames) && widget.attributeNames.length
    ? widget.attributeNames
    : []
  return keys.map(key => {
    const def = attrs.find(a => attrKeyOf(a) === key)
    const raw = widgetRawAttribute(widget, key)
    return {
      name: key,
      displayName: displayNameOf(def, key),
      value: formatScadaAttributeValue(raw, { unit: def?.unit || '' }),
    }
  })
}

function canAbortWidget(widget: Item) {
  const cap = widgetCapabilityDef(widget)
  const snap = deviceSnapshotStore.snapshotOf(widget.deviceInstanceId)
  const cmdState = String(snap?.currentCommandState || 'IDLE').toUpperCase()
  return cmdState !== 'IDLE' && Boolean(cap?.abortCommandName || cap?.supportsAbort)
}

// Snapshot subscription
const snapshotReleasers = new Map<number, () => void>()
function syncSnapshotSubscriptions(ids: number[]) {
  const nextSet = new Set(ids)
  for (const [id, release] of snapshotReleasers.entries()) {
    if (!nextSet.has(id)) {
      release()
      snapshotReleasers.delete(id)
    }
  }
  for (const id of nextSet) {
    if (!snapshotReleasers.has(id)) snapshotReleasers.set(id, deviceSnapshotStore.acquire(id))
  }
}

watch(boundInstanceIds, syncSnapshotSubscriptions, { immediate: true })
watch(screens, () => {
  saveScadaScreens(screens.value)
  if (!suppressDirtyWatch.value) dirty.value = true
}, { deep: true })

function pushUndoSnapshot() {
  const snap = JSON.stringify(activeScreen.value.widgets)
  if (undoStack.value[undoStack.value.length - 1] !== snap) {
    undoStack.value.push(snap)
    if (undoStack.value.length > 30) undoStack.value.shift()
  }
}

function undo() {
  const prev = undoStack.value.pop()
  if (!prev) return
  try {
    activeScreen.value.widgets = JSON.parse(prev)
    selectedWidgetId.value = ''
    statusMessage.value = '已撤销'
  } catch { /* ignore */ }
}

function adjustZoom(delta: number) {
  zoom.value = Math.min(1.5, Math.max(0.5, Math.round((zoom.value + delta) * 10) / 10))
}

function addDeviceStation() {
  if (!quickStationDeviceId.value) return
  const inst = instanceById(quickStationDeviceId.value)
  if (!inst) return
  const model = modelForInstance(quickStationDeviceId.value)
  const caps = modelCapabilitiesOf(quickStationDeviceId.value)
  pushUndoSnapshot()
  const offset = (activeScreen.value.widgets.filter((w: Item) => w.type === 'container').length % 4) * 32
  const generated = generateDeviceStationWidgets(inst, model, 40 + offset, 40 + offset, caps)
  if (generated.length) {
    const [container, ...rest] = generated
    activeScreen.value.widgets.unshift(container)
    activeScreen.value.widgets.push(...rest)
    selectedWidgetId.value = rest[rest.length - 1]?.id || container.id
    statusMessage.value = `已生成「${instanceDisplayName(inst.id)}」设备工位`
  }
}

function triggerBgUpload() {
  bgInputRef.value?.click()
}

function handleBgUpload(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  const reader = new FileReader()
  reader.onload = () => {
    activeScreen.value.backgroundImage = String(reader.result || '')
    input.value = ''
  }
  reader.readAsDataURL(file)
}

async function loadScadaScreensFromDb() {
  try {
    const res = await axios.get('/api/scene/list')
    if (res.data?.success && Array.isArray(res.data.data)) {
      const dbScreens = res.data.data
        .filter((item: Item) => isScadaSceneRecord(item))
        .map((item: Item) => sceneMainToScadaScreen(item))
      if (dbScreens.length) {
        suppressDirtyWatch.value = true
        screens.value = dbScreens
        activeScreenId.value = dbScreens[0].id
        dirty.value = false
        setTimeout(() => { suppressDirtyWatch.value = false }, 0)
        return
      }
    }
  } catch {
    // Fallback to localStorage cache if backend scene API is unreachable
  }
  dirty.value = false
}

async function loadResources() {
  try {
    const [instRes, modelRes] = await Promise.all([
      axios.get('/api/device/instance/page', { params: { pageSize: 500, lifecycleStatus: 'IN_USE' } }),
      axios.get('/api/device/model/list'),
    ])
    if (instRes.data?.success) {
      deviceInstances.value = (instRes.data.data?.records || []).filter(
        (inst: Item) => String(inst.instanceKind || 'PHYSICAL').toUpperCase() !== 'VIRTUAL'
      )
    }
    if (modelRes.data?.success) deviceModels.value = modelRes.data.data || []
  } catch (err: any) {
    ElMessage.error('加载设备失败：' + (err?.message || '未知错误'))
  }
  await loadScadaScreensFromDb()
}

function goHome() {
  router.push('/home')
}

function switchMode(nextMode: 'run' | 'edit') {
  mode.value = nextMode
  if (nextMode === 'run') selectedWidgetId.value = ''
  statusMessage.value = nextMode === 'run' ? '运行模式' : '编辑模式'
}

function toggleTheme() {
  activeScreen.value.theme = activeScreen.value.theme === 'dark' ? 'light' : 'dark'
}

function createScreen() {
  const scr = createDefaultScreen(`组态画面 ${screens.value.length + 1}`)
  screens.value.push(scr)
  activeScreenId.value = scr.id
  selectedWidgetId.value = ''
  undoStack.value = []
}

async function renameActiveScreen() {
  try {
    const { value } = await ElMessageBox.prompt('画面名称', '重命名', {
      inputValue: activeScreen.value.name,
      confirmButtonText: '确定',
      cancelButtonText: '取消',
    })
    if (value?.trim()) activeScreen.value.name = value.trim()
  } catch { /* cancelled */ }
}

async function deleteActiveScreen() {
  if (screens.value.length <= 1) return
  try {
    await ElMessageBox.confirm(`确认删除「${activeScreen.value.name}」？`, '删除画面', { type: 'warning' })
    const target = activeScreen.value
    if (target.dbId != null) {
      const res = await axios.delete(`/api/scene/delete/${target.dbId}`)
      if (!res.data?.success) throw new Error(res.data?.message || '删除失败')
    }
    const idx = screens.value.findIndex(s => s.id === target.id)
    if (idx >= 0) screens.value.splice(idx, 1)
    activeScreenId.value = screens.value[0]?.id || ''
    selectedWidgetId.value = ''
    undoStack.value = []
    ElMessage.success('已删除')
  } catch (err: any) {
    if (err && err !== 'cancel' && err !== 'close') ElMessage.error(err?.message || '删除失败')
  }
}

async function saveActiveScreenToDb(notify = false) {
  if (saving.value) return
  saving.value = true
  try {
    activeScreen.value.updatedAt = Date.now()
    saveScadaScreens(screens.value)
    const payload = scadaScreenToScenePayload(activeScreen.value)
    const res = await axios.post('/api/scene/scada/save', payload)
    if (!res.data?.success) throw new Error(res.data?.message || '保存失败')
    const savedScene = res.data.data
    if (savedScene?.id != null) {
      suppressDirtyWatch.value = true
      activeScreen.value.dbId = Number(savedScene.id)
      dirty.value = false
      setTimeout(() => { suppressDirtyWatch.value = false }, 0)
    } else {
      dirty.value = false
    }
    if (notify) ElMessage.success('已保存到数据库')
    statusMessage.value = `已保存「${activeScreen.value.name}」`
  } catch (err: any) {
    if (notify) ElMessage.error('保存失败：' + (err?.response?.data?.message || err?.message || '未知错误'))
  } finally {
    saving.value = false
  }
}

async function clearCanvas() {
  if (!activeScreen.value.widgets.length) return
  try {
    await ElMessageBox.confirm('确认清空当前画布？', '清空', { type: 'warning' })
    pushUndoSnapshot()
    activeScreen.value.widgets = []
    selectedWidgetId.value = ''
  } catch { /* cancelled */ }
}

function exportScreenJson() {
  const blob = new Blob([JSON.stringify(activeScreen.value, null, 2)], { type: 'application/json' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `${activeScreen.value.name || 'scada'}.json`
  a.click()
  URL.revokeObjectURL(url)
}

function triggerImportJson() {
  importInputRef.value?.click()
}

function handleImportJson(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  const reader = new FileReader()
  reader.onload = () => {
    try {
      const parsed = JSON.parse(String(reader.result || '{}'))
      if (!Array.isArray(parsed.widgets)) throw new Error('格式无效')
      const imported = {
        ...createDefaultScreen(parsed.name || file.name.replace(/\.json$/i, '')),
        theme: parsed.theme === 'dark' ? 'dark' : 'light',
        width: Number(parsed.width) || 1280,
        height: Number(parsed.height) || 720,
        widgets: parsed.widgets,
      }
      screens.value.push(imported)
      activeScreenId.value = imported.id
      selectedWidgetId.value = ''
      ElMessage.success('已导入')
    } catch {
      ElMessage.error('导入失败')
    } finally {
      input.value = ''
    }
  }
  reader.readAsText(file)
}

// Drag & drop
function onPaletteDragStart(event: DragEvent, type: string) {
  event.dataTransfer?.setData('application/x-scada-shape', type)
  if (event.dataTransfer) event.dataTransfer.effectAllowed = 'copy'
}

function onCanvasDrop(event: DragEvent) {
  if (mode.value !== 'edit' || !canvasRef.value) return
  const type = event.dataTransfer?.getData('application/x-scada-shape')
  if (!type) return
  pushUndoSnapshot()
  const rect = canvasRef.value.getBoundingClientRect()
  const localX = (event.clientX - rect.left) / zoom.value - 40
  const localY = (event.clientY - rect.top) / zoom.value - 20
  const w = createScadaWidget(type, snapToGrid(Math.max(0, localX), 8, showGrid.value), snapToGrid(Math.max(0, localY), 8, showGrid.value))
  if (type === 'container') activeScreen.value.widgets.unshift(w)
  else activeScreen.value.widgets.push(w)
  selectedWidgetId.value = w.id
}

function addWidgetToCenter(type: string) {
  if (mode.value !== 'edit') return
  pushUndoSnapshot()
  const offset = (activeScreen.value.widgets.length % 8) * 16
  const w = createScadaWidget(type, 64 + offset, 64 + offset)
  if (type === 'container') activeScreen.value.widgets.unshift(w)
  else activeScreen.value.widgets.push(w)
  selectedWidgetId.value = w.id
}

function onCanvasBackdropClick() {
  if (mode.value === 'edit') selectedWidgetId.value = ''
}

let dragState: { kind: 'move' | 'resize', widget: Item, startX: number, startY: number, origX: number, origY: number, origW: number, origH: number, moved: boolean } | null = null

function onWidgetPointerDown(event: PointerEvent, widget: Item) {
  if (mode.value !== 'edit' || event.button !== 0) return
  selectedWidgetId.value = widget.id
  dragState = { kind: 'move', widget, startX: event.clientX, startY: event.clientY, origX: widget.x, origY: widget.y, origW: widget.w, origH: widget.h, moved: false }
  window.addEventListener('pointermove', onWindowPointerMove)
  window.addEventListener('pointerup', onWindowPointerUp)
}

function onResizePointerDown(event: PointerEvent, widget: Item) {
  if (mode.value !== 'edit' || event.button !== 0) return
  dragState = { kind: 'resize', widget, startX: event.clientX, startY: event.clientY, origX: widget.x, origY: widget.y, origW: widget.w, origH: widget.h, moved: false }
  window.addEventListener('pointermove', onWindowPointerMove)
  window.addEventListener('pointerup', onWindowPointerUp)
}

function onWindowPointerMove(event: PointerEvent) {
  if (!dragState) return
  const dx = (event.clientX - dragState.startX) / zoom.value
  const dy = (event.clientY - dragState.startY) / zoom.value
  if (!dragState.moved && (Math.abs(dx) > 2 || Math.abs(dy) > 2)) {
    pushUndoSnapshot()
    dragState.moved = true
  }
  if (dragState.kind === 'move') {
    dragState.widget.x = Math.max(0, snapToGrid(dragState.origX + dx, 8, showGrid.value))
    dragState.widget.y = Math.max(0, snapToGrid(dragState.origY + dy, 8, showGrid.value))
  } else {
    dragState.widget.w = Math.max(16, snapToGrid(dragState.origW + dx, 8, showGrid.value))
    dragState.widget.h = Math.max(12, snapToGrid(dragState.origH + dy, 8, showGrid.value))
  }
}

function onWindowPointerUp() {
  dragState = null
  window.removeEventListener('pointermove', onWindowPointerMove)
  window.removeEventListener('pointerup', onWindowPointerUp)
}

function onKeyDown(event: KeyboardEvent) {
  if (mode.value !== 'edit') return
  const target = event.target as HTMLElement | null
  if (target && (target.tagName === 'INPUT' || target.tagName === 'TEXTAREA' || target.tagName === 'SELECT' || target.isContentEditable)) return
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'z') {
    event.preventDefault()
    undo()
    return
  }
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 's') {
    event.preventDefault()
    void saveActiveScreenToDb(true)
    return
  }
  if (!selectedWidgetId.value || !selectedWidget.value) return
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'd') {
    event.preventDefault()
    duplicateSelected()
    return
  }
  if (event.key === 'Delete' || event.key === 'Backspace') {
    event.preventDefault()
    deleteSelected()
    return
  }
  const step = event.shiftKey ? 8 : 1
  if (event.key === 'ArrowLeft') { event.preventDefault(); selectedWidget.value.x = Math.max(0, selectedWidget.value.x - step) }
  else if (event.key === 'ArrowRight') { event.preventDefault(); selectedWidget.value.x += step }
  else if (event.key === 'ArrowUp') { event.preventDefault(); selectedWidget.value.y = Math.max(0, selectedWidget.value.y - step) }
  else if (event.key === 'ArrowDown') { event.preventDefault(); selectedWidget.value.y += step }
}

function duplicateSelected() {
  if (!selectedWidget.value) return
  pushUndoSnapshot()
  const copy = JSON.parse(JSON.stringify(selectedWidget.value))
  copy.id = `w_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 6)}`
  copy.x = snapToGrid(copy.x + 24, 8, showGrid.value)
  copy.y = snapToGrid(copy.y + 24, 8, showGrid.value)
  activeScreen.value.widgets.push(copy)
  selectedWidgetId.value = copy.id
}

function deleteSelected() {
  const idx = activeScreen.value.widgets.findIndex((w: Item) => w.id === selectedWidgetId.value)
  if (idx >= 0) {
    pushUndoSnapshot()
    activeScreen.value.widgets.splice(idx, 1)
  }
  selectedWidgetId.value = ''
}

function moveLayer(direction: 'top' | 'bottom') {
  const list = activeScreen.value.widgets
  const idx = list.findIndex((w: Item) => w.id === selectedWidgetId.value)
  if (idx < 0) return
  const [item] = list.splice(idx, 1)
  if (direction === 'top') list.push(item)
  else list.unshift(item)
}

// Binding auto-fill
function onWidgetInstanceChange() {
  if (!selectedWidget.value) return
  selectedWidget.value.attributeName = ''
  selectedWidget.value.attributeNames = []
  selectedWidget.value.capabilityName = ''
  selectedWidget.value.capabilityParameters = {}
  if (selectedWidget.value.type === 'multi-monitor' || selectedWidget.value.type === 'status-lamp') {
    selectedWidget.value.label = instanceDisplayName(selectedWidget.value.deviceInstanceId) || selectedWidget.value.label
  }
}

function onSingleAttributeChange(attrKey: string) {
  if (!selectedWidget.value) return
  const attr = selectedModelAttributes.value.find(a => attrKeyOf(a) === attrKey)
  if (attr) {
    selectedWidget.value.label = displayNameOf(attr, attrKey)
    selectedWidget.value.unit = attr.unit || ''
  }
}

function selectAllAttributes() {
  if (!selectedWidget.value) return
  selectedWidget.value.attributeNames = selectedModelAttributes.value.map(attrKeyOf).filter(Boolean)
}

function onWidgetCapabilityChange(capName: string) {
  if (!selectedWidget.value) return
  selectedWidget.value.capabilityParameters = {}
  const cap = selectedModelCapabilities.value.find(c => c.capabilityName === capName)
  if (cap) selectedWidget.value.label = displayNameOf(cap, capName)
}

function setWidgetParam(widget: Item, key: string, rawVal: unknown, paramDef?: Item) {
  if (!widget.capabilityParameters || typeof widget.capabilityParameters !== 'object') {
    widget.capabilityParameters = {}
  }
  if (rawVal === '' || rawVal === null || rawVal === undefined) {
    widget.capabilityParameters[key] = null
    return
  }
  if (paramDef && isNumericParam(paramDef)) {
    const parsed = Number(rawVal)
    widget.capabilityParameters[key] = Number.isNaN(parsed) ? rawVal : parsed
  } else {
    widget.capabilityParameters[key] = rawVal
  }
}

function widgetBoxStyle(widget: Item) {
  return {
    left: `${widget.x}px`,
    top: `${widget.y}px`,
    width: `${widget.w}px`,
    height: `${widget.h}px`,
  }
}

function onWidgetClick(widget: Item) {
  if (mode.value !== 'run') return
  if (widget.type !== 'action-btn' && widget.type !== 'circle-btn') return
  if (!widget.deviceInstanceId || !widget.capabilityName) return
  if (widget.promptParamsOnRun && widgetCapabilityParams(widget).length) {
    runDialogWidget.value = widget
    runDialogVisible.value = true
    return
  }
  void executeWidgetCapability(widget)
}

function confirmRunDialog() {
  const widget = runDialogWidget.value
  runDialogVisible.value = false
  if (widget) void executeWidgetCapability(widget)
}

async function executeWidgetCapability(widget: Item) {
  if (!widget.deviceInstanceId || !widget.capabilityName || executingWidgets[widget.id]) return
  const devName = instanceDisplayName(widget.deviceInstanceId)
  const capTitle = capabilityDisplayName(widget) || widget.capabilityName
  const paramDefs = widgetCapabilityParams(widget)

  const missing = paramDefs.filter((p: Item) => {
    if (p.required === false) return false
    const v = widget.capabilityParameters?.[paramKeyOf(p)]
    return v === undefined || v === null || v === ''
  })
  if (missing.length) {
    ElMessage.warning(`请填写：${missing.map((p: Item) => displayNameOf(p)).join('、')}`)
    return
  }

  if (widget.confirmBeforeRun) {
    try {
      await ElMessageBox.confirm(`确认向「${devName}」下发「${capTitle}」？`, '执行确认', { confirmButtonText: '执行', cancelButtonText: '取消' })
    } catch { return }
  }

  executingWidgets[widget.id] = true
  statusMessage.value = `执行中：${devName} · ${capTitle}`
  try {
    const payload = buildScadaCapabilityPayload(widget.capabilityName, widget.capabilityParameters || {}, paramDefs)
    const res = await controlInstance(String(widget.deviceInstanceId), payload)
    if (res?.success) {
      ElMessage.success(`已下发：${devName} · ${capTitle}`)
      statusMessage.value = `已下发：${devName} · ${capTitle}`
      void deviceSnapshotStore.refresh(widget.deviceInstanceId)
    } else {
      throw new Error(res?.message || '设备拒绝执行')
    }
  } catch (err: any) {
    const msg = err?.response?.data?.message || err?.message || '下发失败'
    ElMessage.error(msg)
    statusMessage.value = `失败：${devName} · ${msg}`
  } finally {
    executingWidgets[widget.id] = false
  }
}

async function abortWidgetCapability(widget: Item) {
  if (!widget.deviceInstanceId || !widget.capabilityName || executingWidgets[widget.id]) return
  const devName = instanceDisplayName(widget.deviceInstanceId)
  executingWidgets[widget.id] = true
  try {
    const res = await controlInstance(String(widget.deviceInstanceId), {
      capabilityName: widget.capabilityName,
      signalName: 'MANUAL_EXECUTE_ABORT',
      parameters: {},
    })
    if (res?.success) {
      ElMessage.success(`已中止：${devName}`)
      statusMessage.value = `已中止：${devName}`
      void deviceSnapshotStore.refresh(widget.deviceInstanceId)
    } else {
      throw new Error(res?.message || '中止失败')
    }
  } catch (err: any) {
    ElMessage.error(err?.response?.data?.message || err?.message || '中止失败')
  } finally {
    executingWidgets[widget.id] = false
  }
}

onMounted(() => {
  void loadResources()
  window.addEventListener('keydown', onKeyDown)
})

onUnmounted(() => {
  window.removeEventListener('keydown', onKeyDown)
  window.removeEventListener('pointermove', onWindowPointerMove)
  window.removeEventListener('pointerup', onWindowPointerUp)
  for (const release of snapshotReleasers.values()) release()
  snapshotReleasers.clear()
})
</script>

<style scoped>
/* 主题变量：浅色工程盘面 / 深色工业中控盘面 */
.scada-workbench {
  --hmi-bg: #e9eef5;
  --hmi-canvas: #f8fafc;
  --hmi-surface: #ffffff;
  --hmi-surface-alt: #f1f5f9;
  --hmi-border: #cbd5e1;
  --hmi-border-soft: #e2e8f0;
  --hmi-text: #0f172a;
  --hmi-muted: #64748b;
  --hmi-grid: rgba(148, 163, 184, 0.3);

  display: flex;
  flex-direction: column;
  height: calc(100vh - 52px);
  min-height: 600px;
  background: var(--hmi-bg);
  color: var(--hmi-text);
  overflow: hidden;
}
.scada-workbench.theme-dark {
  --hmi-bg: #0b1220;
  --hmi-canvas: #111a2c;
  --hmi-surface: #172338;
  --hmi-surface-alt: #1d2b44;
  --hmi-border: #2c3e5d;
  --hmi-border-soft: #22324d;
  --hmi-text: #e2e8f0;
  --hmi-muted: #94a3b8;
  --hmi-grid: rgba(71, 85, 105, 0.32);
}

/* 顶部栏 */
.scada-topbar {
  height: 44px;
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 0 12px;
  background: #ffffff;
  border-bottom: 1px solid #e2e8f0;
  color: #0f172a;
}
.topbar-left, .topbar-center, .topbar-right {
  display: flex;
  align-items: center;
  gap: 8px;
}
.topbar-sep {
  width: 1px;
  height: 16px;
  background: #e2e8f0;
}
.screen-select {
  width: 160px;
}
.mode-switch {
  display: inline-flex;
  border: 1px solid #cbd5e1;
  border-radius: 4px;
  overflow: hidden;
  background: #f8fafc;
}
.mode-btn {
  height: 26px;
  padding: 0 14px;
  border: 0;
  background: transparent;
  color: #475569;
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
}
.mode-btn.active {
  background: #2563eb;
  color: #ffffff;
  font-weight: 600;
}
.grid-toggle {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11.5px;
  color: #475569;
  cursor: pointer;
}
.hidden-file-input { display: none; }
.live-indicator {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 11.5px;
  font-weight: 500;
  color: #15803d;
  background: #f0fdf4;
  border: 1px solid #bbf7d0;
  border-radius: 4px;
  padding: 2px 8px;
}
.live-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #16a34a;
}

.btn-eng {
  height: 26px;
  padding: 0 10px;
  border: 1px solid #cbd5e1;
  border-radius: 4px;
  background: #ffffff;
  color: #334155;
  font-size: 11.5px;
  font-weight: 500;
  cursor: pointer;
}
.btn-eng:hover { border-color: #94a3b8; background: #f8fafc; }
.btn-eng.primary { border-color: #2563eb; background: #2563eb; color: #ffffff; }
.btn-eng.primary:hover { background: #1d4ed8; }
.btn-eng.danger { color: #dc2626; }
.btn-eng.xs { height: 24px; padding: 0 8px; font-size: 11px; }
.btn-eng:disabled { opacity: 0.45; cursor: not-allowed; }
.full-btn { width: 100%; }

.zoom-group {
  display: inline-flex;
  align-items: center;
  gap: 2px;
}
.zoom-label {
  min-width: 44px;
  font-family: ui-monospace, monospace;
}
.quick-station-box {
  display: grid;
  gap: 6px;
  padding-bottom: 10px;
  border-bottom: 1px solid #e2e8f0;
}
.scada-canvas-scaler {
  position: relative;
  flex: none;
}
.canvas-bg-img {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  object-fit: contain;
  opacity: 0.35;
  pointer-events: none;
}

/* 主体 */
.scada-body {
  flex: 1;
  min-height: 0;
  display: flex;
  overflow: hidden;
}

/* 左侧紧凑工业图元库 */
.scada-palette {
  width: 184px;
  flex: none;
  background: #ffffff;
  border-right: 1px solid #e2e8f0;
  overflow-y: auto;
  padding: 8px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  color: #0f172a;
}
.palette-group-title {
  font-size: 11px;
  font-weight: 700;
  color: #64748b;
  padding: 2px 4px 6px;
}
.palette-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px;
}
.palette-tile {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 5px;
  padding: 10px 4px;
  border: 1px solid #e2e8f0;
  border-radius: 4px;
  background: #f8fafc;
  cursor: grab;
  user-select: none;
}
.palette-tile:hover {
  border-color: #2563eb;
  background: #eff6ff;
  color: #1d4ed8;
}
.tile-icon {
  width: 22px;
  height: 22px;
  display: inline-flex;
  color: #334155;
}
.palette-tile:hover .tile-icon { color: #2563eb; }
.tile-label {
  font-size: 11px;
  font-weight: 500;
  text-align: center;
  line-height: 1.2;
}

/* 中央画布 */
.scada-canvas-wrap {
  flex: 1;
  min-width: 0;
  overflow: auto;
  padding: 14px;
}
.scada-canvas {
  position: relative;
  background: var(--hmi-canvas);
  border: 1px solid var(--hmi-border);
  border-radius: 4px;
  overflow: hidden;
}
.scada-canvas.with-grid {
  background-image:
    linear-gradient(var(--hmi-grid) 1px, transparent 1px),
    linear-gradient(90deg, var(--hmi-grid) 1px, transparent 1px);
  background-size: 16px 16px;
}

/* 通用图元定位框 */
.scada-widget {
  position: absolute;
  box-sizing: border-box;
  user-select: none;
  cursor: move;
}
.is-run-mode .scada-widget { cursor: default; }
.scada-widget.selected {
  outline: 2px solid #2563eb;
  outline-offset: 2px;
}
.scada-widget.is-clickable { cursor: pointer; }
.scada-widget.is-executing { opacity: 0.75; }

/* 1. 参数控制面板 */
.hmi-panel,
.hmi-monitor {
  width: 100%;
  height: 100%;
  display: flex;
  flex-direction: column;
  background: var(--hmi-surface);
  border: 1px solid var(--hmi-border);
  border-radius: 4px;
  overflow: hidden;
}
.hmi-panel-head {
  height: 32px;
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 0 10px;
  background: var(--hmi-surface-alt);
  border-bottom: 1px solid var(--hmi-border-soft);
}
.hmi-panel-title {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.hmi-panel-title strong {
  font-size: 12px;
  font-weight: 700;
  color: var(--hmi-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.hmi-panel-dev {
  font-size: 11px;
  color: var(--hmi-muted);
  white-space: nowrap;
}
.hmi-panel-params {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 8px 10px;
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(132px, 1fr));
  align-content: start;
  gap: 6px 10px;
}
.hmi-param-cell {
  display: grid;
  gap: 3px;
}
.hmi-param-cell label {
  font-size: 11px;
  color: var(--hmi-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.hmi-param-input-wrap {
  display: flex;
  align-items: center;
  border: 1px solid var(--hmi-border);
  border-radius: 3px;
  background: var(--hmi-canvas);
  overflow: hidden;
}
.hmi-input {
  width: 100%;
  min-width: 0;
  height: 24px;
  padding: 0 6px;
  border: 0;
  background: transparent;
  color: var(--hmi-text);
  font-size: 12px;
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-variant-numeric: tabular-nums;
  outline: none;
}
.hmi-unit {
  flex: none;
  padding: 0 5px;
  font-size: 10.5px;
  color: var(--hmi-muted);
  border-left: 1px solid var(--hmi-border-soft);
}
.hmi-panel-foot {
  height: 36px;
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 10px;
  background: var(--hmi-surface-alt);
  border-top: 1px solid var(--hmi-border-soft);
}
.hmi-cmd-state {
  font-size: 11px;
  font-weight: 600;
  color: var(--hmi-muted);
}
.hmi-cmd-state.tone-online { color: #16a34a; }
.hmi-cmd-state.tone-running { color: #2563eb; }
.hmi-cmd-state.tone-error { color: #dc2626; }
.hmi-foot-btns {
  display: inline-flex;
  gap: 6px;
}
.hmi-exec-btn {
  height: 24px;
  padding: 0 12px;
  border: 0;
  border-radius: 3px;
  color: #ffffff;
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
}
.hmi-exec-btn:disabled { opacity: 0.45; cursor: not-allowed; }
.hmi-exec-btn.abort { background: #dc2626; }

/* 2. 工业控制按钮 */
.hmi-action-btn {
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  border-radius: 4px;
  color: #ffffff;
  font-weight: 600;
  border: 1px solid rgba(15, 23, 42, 0.16);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.22);
}
.is-clickable:active .hmi-action-btn { transform: translateY(1px); }
.btn-state-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #e2e8f0;
}

/* 3. 工业圆形启停按钮 */
.hmi-circle-btn {
  width: 100%;
  height: 100%;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--btn-accent);
  color: #ffffff;
  font-weight: 700;
  border: 3px solid var(--hmi-surface);
  box-shadow: 0 0 0 2px var(--btn-accent), inset 0 2px 3px rgba(255, 255, 255, 0.25);
  box-sizing: border-box;
  text-align: center;
  padding: 6px;
}
.is-clickable:active .hmi-circle-btn { transform: scale(0.96); }

/* 4. 工业数显表 */
.hmi-readout {
  width: 100%;
  height: 100%;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  padding: 8px 10px;
  background: var(--hmi-surface);
  border: 1px solid var(--hmi-border);
  border-left: 3px solid #2563eb;
  border-radius: 4px;
  box-sizing: border-box;
}
.hmi-readout.alarm-warn { border-left-color: #d97706; }
.hmi-readout.alarm-alarm { border-left-color: #dc2626; background: rgba(220, 38, 38, 0.06); }
.readout-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 6px;
}
.readout-title { font-size: 11px; color: var(--hmi-muted); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.readout-dev { font-size: 10px; color: var(--hmi-muted); opacity: 0.8; white-space: nowrap; }
.readout-val {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-variant-numeric: tabular-nums;
  font-weight: 700;
  color: var(--hmi-text);
  line-height: 1.1;
}
.alarm-warn .readout-val { color: #d97706; }
.alarm-alarm .readout-val { color: #dc2626; }

/* 5. 进度 / 液位条 */
.hmi-bar {
  width: 100%;
  height: 100%;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  padding: 8px 10px;
  background: var(--hmi-surface);
  border: 1px solid var(--hmi-border);
  border-radius: 4px;
  box-sizing: border-box;
}
.bar-head {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  font-size: 11.5px;
}
.bar-title { color: var(--hmi-muted); }
.bar-val { font-family: ui-monospace, monospace; font-variant-numeric: tabular-nums; color: var(--hmi-text); }
.bar-track {
  height: 12px;
  background: var(--hmi-surface-alt);
  border: 1px solid var(--hmi-border-soft);
  border-radius: 2px;
  overflow: hidden;
}
.bar-fill {
  height: 100%;
  transition: width 0.25s ease;
}
.bar-scale {
  display: flex;
  justify-content: space-between;
  font-size: 10px;
  color: var(--hmi-muted);
  font-family: ui-monospace, monospace;
}

/* 6. 多参数看板 */
.monitor-grid {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(112px, 1fr));
  align-content: start;
  gap: 1px;
  background: var(--hmi-border-soft);
}
.monitor-row {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 6px 8px;
  background: var(--hmi-surface);
}
.mon-name {
  font-size: 10.5px;
  color: var(--hmi-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.mon-val {
  font-size: 13px;
  font-family: ui-monospace, monospace;
  font-variant-numeric: tabular-nums;
  color: var(--hmi-text);
}

/* 7. 状态指示灯 */
.hmi-lamp {
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 10px;
  background: var(--hmi-surface);
  border: 1px solid var(--hmi-border);
  border-radius: 4px;
  box-sizing: border-box;
}
.lamp-bulb,
.status-dot-sm {
  width: 11px;
  height: 11px;
  border-radius: 50%;
  flex: none;
  background: #94a3b8;
}
.status-dot-sm { width: 8px; height: 8px; }
.tone-online { background: #16a34a; box-shadow: 0 0 6px rgba(22, 163, 74, 0.55); }
.tone-running { background: #2563eb; box-shadow: 0 0 6px rgba(37, 99, 235, 0.6); }
.tone-error { background: #dc2626; box-shadow: 0 0 6px rgba(220, 38, 38, 0.65); }
.tone-offline { background: #94a3b8; }
.lamp-meta {
  display: grid;
  min-width: 0;
}
.lamp-meta strong { color: var(--hmi-text); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.lamp-meta span { font-size: 10.5px; color: var(--hmi-muted); }

/* 8. 工艺分区 */
.hmi-container {
  width: 100%;
  height: 100%;
  border: 1.5px solid var(--hmi-border);
  border-radius: 4px;
  background: rgba(148, 163, 184, 0.05);
  box-sizing: border-box;
}
.container-head {
  display: inline-block;
  padding: 2px 8px;
  font-size: 11.5px;
  font-weight: 700;
  color: var(--hmi-muted);
  background: var(--hmi-surface-alt);
  border-right: 1px solid var(--hmi-border);
  border-bottom: 1px solid var(--hmi-border);
  border-bottom-right-radius: 4px;
}

/* 9. 管路 */
.hmi-pipe {
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
}
.hmi-pipe.horizontal::before {
  content: '';
  width: 100%;
  height: 6px;
  border-radius: 3px;
  background: var(--pipe-color);
}
.hmi-pipe.vertical::before {
  content: '';
  width: 6px;
  height: 100%;
  border-radius: 3px;
  background: var(--pipe-color);
}
.hmi-pipe.flowing::before {
  background: repeating-linear-gradient(90deg, #2563eb 0 10px, #60a5fa 10px 20px);
}
.hmi-pipe.vertical.flowing::before {
  background: repeating-linear-gradient(180deg, #2563eb 0 10px, #60a5fa 10px 20px);
}

/* 10. 标签 */
.hmi-text-label {
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  font-weight: 700;
  color: var(--hmi-text);
}

.hmi-empty-cell {
  grid-column: 1 / -1;
  padding: 16px 8px;
  text-align: center;
  font-size: 11.5px;
  color: var(--hmi-muted);
}

.resize-handle {
  position: absolute;
  right: -5px;
  bottom: -5px;
  width: 10px;
  height: 10px;
  background: #ffffff;
  border: 1.5px solid #2563eb;
  border-radius: 2px;
  cursor: nwse-resize;
}

.canvas-empty-hint {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  color: var(--hmi-muted);
}
.canvas-empty-hint strong { font-size: 13px; color: var(--hmi-text); }

/* 右侧属性栏 */
.scada-inspector {
  width: 288px;
  flex: none;
  display: flex;
  flex-direction: column;
  background: #ffffff;
  border-left: 1px solid #e2e8f0;
  color: #0f172a;
}
.panel-head {
  height: 36px;
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 12px;
  border-bottom: 1px solid #e2e8f0;
  background: #f8fafc;
}
.panel-head strong { font-size: 12px; font-weight: 700; }
.head-actions { display: inline-flex; gap: 8px; }
.btn-link-sm { border: 0; background: transparent; color: #2563eb; font-size: 11.5px; cursor: pointer; padding: 0; }
.btn-link-sm.danger { color: #dc2626; }
.inspector-scroll { flex: 1; min-height: 0; overflow-y: auto; }
.insp-section {
  display: flex;
  flex-direction: column;
  gap: 9px;
  padding: 12px;
  border-bottom: 1px solid #e2e8f0;
}
.insp-section-title { font-size: 11.5px; font-weight: 700; color: #334155; }
.insp-field { display: grid; gap: 4px; }
.insp-field label { font-size: 11px; color: #64748b; font-weight: 500; }
.field-head-row { display: flex; align-items: center; justify-content: space-between; }
.insp-grid-2 { display: grid; grid-template-columns: 1fr 1fr; gap: 8px; }
.insp-grid-4 { display: grid; grid-template-columns: repeat(4, 1fr); gap: 6px; }
.insp-grid-2 :deep(.el-input-number),
.insp-grid-4 :deep(.el-input-number) { width: 100%; }

.color-swatches {
  display: flex;
  align-items: center;
  gap: 5px;
}
.swatch {
  width: 18px;
  height: 18px;
  border-radius: 3px;
  border: 1.5px solid transparent;
  cursor: pointer;
}
.swatch.active { border-color: #0f172a; }
.color-picker-mini {
  width: 22px;
  height: 22px;
  padding: 0;
  border: 1px solid #cbd5e1;
  border-radius: 3px;
  cursor: pointer;
}
.layer-btns { display: flex; gap: 6px; }
.cap-params-box {
  display: grid;
  gap: 8px;
  padding: 8px;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  border-radius: 4px;
}
.cap-params-head { font-size: 11px; font-weight: 600; color: #334155; }
.check-row {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 11.5px;
  color: #475569;
  cursor: pointer;
}
.run-dialog-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px 14px;
  max-height: 60vh;
  overflow-y: auto;
}

/* 底部状态条 */
.scada-statusbar {
  height: 26px;
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 12px;
  background: #ffffff;
  border-top: 1px solid #e2e8f0;
  font-size: 11px;
  color: #64748b;
}
</style>
