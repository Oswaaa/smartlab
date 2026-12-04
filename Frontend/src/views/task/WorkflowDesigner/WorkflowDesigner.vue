<template>
  <div class="workflow-page">
    <div class="designer-grid" :class="{ 'is-inspector-collapsed': !inspectorOpen }">
      <aside class="resource-panel sl-asset-tree">
        <el-tabs v-model="tab" class="resource-tabs" stretch>
          <el-tab-pane label="设备库" name="devices">
            <div class="tree-search-bar">
              <input v-model="resourceKeyword" class="tree-search-input" placeholder="搜索类别或模型..." />
            </div>
            <div class="tree-list-scroll">
              <el-tree v-if="filteredDeviceTree.length" :data="filteredDeviceTree" node-key="key" default-expand-all :indent="16" :expand-on-click-node="false">
                <template #default="{ data }">
                  <div
                    class="t-row"
                    :class="[`node-type-${data.kind}`, { 'is-draggable': data.kind === 'model' && canEdit }]"
                    :draggable="data.kind === 'model' && canEdit"
                    @dragstart="drag($event, data)"
                    @dblclick="data.kind === 'model' && addResource({ kind:'model', model:data.model })"
                    :title="data.kind === 'model' ? '按住拖拽至画布，或双击添加设备模型' : '设备分类'"
                  >
                    <span class="t-row-left">
                      <el-icon v-if="data.kind === 'category'" class="t-icon category-icon"><Folder /></el-icon>
                      <el-icon v-else-if="data.kind === 'model'" class="t-icon model-icon"><Document /></el-icon>
                      <span class="t-label">{{ data.label }}</span>
                    </span>
                    <div class="t-row-right">
                      <span v-if="data.count != null" class="t-badge">{{ data.count }}</span>
                    </div>
                  </div>
                </template>
              </el-tree>
              <div v-else class="tree-empty">没有匹配的设备资源</div>
            </div>
          </el-tab-pane>

          <el-tab-pane label="流程库" name="workflows">
            <div class="tree-search-bar">
              <input v-model="resourceKeyword" class="tree-search-input" placeholder="搜索流程名称、类别或描述..." />
            </div>
            <div class="tree-list-scroll">
              <el-tree :data="workflowTree" node-key="key" default-expand-all :indent="14" :expand-on-click-node="false">
                <template #default="{ data }">
                  <div
                    class="t-row"
                    :class="[
                      `node-type-${data.type}`,
                      {
                        'group-header-row': data.type === 'group-header',
                        'is-active-group': data.type === 'group-header' && data.groupKey === 'active',
                        'is-uncategorized': data.type === 'category' && !data.flowModelClass,
                        active: data.workflow?.id === openedWorkflowId,
                        'is-draggable': (data.workflow && canDragWorkflowResource(data.workflow, form.id, canEdit))
                          || (data.type === 'category' && data.groupKey === 'active' && Boolean(data.flowModelClass) && canEdit)
                      }
                    ]"
                    :draggable="(data.workflow && canDragWorkflowResource(data.workflow, form.id, canEdit))
                      || (data.type === 'category' && data.groupKey === 'active' && Boolean(data.flowModelClass) && canEdit)"
                    :title="data.type === 'category' && data.groupKey === 'active' && data.flowModelClass
                      ? `拖拽至画布可添加「${data.flowModelClass}」动态子流程槽位`
                      : (data.workflow ? `${data.label}${data.flowModelClass ? `（类别：${data.flowModelClass}）` : ''}` : data.label)"
                    @dragstart.stop="data.workflow
                      ? drag($event, { kind:'workflow', workflow:data.workflow })
                      : (data.type === 'category' && data.groupKey === 'active' && data.flowModelClass
                        ? drag($event, { kind:'subflow-slot', flowModelClass:data.flowModelClass })
                        : null)"
                    @click="data.workflow && loadWorkflow(data.workflow.id)"
                  >
                    <span class="t-row-left" :title="data.label">
                      <template v-if="data.type === 'group-header'">
                        <i class="group-status-dot" :class="data.groupKey === 'active' ? 'is-active' : 'is-draft'"></i>
                        <span class="t-group-label">{{ data.label }}</span>
                      </template>
                      <span v-else-if="data.type === 'empty-hint'" class="t-empty-label">{{ data.label }}</span>
                      <template v-else-if="data.type === 'category'">
                        <el-icon class="t-icon category-icon" :class="{ 'is-named-class': Boolean(data.flowModelClass) }"><Folder /></el-icon>
                        <span class="t-label category-label">{{ data.label }}</span>
                      </template>
                      <template v-else>
                        <el-icon class="t-icon workflow-icon"><Document /></el-icon>
                        <span class="t-label">{{ data.label }}</span>
                      </template>
                    </span>
                    <div v-if="data.type === 'workflow'" class="t-row-right">
                      <span class="t-badge version-badge">{{ data.versionLabel }}</span>
                      <span class="t-badge" :class="data.status === 'ACTIVE' ? 'is-active' : 'is-draft'">{{ data.statusLabel }}</span>
                    </div>
                    <div v-else-if="data.type === 'category'" class="t-row-right">
                      <span v-if="data.groupKey === 'active' && data.flowModelClass && canEdit" class="t-slot-hint">可拖槽位</span>
                      <span v-if="data.count != null" class="t-badge">{{ data.count }}</span>
                    </div>
                    <div v-else-if="data.count != null" class="t-row-right">
                      <span class="t-badge">{{ data.count }}</span>
                    </div>
                  </div>
                </template>
              </el-tree>
            </div>
            <div v-if="canEdit" class="tree-footer-hint">
              <span>拖类别 → 动态槽位</span>
              <i>·</i>
              <span>拖流程 → 固定子流程</span>
            </div>
          </el-tab-pane>
        </el-tabs>
      </aside>

      <main class="canvas-panel">
        <!-- 顶部信息栏 -->
        <div class="canvas-commandbar">
          <div class="island-left">
            <div class="flow-title-row">
              <strong :class="{ 'is-missing-name': nameMissing }" :title="form.name">{{ form.name || '未命名流程' }}</strong>
              <span class="status-chip" :class="form.status === 'ACTIVE' ? 'is-active' : 'is-draft'">
                <i class="chip-dot"></i>{{ form.status === 'ACTIVE' ? '已启用' : '草稿' }}
              </span>
              <span class="meta-chip version-chip">V{{ form.version }}</span>
              <span v-if="form.flowModelClass" class="meta-chip class-chip" :title="`流程类别：${form.flowModelClass}`">{{ form.flowModelClass }}</span>
              <span v-if="isViewingHistoricalVersion" class="history-tag-mini">历史版本</span>
              <span v-if="validationSummary.errors" class="error-badge">{{ validationSummary.errors }} 项错误</span>
              <span v-if="dirty" class="dirty-mark">未保存</span>
            </div>
          </div>

          <div class="island-right">
            <button type="button" class="btn-aliyun btn-new-flow" title="新建空白流程" @click="create">
              <el-icon><Plus /></el-icon><span>新建</span>
            </button>
            <button type="button" class="btn-aliyun btn-ai-gen" title="用自然语言描述自动生成流程草稿" :disabled="generating || draftSaving || publishSaving || copySaving" @click="generateFromPrompt">{{ generating ? '生成中…' : 'AI 生成' }}</button>
            <button v-if="form.id && !isEditing && !isViewingHistoricalVersion" type="button" class="btn-aliyun btn-edit-flow" @click="startEditing">编辑</button>
            <button v-if="canEdit" type="button" class="btn-aliyun" :disabled="!form.nodesDef.length" @click="clearCanvas">清空</button>

            <span class="cmd-divider" aria-hidden="true"></span>

            <button type="button" class="btn-aliyun" title="静态定义校验与执行路径推演" :disabled="checking || draftSaving || publishSaving || copySaving" @click="runValidation">{{ checking ? '校验中…' : (checkCurrent ? '重新校验' : '校验') }}</button>
            <button type="button" class="btn-aliyun" title="从 JSON 文件导入流程" :disabled="generating || draftSaving || publishSaving || copySaving || checking" @click="triggerImportWorkflow">导入</button>
            <input ref="importFileInput" type="file" accept=".json,application/json" style="display: none" @change="onImportFileChange" />
            <button type="button" class="btn-aliyun" title="导出当前流程为 JSON 文件" :disabled="!form.name" @click="exportWorkflow">导出</button>

            <span class="cmd-divider" aria-hidden="true"></span>

            <button type="button" class="btn-aliyun" :disabled="!canEdit || draftSaving || copySaving" @click="saveDraft">{{ draftSaving ? '保存中…' : '保存草稿' }}</button>
            <button v-if="form.id" type="button" class="btn-aliyun" title="另存为一份独立的新流程" :disabled="copySaving || draftSaving || publishSaving" @click="saveAsNew">{{ copySaving ? '保存中…' : '另存为' }}</button>
            <button type="button" class="btn-aliyun-cta" :disabled="!canPublish || publishSaving || copySaving || checking" @click="publishAndValidate">{{ publishSaving ? '发布中…' : '发布启用' }}</button>
            <button
              v-if="form.id"
              type="button"
              class="btn-link danger"
              :disabled="deleteLoading || draftSaving || publishSaving || copySaving"
              @click="deleteCurrentWorkflow"
            >删除</button>

            <span class="cmd-divider" aria-hidden="true"></span>

            <button
              type="button"
              class="btn-aliyun btn-inspector-toggle"
              :class="{ 'is-open': inspectorOpen }"
              :title="inspectorOpen ? '收起右侧流程属性面板' : '展开右侧流程属性与校验面板'"
              @click="inspectorOpen = !inspectorOpen"
            >
              <span>{{ inspectorOpen ? '收起属性' : '流程属性' }}</span>
              <i v-if="!inspectorOpen && (validationSummary.errors || nameMissing)" class="inspector-dot is-error"></i>
              <i v-else-if="!inspectorOpen && checkPassed" class="inspector-dot is-pass"></i>
            </button>
          </div>
        </div>

        <div
          class="flow-stage"
          :class="{ 'is-json-drop-active': jsonDragActive }"
          @dragenter="onStageDragEnter"
          @dragover.prevent="onStageDragOver"
          @dragleave="onStageDragLeave"
          @drop.prevent="drop"
        >
          <div v-if="jsonDragActive" class="json-drop-overlay">
            <div class="json-drop-card">
              <strong>松开鼠标导入流程 JSON</strong>
              <span>将自动解析节点与连线并在画布中排版显示</span>
            </div>
          </div>
          <div class="canvas-floating-controls">
            <span class="control-bar-label">控制节点</span>
            <div class="control-btn-group">
              <button v-for="item in palette" :key="item.type" class="flow-control-tool" :disabled="!canEdit" :draggable="canEdit" @dragstart="drag($event,{kind:'function',type:item.type})" @click="addResource({kind:'function',type:item.type})"><span class="tool-icon" :class="item.type.toLowerCase()">{{ item.glyph }}</span><span class="tool-name">{{ item.label }}</span></button>
            </div>
            <span class="control-divider" aria-hidden="true"></span>
            <button class="flow-control-tool is-slot-tool" :disabled="!canEdit" :draggable="canEdit" title="添加按类别动态选择的子流程槽位（创建任务时再选择具体子流程）" @dragstart="drag($event,{kind:'subflow-slot'})" @click="addResource({kind:'subflow-slot'})"><span class="tool-icon subflow">❏</span><span class="tool-name">子流程槽位</span></button>
          </div>
          <VueFlow v-model:nodes="flowNodes" v-model:edges="flowEdges" class="workflow-flow" :nodes-draggable="canEdit" :nodes-connectable="canEdit" :min-zoom="0.35" :max-zoom="1.8" :snap-to-grid="false" :edge-types="edgeTypes" :default-edge-options="defaultEdgeOptions" :delete-key-code="null" :fit-view-on-init="true" @connect="connectNodes" @connect-start="beginCanvasConnection" @connect-end="endCanvasConnection" @node-click="selectCanvasNode" @pane-click="clearSelection" @node-drag="snapDraggedNode" @node-drag-stop="onNodeDragStop" @edge-click="selectEdge" @edges-delete="removeDeletedEdges">
            <Background id="grid-lines" variant="dots" pattern-color="#cbd5e1" :gap="18" :size="1.2" />
            <Controls position="bottom-left" :show-interactive="true" :show-zoom="true" :show-fit-view="true">
              <ControlButton title="按执行关系从左向右自动布局" @click="autoLayout">
                <el-icon class="auto-layout-icon"><Grid /></el-icon>
              </ControlButton>
            </Controls>
            <template #node-workflow="slotProps">
              <WorkflowCanvasNode :node="nodeByName(slotProps.data.nodeName)" :selected="slotProps.selected" :issues="nodeIssues(slotProps.data.nodeName)" :device-model-name="modelById(nodeByName(slotProps.data.nodeName)?.deviceModelId)?.modelName || ''" :subflow-label="subflowLabelForCanvasNode(slotProps.data.nodeName)" :device-capabilities="capabilitiesForCanvasNode(slotProps.data.nodeName)" :overlay="designerOverlayForNode(slotProps.data.nodeName)" :hide-port-tooltips="connectionInProgress" />
            </template>
            <template #edge-workflow="edgeProps">
              <WorkflowCanvasEdge v-bind="edgeProps" :hide-tooltips="connectionInProgress" />
            </template>
          </VueFlow>
          <section v-if="!flowNodes.length" class="empty-workbench">
            <div class="empty-head"><span>01</span><div><strong>建立流程骨架</strong><small>一个可执行流程从开始节点进入，在结束节点退出；也可直接将流程 .json 文件拖入画布导入</small></div></div>
            <div class="quick-start single-action">
              <button :disabled="!canEdit" @click.stop="addResource({kind:'function',type:'START'})"><b>▶</b><span>添加开始节点</span></button>
            </div>
          </section>
        </div>

        <footer class="canvas-statusbar">
          <span><i class="legend-line workflow"></i>执行流</span>
          <span><i class="legend-line data"></i>数据流</span>
          <span class="status-grow">{{ form.nodesDef.length }} 节点 · {{ nodeConnections.length }} 连接 · 拖动节点连接点建立关系</span>
          <span><i class="status-dot"></i>布局保存在当前浏览器</span>
        </footer>
      </main>
      <aside v-show="inspectorOpen" class="inspector-panel workflow-overview-panel">
        <div class="panel-titlebar inspector-titlebar">
          <div class="overview-title-wrap">
            <strong>流程属性</strong>
            <span class="overview-status-tag" :class="form.status === 'ACTIVE' ? 'is-active' : 'is-draft'">
              {{ form.status === 'ACTIVE' ? '已启用' : '草稿' }} V{{ form.version || 1 }}
            </span>
          </div>
          <button type="button" class="inspector-close-btn" title="收起流程属性" @click="inspectorOpen = false">×</button>
        </div>

        <div v-if="currentVersionHistory.length > 1" class="overview-version-bar">
          <span class="version-bar-label">版本记录</span>
          <el-select
            :model-value="form.id"
            size="small"
            class="version-history-select"
            @change="switchWorkflowVersion"
          >
            <el-option
              v-for="(ver, idx) in currentVersionHistory"
              :key="ver.id"
              :label="`V${ver.version || 1} · ${workflowStatusLabel(ver.status)}${idx === 0 ? ' (最新)' : ''}`"
              :value="ver.id"
            />
          </el-select>
          <button
            v-if="isViewingHistoricalVersion"
            type="button"
            class="history-latest-btn"
            @click="switchWorkflowVersion(currentVersionHistory[0].id)"
          >回最新</button>
        </div>

        <div class="inspector-scroll">
          <section class="overview-view">
            <div class="overview-section">
              <button type="button" class="fold-row" :class="{ open: basicConfigOpen }" @click="basicConfigOpen = !basicConfigOpen">
                <span class="fold-left">
                  <span class="fold-chev">▶</span>
                  <strong>基本配置</strong>
                </span>
                <span class="fold-meta" :class="{ 'is-warning': nameMissing }">{{ basicConfigOpen ? (canEdit ? '可编辑' : '只读模式') : (form.name || '未命名流程') }}</span>
              </button>
              <div v-if="basicConfigOpen" class="identity-block">
                <div class="prop-field">
                  <div class="prop-field-head">
                    <label>流程名称</label>
                    <span class="prop-required">必填</span>
                  </div>
                  <input
                    ref="nameInput"
                    class="id-name"
                    :class="{ 'is-invalid': nameMissing }"
                    :value="form.name"
                    :disabled="!canEdit"
                    maxlength="80"
                    placeholder="输入简洁明确的流程名称"
                    @input="onNameInput"
                  />
                  <p v-if="nameMissing" class="name-missing-hint">请填写流程名称后再保存或发布。</p>
                </div>

                <div class="prop-field">
                  <div class="prop-field-head">
                    <label>流程类别</label>
                    <span class="prop-optional">选填 · 用于分组与动态槽位</span>
                  </div>
                  <el-autocomplete
                    :model-value="form.flowModelClass || ''"
                    size="small"
                    :fetch-suggestions="queryFlowClasses"
                    :trigger-on-focus="true"
                    clearable
                    maxlength="60"
                    :disabled="!canEdit"
                    placeholder="直接输入或选择，如：拿取石英管"
                    class="flow-class-select"
                    @update:model-value="onFlowClassChange"
                    @select="item => onFlowClassChange(item?.value)"
                  />
                </div>

                <div class="prop-field">
                  <div class="prop-field-head">
                    <label>流程说明</label>
                    <span class="prop-optional">选填</span>
                  </div>
                  <textarea
                    class="id-desc"
                    :value="form.description"
                    :disabled="!canEdit"
                    maxlength="500"
                    rows="3"
                    placeholder="说明适用场景、前置条件或注意事项"
                    @input="onDescriptionInput"
                  />
                </div>
              </div>
            </div>

            <div class="overview-section check-overview-section">
              <button type="button" class="fold-row" :class="{ open: checkSectionOpen }" @click="checkSectionOpen = !checkSectionOpen">
                <span class="fold-left">
                  <span class="fold-chev">▶</span>
                  <strong>流程完整性校验</strong>
                </span>
                <span class="fold-right">
                  <span :class="checkBadgeClass">{{ checkBadgeText }}</span>
                </span>
              </button>

              <div v-if="checkSectionOpen" class="check-body">
                <div v-if="checking" class="check-progress">
                  <div class="check-spinner"></div>
                  <div class="check-phase">{{ checkPhase === 'walk' ? '正在执行链路推演' : '正在流程定义校验' }}</div>
                  <div class="check-item">{{ checkPhase === 'walk' ? '沿控制路径依次探测设备节点与执行连通性' : '静态编译节点、连线、变量绑定与模型能力引用' }}</div>
                </div>

                <div class="check-tree">
                  <!-- 阶段一：流程定义校验 -->
                  <div class="check-child" :class="{ 'is-running': checking && checkPhase !== 'walk' }">
                    <button
                      type="button"
                      class="fold-row"
                      :class="{ open: structureExpanded }"
                      @click="toggleStructureFold"
                    >
                      <span class="fold-left">
                        <span class="fold-chev">▶</span>
                        <strong>流程定义校验</strong>
                      </span>
                      <span class="fold-right">
                        <span :class="definitionBadgeClass">{{ definitionBadgeText }}</span>
                      </span>
                    </button>
                    <div v-if="structureExpanded" class="check-panel">
                      <div v-if="checking && checkPhase !== 'walk'" class="check-idle">正在校验流程定义…</div>
                      <div v-else-if="!checkCurrent" class="check-idle">尚未校验，点击顶部「校验」开始验证</div>
                      <template v-else>
                        <div v-if="lastCheck?.definitionPassed" class="check-pass-list">
                          <div class="check-pass-item"><span class="dot"></span>节点、控制连线与拓扑可编译</div>
                          <div class="check-pass-item"><span class="dot"></span>端口已绑定内部变量，数据连线类型一致</div>
                          <div class="check-pass-item"><span class="dot"></span>触发器条件引用本节点变量或系统标识</div>
                          <div class="check-pass-item"><span class="dot"></span>设备模型、能力与子流程引用有效</div>
                        </div>
                        <div v-if="structureCheckIssues.length" class="issue-list">
                          <button
                            v-for="issue in structureCheckIssues"
                            :key="issue.code"
                            :class="issue.severity"
                            @click="focusValidationIssue(issue)"
                          >
                            <b>{{ issue.severity === 'error' ? '错误' : '提醒' }}</b>
                            <span>
                              <strong>{{ issue.title }}</strong>
                              <small>{{ issue.detail }}</small>
                            </span>
                            <i>›</i>
                          </button>
                        </div>
                      </template>
                    </div>
                  </div>

                  <!-- 阶段二：执行链路推演 -->
                  <div class="check-child" :class="{ 'is-running': checking && checkPhase === 'walk' }">
                    <button
                      type="button"
                      class="fold-row"
                      :class="{ open: walkExpanded }"
                      @click="toggleWalkFold"
                    >
                      <span class="fold-left">
                        <span class="fold-chev">▶</span>
                        <strong>执行链路推演</strong>
                      </span>
                      <span class="fold-right">
                        <span :class="walkBadgeClass">{{ walkBadgeText }}</span>
                      </span>
                    </button>
                    <div v-if="walkExpanded" class="check-panel">
                      <div v-if="checking && checkPhase === 'walk'" class="check-idle">正在探测设备节点…</div>
                      <div v-else-if="!checkCurrent" class="check-idle">尚未校验</div>
                      <div v-else-if="!lastCheck?.definitionPassed" class="check-idle">流程定义校验通过后将自动开始执行推演。</div>
                      <template v-else>
                        <div v-if="lastSimulationReport?.issues?.length" class="issue-list">
                          <button
                            v-for="(issue, index) in lastSimulationReport.issues"
                            :key="(issue.code || 'sim') + index"
                            :class="issue.blocking ? 'error' : 'warning'"
                            type="button"
                            @click="focusSimulationIssue(issue)"
                          >
                            <b>{{ issue.blocking ? '阻断节点' : '预期失败' }}</b>
                            <span>
                              <strong>{{ issue.code }}</strong>
                              <small>{{ issue.message }}</small>
                              <i v-if="issue.suggestion">{{ issue.suggestion }}</i>
                            </span>
                            <span class="sim-jump-arrow">›</span>
                          </button>
                        </div>
                        <div v-if="simulationRoutes.length" class="sim-routes">
                          <div class="sim-routes-title">结构路径覆盖 ({{ simulationRoutes.length }} 条)</div>
                          <button
                            v-for="(route, index) in simulationRoutes"
                            :key="'route-' + index"
                            type="button"
                            class="sim-route"
                            :class="{ failed: !lastCheck?.walkable || isExpectedFailurePath(route) }"
                          >
                            <span class="sim-route-label">{{ isExpectedFailurePath(route) ? '预期失败路径' : lastCheck?.walkable ? '到达 END 的路径' : '未完成路径' }}</span>
                            <span class="sim-route-nodes">
                              <template v-for="(name, nodeIndex) in route" :key="name + nodeIndex">
                                <span class="sim-node" :class="{ 'is-end': nodeIndex === route.length - 1 }" @click="openNodeDrawer(name)">{{ name }}</span>
                                <span v-if="nodeIndex < route.length - 1" class="sim-arrow">→</span>
                              </template>
                            </span>
                          </button>
                        </div>
                        <div v-if="lastCheck?.walkable && lastSimulationReport?.expectedFailurePaths?.length" class="check-idle">完整性校验通过：所有推演路径均到达 END 或明确的失败终点。失败终点仍表示该模拟路径执行失败。</div>
                        <div v-else-if="!simulationRoutes.length && lastCheck?.walkable" class="check-idle">结构检查通过：可达路径已覆盖，设备节点的临时探测已通过；这不代表运行时条件分支的场景结果。</div>
                      </template>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </section>
        </div>
      </aside>
    </div>
    <el-drawer v-model="elementDrawerVisible" :with-header="false" class="workflow-element-drawer" size="600px" append-to-body @closed="clearElementSelection">
      <div class="workflow-element-drawer-body">
        <WorkflowNodeInspector v-if="selectedNode" :visible="elementDrawerVisible" :node="selectedNode" :readonly="!canEdit" :protocol-metadata="protocolMetadata" :errors="selectedNodeIssues" :device-capabilities="selectedDeviceModel?.capabilities || []" :device-instances="selectedDeviceInstances" :workflow-classes="workflowClasses" :active-workflows="latestActiveWorkflows" :device-attributes="selectedDeviceModel?.attributes || []" :device-state-regions="selectedDeviceModel?.opState?.regions || []" :interface-connections="form.interfaceConnections" :port-connections="form.portConnections" :contract-ready="contractReady" @close="closeElementDrawer" @rename="renameSelectedNode" @update:node="replaceSelectedNode" @update:interface-connections="replaceInterfaceConnections" @update:port-connections="replacePortConnections" @remove-port-request="confirmRemovePort" @remove-node="removeSelectedNode" />
        <section v-else-if="selectedEdge" class="edge-view">
          <div class="connection-type" :class="selectedEdgeDetails.kind.toLowerCase()"><span>{{ selectedEdgeDetails.kind === 'PORT' ? '数据流' : '执行流' }}</span><b>{{ selectedEdgeDetails.title }}</b></div>
          <dl class="property-list">
            <div v-for="row in selectedEdgeDetails.rows" :key="row.label"><dt>{{ row.label }}</dt><dd>{{ row.value }}</dd></div>
          </dl>
          <button v-if="canEdit" type="button" class="wide-action btn-link danger" @click="deleteSelectedEdge">删除该连接</button>
        </section>
      </div>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, markRaw, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import axios from 'axios'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Document, Folder, Grid, Plus } from '@element-plus/icons-vue'
import { VueFlow, useVueFlow } from '@vue-flow/core'
import { Background } from '@vue-flow/background'
import { Controls, ControlButton } from '@vue-flow/controls'
import '@vue-flow/core/dist/style.css'
import '@vue-flow/core/dist/theme-default.css'
import '@vue-flow/controls/dist/style.css'
import {
  buildFlowEdges,
  buildFlowNodes,
  buildWorkflowAutoLayout,
  createCanvasConnection,
  layoutKey,
  removeCanvasEdge,
  renameNodeConnections,
  serializeLayout,
  unwrapStoredLayout,
  wrapStoredLayout,
  snapWorkflowNodePosition,
  formatWorkflowTriggerText,
  workflowPortValueSummary,
  parseHandleId,
} from '../../../utils/workflowCanvas.js'
import WorkflowCanvasNode from './components/WorkflowCanvasNode.vue'
import WorkflowCanvasEdge from './components/WorkflowCanvasEdge.vue'
import WorkflowNodeInspector from './components/WorkflowNodeInspector.vue'
import { invalidateFrontendContractMetadata, loadFrontendContractMetadata } from '../../../services/frontendContractMetadata.js'
import { workflowApi } from '../../../services/workflowApi.js'
import { adoptPreparedWorkflow, indexWorkflowIssues, parseImportedWorkflowJson, toDesignerWorkflow, toWorkflowModelDocument, workflowModelName } from '../../../utils/workflowAuthoring.js'
import { analyzeWorkflowGraph } from '../../../utils/workflowGraph.js'
import { configureWorkflowNodeTemplates, createDeviceNode, createFunctionNode, createSubflowNode, createSubflowSlotNode, rehydrateWorkflowNodes, removePort, validateNodeDefinition } from '../../../utils/workflowNodeDefinition.js'
import { canDragWorkflowResource, canPublishWorkflow, clearWorkflowCanvas, isActiveWorkflow, latestWorkflowVersions, workflowCheckFingerprint, workflowLibraryGroups, workflowNodeConnectionIssues, workflowStatusLabel, workflowSuccessorConflict, workflowUnconnectedPortIssues, workflowVersionHistory, workflowVersionLabel } from '../../../utils/workflowDesignerRules.js'

type NodeDefinition = Record<string, any>
type FlowNode = Record<string, any>
type FlowEdge = Record<string, any>
type ValidationIssue = { code:string, severity:'error'|'warning', scope:'flow'|'node', title:string, detail:string, nodeName?:string, path?:string }

const route = useRoute()
const tab = ref('devices')
const workflows = ref<any[]>([])
const models = ref<any[]>([])
const deviceInstances = ref<any[]>([])
const categories = ref<any[]>([])
const draftSaving = ref(false)
const publishSaving = ref(false)
const copySaving = ref(false)
const validating = ref(false)
const simulating = ref(false)
const checkPhase = ref<'structure' | 'walk'>('structure')
const lastCheck = ref<{
  fingerprint: string
  definitionPassed: boolean
  issues: any[]
  simulationReport: any | null
  walkable: boolean
} | null>(null)
const basicConfigOpen = ref(true)
const checkSectionOpen = ref(true)
const structureExpanded = ref(false)
const walkExpanded = ref(false)
const lastSimulationReport = computed(() => lastCheck.value?.simulationReport || null)
const simulationRoutes = computed(() => {
  const report = lastSimulationReport.value
  if (!report) return []
  if (Array.isArray(report.paths) && report.paths.length) return report.paths
  if (Array.isArray(report.pathTaken) && report.pathTaken.length) return [report.pathTaken]
  return []
})
const isExpectedFailurePath = (route: string[]) => {
  const failurePaths = lastSimulationReport.value?.expectedFailurePaths || []
  return failurePaths.some((failurePath: string[]) => JSON.stringify(failurePath) === JSON.stringify(route))
}
const deleteLoading = ref(false)
const generating = ref(false)
const resourceKeyword = ref('')
const contractReady = ref(false)
const contractError = ref('')
const protocolMetadata = ref<Record<string, any>>({})
const isEditing = ref(true)
const openedWorkflowId = ref<number | null>(null)
const dirty = ref(false)
const inspectorOpen = ref(false)
const elementDrawerVisible = ref(false)
const selectedNodeName = ref('')
const selectedEdgeId = ref('')
const connectionInProgress = ref(false)
const flowNodes = ref<FlowNode[]>([])
const flowEdges = ref<FlowEdge[]>([])
const draftLayoutKey = ref(newDraftKey())
let workflowListPromise: Promise<void> | null = null
let contractInitializationPromise: Promise<void> | null = null
const { screenToFlowCoordinate, fitView, updateNodeInternals } = useVueFlow()
const workflowIssueIndex = ref(indexWorkflowIssues())

const empty = () => ({ id:null as number | null, name:'', flowModelClass:'', description:'', version:1, status:'DRAFT', nodesDef:[] as NodeDefinition[], interfaceConnections:[] as any[], portConnections:[] as any[] })
const form = reactive<any>(empty())
const nameInput = ref<HTMLInputElement | null>(null)
const importFileInput = ref<HTMLInputElement | null>(null)
const jsonDragActive = ref(false)
const nameMissing = computed(() => !String(form.name || '').trim())
const palette = [
  { type:'START', label:'开始', glyph:'▶', description:'流程入口' },
  { type:'END', label:'结束', glyph:'■', description:'流程终点' },
  { type:'BRANCH', label:'分支', glyph:'◇', description:'条件路由' },
  { type:'AGGREGATE', label:'汇聚', glyph:'◆', description:'合并路径' }
]
const defaultEdgeOptions = { type:'workflow', markerEnd:'arrowclosed', style:{ stroke:'#7c93b8', strokeWidth:1.8 } }
const edgeTypes = { workflow: markRaw(WorkflowCanvasEdge) }
const currentVersionHistory = computed(() => workflowVersionHistory(workflows.value, form.id))
const isViewingHistoricalVersion = computed(() =>
  currentVersionHistory.value.length > 1 && Number(currentVersionHistory.value[0]?.id) !== Number(form.id)
)
const canEdit = computed(() => contractReady.value && isEditing.value && !isViewingHistoricalVersion.value)

async function switchWorkflowVersion(targetId: number | null) {
  if (!targetId || Number(targetId) === Number(form.id)) return
  await loadWorkflow(Number(targetId))
}
const checking = computed(() => validating.value || simulating.value)
const checkFingerprint = computed(() => workflowCheckFingerprint(form))
const checkCurrent = computed(() => !!lastCheck.value && lastCheck.value.fingerprint === checkFingerprint.value)
const checkPassed = computed(() => !!lastCheck.value && checkCurrent.value && lastCheck.value.definitionPassed && lastCheck.value.walkable)
const canPublish = computed(() => canPublishWorkflow(form, { contractReady: contractReady.value, isEditing: isEditing.value }) && checkPassed.value)
const structureCheckIssues = computed<ValidationIssue[]>(() => {
  if (!lastCheck.value) return []
  return (lastCheck.value.issues || []).map((issue: any, index: number) => ({
    code: `server-${issue.code || index}-${issue.path || issue.elementId || 'workflow'}`,
    severity: issue.blocking ? 'error' : 'warning',
    scope: nodeNameForIssue(issue) ? 'node' : 'flow',
    title: serverIssueTitle(issue),
    detail: [issue.message, issue.suggestion].filter(Boolean).join('。'),
    nodeName: nodeNameForIssue(issue),
    path: issue.path,
  }))
})
const checkBadgeText = computed(() => {
  if (checking.value) return '校验中'
  if (!checkCurrent.value) return '未校验'
  if (!lastCheck.value?.definitionPassed || !lastCheck.value?.walkable) return '未通过'
  return '已通过'
})
const checkBadgeClass = computed(() => {
  if (checking.value) return 'validation-badge-run'
  if (!checkCurrent.value) return 'validation-badge-idle'
  if (!lastCheck.value?.definitionPassed || !lastCheck.value?.walkable) return 'validation-badge-error'
  return 'validation-badge-pass'
})
const definitionBadgeText = computed(() => {
  if (checking.value && checkPhase.value !== 'walk') return '校验中'
  if (checking.value && checkPhase.value === 'walk') return '已通过'
  if (!checkCurrent.value) return '未开始'
  return lastCheck.value?.definitionPassed ? '已通过' : '未通过'
})
const definitionBadgeClass = computed(() => {
  if (checking.value && checkPhase.value !== 'walk') return 'validation-badge-run'
  if (checking.value && checkPhase.value === 'walk') return 'validation-badge-pass'
  if (!checkCurrent.value) return 'validation-badge-idle'
  return lastCheck.value?.definitionPassed ? 'validation-badge-pass' : 'validation-badge-error'
})
const walkBadgeText = computed(() => {
  if (checking.value && checkPhase.value !== 'walk') return '等待中'
  if (checking.value && checkPhase.value === 'walk') return '推演中'
  if (!checkCurrent.value || !lastCheck.value?.definitionPassed) return '未开始'
  return lastCheck.value.walkable ? '已通过' : '未通过'
})
const walkBadgeClass = computed(() => {
  if (checking.value && checkPhase.value === 'walk') return 'validation-badge-run'
  if (!checkCurrent.value || !lastCheck.value?.definitionPassed) return 'validation-badge-idle'
  return lastCheck.value.walkable ? 'validation-badge-pass' : 'validation-badge-error'
})

const selectedNode = computed(() => nodeByName(selectedNodeName.value))
const selectedDeviceModel = computed(() => selectedNode.value?.nodeType === 'DEV_NODE' ? modelById(selectedNode.value.deviceModelId) : null)
const selectedDeviceInstances = computed(() => {
  if (selectedNode.value?.nodeType !== 'DEV_NODE' || selectedNode.value.deviceModelId == null) return []
  const modelId = Number(selectedNode.value.deviceModelId)
  return deviceInstances.value.filter((inst: any) =>
    Number(inst.deviceModelId ?? inst.modelId) === modelId
    && String(inst.instanceKind || 'PHYSICAL').toUpperCase() !== 'VIRTUAL',
  )
})
const selectedNodeIssues = computed(() => nodeValidationIssues.value
  .filter(issue => issue.nodeName === selectedNode.value?.name && issue.severity !== 'warning')
  .map(issue => ({ path:issue.path, title:stripNodeName(issue.title, issue.nodeName), message:issue.detail, nodeName:issue.nodeName })))
const nodeConnections = computed(() => [
  ...form.interfaceConnections.filter((item:any) => item.connectionType === 'NODE_TO_NODE'),
  ...form.portConnections
])
const executionConnections = computed(() => form.interfaceConnections.filter((item:any) => item.connectionType === 'NODE_TO_NODE'))
const executionConnectionCount = computed(() => executionConnections.value.length)
const deviceNodeCount = computed(() => form.nodesDef.filter((node:any) => node.nodeType === 'DEV_NODE').length)
const hasSingleStartEnd = computed(() => form.nodesDef.filter((node:any) => node.functionType === 'START').length === 1 && form.nodesDef.filter((node:any) => node.functionType === 'END').length === 1)
const selectedEdge = computed(() => flowEdges.value.find(edge => edge.id === selectedEdgeId.value) || null)
const selectedInterfaceConnection = computed(() => {
  const edge = selectedEdge.value
  if (!edge || edge.data?.connectionKind === 'PORT') return null
  const source = editorNodeName(edge.source)
  const target = editorNodeName(edge.target)
  const sourceInterface = safeParseHandle(edge.sourceHandle).name
  const targetInterface = safeParseHandle(edge.targetHandle).name
  return executionConnections.value.find((connection:any) =>
    connection.source?.nodeName === source && connection.source?.interfaceName === sourceInterface
    && connection.target?.nodeName === target && connection.target?.interfaceName === targetInterface) || null
})
const selectedEdgeDetails = computed(() => {
  const edge = selectedEdge.value
  if (!edge) return { kind: 'INTERFACE', title: '-', rows: [] }
  const sourceName = editorNodeName(edge.source)
  const targetName = editorNodeName(edge.target)
  const sourceHandle = safeParseHandle(edge.sourceHandle)
  const targetHandle = safeParseHandle(edge.targetHandle)
  const sourceNode = nodeByName(sourceName)
  const targetNode = nodeByName(targetName)
  if (edge.data?.connectionKind === 'PORT') {
    const source = workflowPortValueSummary(sourceNode, sourceHandle.name)
    const target = workflowPortValueSummary(targetNode, targetHandle.name)
    return {
      kind: 'PORT',
      title: `${sourceName} → ${targetName}`,
      rows: [
        { label: '源端口', value: `${source.portName} · ${source.variableName} = ${source.value}` },
        { label: '目标端口', value: `${target.portName} · ${target.variableName} = ${target.value}` },
      ],
    }
  }
  const sourceInterface = (sourceNode?.interfaces || []).find((item: any) => item.name === sourceHandle.name) || {}
  return {
    kind: 'INTERFACE',
    title: `${sourceName} → ${targetName}`,
    rows: [
      { label: '源接口', value: sourceHandle.name || '-' },
      { label: '目标接口', value: targetHandle.name || '-' },
      { label: '触发条件', value: formatWorkflowTriggerText(sourceInterface) || '未配置触发条件' },
    ],
  }
})
const backendValidationIssues = computed<ValidationIssue[]>(() => serverValidationIssues())
const nodeValidationIssues = computed<ValidationIssue[]>(() => [
  ...buildNodeValidationIssues(),
  ...backendValidationIssues.value.filter(issue => issue.scope === 'node'),
])
const flowValidationIssues = computed<ValidationIssue[]>(() => [
  ...buildFlowValidationIssues(),
  ...backendValidationIssues.value.filter(issue => issue.scope === 'flow'),
])
const workflowValidationIssues = computed<ValidationIssue[]>(() => [...flowValidationIssues.value, ...nodeValidationIssues.value])
const validationSummary = computed(() => {
  const counted = workflowValidationIssues.value.filter(issue => issue.scope !== 'flow' || String(issue.code).startsWith('server-'))
  return {
    errors: counted.filter(issue => issue.severity === 'error').length,
    warnings: counted.filter(issue => issue.severity === 'warning').length,
  }
})
const deviceTree = computed(() => {
  const map = new Map<any, any>()
  categories.value.forEach((category:any) => map.set(category.id || category.categoryId, { key:'c-'+(category.id || category.categoryId), kind:'category', type:'category', label:category.categoryName || category.name, children:[] }))
  const roots:any[] = []
  map.forEach((item:any) => {
    const raw = categories.value.find((category:any) => 'c-'+(category.id || category.categoryId) === item.key)
    const parent = map.get(raw?.parentCategoryId)
    ;(parent ? parent.children : roots).push(item)
  })
  models.value.forEach((model:any) => {
    const category = map.get(model.categoryId)
    const parent = category ? category.children : roots
    parent.push({
      key:'m-'+model.id,
      kind:'model',
      type:'model',
      label:model.modelName,
      model,
    })
  })
  const withCounts = (nodes:any[]):any[] => nodes.map(node => {
    if (node.kind !== 'category') return node
    const children = withCounts(node.children || [])
    return { ...node, children, count: children.reduce((total:number, child:any) => total + (child.kind === 'model' ? 1 : Number(child.count || 0)), 0) }
  })
  return withCounts(roots)
})

const filteredDeviceTree = computed(() => {
  const keyword = resourceKeyword.value.trim().toLowerCase()
  if (!keyword) return deviceTree.value
  const filter = (items:any[]):any[] => items.map(item => {
    const children = filter(item.children || [])
    return item.label?.toLowerCase().includes(keyword) || children.length ? { ...item, children } : null
  }).filter(Boolean)
  return filter(deviceTree.value)
})

const workflowClasses = computed<string[]>(() => {
  const set = new Set<string>()
  for (const w of workflows.value) {
    const cls = String(w?.flowModelClass || '').trim()
    if (cls) set.add(cls)
  }
  const currentCls = String(form.flowModelClass || '').trim()
  if (currentCls) set.add(currentCls)
  return Array.from(set).sort((a, b) => a.localeCompare(b, 'zh-CN'))
})

const latestActiveWorkflows = computed(() =>
  latestWorkflowVersions(workflows.value).filter(item => isActiveWorkflow(item) && Number(item.id) !== Number(form.id))
)

const filteredWorkflows = computed(() => {
  const keyword = resourceKeyword.value.trim().toLowerCase()
  return workflows.value.filter(item => !keyword
    || workflowModelName(item).toLowerCase().includes(keyword)
    || String(item.flowModelClass || '').toLowerCase().includes(keyword)
    || item.description?.toLowerCase().includes(keyword))
})

const workflowTree = computed(() => workflowLibraryGroups(filteredWorkflows.value).map(group => {
  if (!group.children.length) {
    return {
      key: `workflow-group-${group.key}`,
      label: group.label,
      type: 'group-header',
      groupKey: group.key,
      count: 0,
      children: [{
        key: `workflow-empty-${group.key}`,
        type: 'empty-hint',
        label: group.key === 'active' ? '暂无已启用流程' : '暂无草稿流程',
      }],
    }
  }
  const byClass = new Map<string, any[]>()
  for (const item of group.children) {
    const cls = String(item.flowModelClass || '').trim()
    if (!byClass.has(cls)) byClass.set(cls, [])
    byClass.get(cls)!.push(item)
  }
  const classKeys = Array.from(byClass.keys()).sort((a, b) => {
    if (!a && !b) return 0
    if (!a) return 1
    if (!b) return -1
    return a.localeCompare(b, 'zh-CN')
  })
  const categoryNodes = classKeys.map(cls => {
    const items = byClass.get(cls) || []
    return {
      key: `workflow-cat-${group.key}-${cls || '__uncategorized__'}`,
      label: cls || '未分类',
      type: 'category',
      groupKey: group.key,
      flowModelClass: cls,
      count: items.length,
      children: items.map(item => ({
        key: `workflow-${item.id}`,
        label: workflowModelName(item),
        type: 'workflow',
        workflow: item,
        flowModelClass: cls,
        status: item.status,
        versionLabel: workflowVersionLabel(item),
        statusLabel: workflowStatusLabel(item.status),
      })),
    }
  })
  return {
    key: `workflow-group-${group.key}`,
    label: group.label,
    type: 'group-header',
    groupKey: group.key,
    count: group.children.length,
    children: categoryNodes,
  }
}))

function queryFlowClasses(queryString: string, cb: (results: Array<{ value: string }>) => void) {
  const q = String(queryString || '').trim().toLowerCase()
  const list = workflowClasses.value
    .filter(cls => !q || cls.toLowerCase().includes(q))
    .map(cls => ({ value: cls }))
  cb(list)
}

function newDraftKey() {
  return 'draft-'+Date.now()+'-'+Math.random().toString(36).slice(2, 8)
}

function markDirty(options: { semantic?: boolean } = {}) {
  if (!canEdit.value) return
  dirty.value = true
  if (options.semantic !== false) setWorkflowIssues()
}

function onNameInput(event: Event) {
  form.name = (event.target as HTMLInputElement).value
  markDirty()
}

function onFlowClassChange(value: unknown) {
  form.flowModelClass = value == null ? '' : String(value)
  markDirty()
}

function onDescriptionInput(event: Event) {
  form.description = (event.target as HTMLTextAreaElement).value
  markDirty({ semantic: false })
}

function clearCheck() {
  lastCheck.value = null
  structureExpanded.value = false
  walkExpanded.value = false
}

function startEditing() { isEditing.value = true }

async function deleteCurrentWorkflow() {
  const workflowId = Number(form.id)
  if (!Number.isInteger(workflowId) || workflowId <= 0 || deleteLoading.value) return
  const workflowName = form.name || `流程 ${workflowId}`
  try {
    await ElMessageBox.confirm(
      `确认删除流程“${workflowName}”？删除流程后无法恢复。`,
      '删除流程',
      { type:'warning', confirmButtonText:'确认删除', cancelButtonText:'取消' },
    )
  } catch {
    return
  }

  deleteLoading.value = true
  try {
    const response = await workflowApi.delete(workflowId)
    if (!response.data?.success) throw Error(response.data?.message || '删除流程失败')
    localStorage.removeItem(layoutKey(workflowId))
    draftLayoutKey.value = newDraftKey()
    reset(empty())
    isEditing.value = true
    ElMessage.success('流程已删除')
    try {
      await loadList()
    } catch (refreshError:any) {
      ElMessage.warning(refreshError.message || '流程已删除，但流程库刷新失败')
    }
  } catch (error:any) {
    ElMessage.error(error.response?.data?.message || error.message || '删除流程失败')
  } finally {
    deleteLoading.value = false
  }
}

async function clearCanvas() {
  if (!canEdit.value || !form.nodesDef.length) return
  try {
    await ElMessageBox.confirm('只清空画布中的节点和连线，流程名称与描述会保留。保存前不会影响数据库。', '清空画布', { type:'warning', confirmButtonText:'确认清空', cancelButtonText:'取消' })
  } catch { return }
  Object.assign(form, clearWorkflowCanvas(form))
  closeElementDrawer()
  flowNodes.value = []
  flowEdges.value = []
  markDirty()
}

function editorNodeName(value:any) {
  return decodeURIComponent(String(value || '').replace(/^workflow-node:/, '')) || '-'
}

function editorHandleName(value:any) {
  const raw = String(value || '')
  return raw.includes(':') ? raw.slice(raw.indexOf(':') + 1) : raw || '-'
}

function safeParseHandle(value:any) {
  try {
    return parseHandleId(value)
  } catch {
    return { kind: 'INTERFACE', name: editorHandleName(value) }
  }
}

function nodeBusinessLabel(node:any) {
  if (node.nodeType === 'DEV_NODE') return '设备能力调用'
  if (node.nodeType === 'SUBFLOW_NODE') return '子流程调用'
  return ({ START:'流程入口', END:'流程出口', BRANCH:'条件路由', AGGREGATE:'多路汇聚' } as Record<string,string>)[node.functionType] || '功能节点'
}

function buildNodeValidationIssues():ValidationIssue[] {
  const issues:ValidationIssue[] = []
  form.nodesDef.forEach((node:any) => {
    const deviceModel = modelById(node.deviceModelId)
    validateNodeDefinition(node, { deviceModel, deviceAttributes:deviceModel?.attributes || [] }).forEach((issue:any, index:number) => issues.push({
      code:`node-${node.name}-${issue.path || index}`,
      severity:'error',
      scope:'node',
      title:`${node.name}：${nodeIssueTitle(issue.path)}`,
      detail:issue.message,
      nodeName:node.name,
      path:issue.path
    }))
  })
  workflowUnconnectedPortIssues(form.nodesDef, form.portConnections).forEach((issue:any) => issues.push({
    ...issue,
    severity:'warning',
    scope:'node',
    title:`${issue.nodeName}：${issue.title}`,
  }))
  return issues
}

function buildFlowValidationIssues():ValidationIssue[] {
  const issues:ValidationIssue[] = []
  const push = (issue:ValidationIssue) => issues.push(issue)
  if (!String(form.name || '').trim()) push({ code:'flow-name', severity:'error', scope:'flow', title:'未填写流程名称', detail:'请填写用于任务创建和识别的流程名称。' })
  if (!form.nodesDef.length) push({ code:'flow-empty', severity:'error', scope:'flow', title:'流程中没有节点', detail:'请先添加开始节点和结束节点。' })

  const starts = form.nodesDef.filter((node:any) => node.functionType === 'START')
  const ends = form.nodesDef.filter((node:any) => node.functionType === 'END')
  if (starts.length !== 1) push({ code:'start-count', severity:'error', scope:'flow', title:starts.length ? '开始节点过多' : '缺少开始节点', detail:starts.length ? `当前有 ${starts.length} 个开始节点，请仅保留一个。` : '请添加一个开始节点。' })
  if (ends.length !== 1) push({ code:'end-count', severity:'error', scope:'flow', title:ends.length ? '结束节点过多' : '缺少结束节点', detail:ends.length ? `当前有 ${ends.length} 个结束节点，请仅保留一个。` : '请添加一个结束节点。' })

  const nodeNames = new Set(form.nodesDef.map((node:any) => node.name))
  executionConnections.value.forEach((connection:any, index:number) => {
    const source = connection.source?.nodeName
    const target = connection.target?.nodeName
    if (!nodeNames.has(source) || !nodeNames.has(target)) {
      push({ code:`dangling-${index}`, severity:'error', scope:'flow', title:'存在失效连接', detail:'请删除该连接，或重新连接有效节点。' })
      return
    }
  })

  workflowNodeConnectionIssues(form.nodesDef, executionConnections.value).forEach((issue:any) => push({
    ...issue,
    severity:'error',
    scope:'flow',
    title:`${issue.nodeName}：${issue.title}`,
  }))

  analyzeWorkflowGraph(form.nodesDef, executionConnections.value).issues.forEach((issue:any, index:number) => {
    const edge = Number.isInteger(issue.edgeIndex) ? executionConnections.value[issue.edgeIndex] : null
    push({
      code:`graph-${issue.code}-${issue.edgeIndex ?? index}`,
      severity:'error',
      scope:'flow',
      title:issue.code === 'UNDECLARED_CYCLE' ? '存在未声明的循环' : '循环结构无效',
      detail:issue.message,
      edgeId:edge?.id,
    })
  })
  if (!deviceNodeCount.value && form.nodesDef.length) push({ code:'no-device-node', severity:'warning', scope:'flow', title:'流程中没有设备节点', detail:'如果该流程只负责控制或调用子流程，可以忽略此提醒。' })
  return issues
}

function nodeIssueTitle(path = '') {
  if (path === 'expression') return '计算表达式'
  if (path.startsWith('internalVariables')) return '变量空间'
  if (path.startsWith('ports')) return '数据端口'
  if (path.startsWith('interfaces') || path.startsWith('actions')) return '控制接口'
  if (path.startsWith('lifecycle')) return '生命周期'
  if (path.startsWith('capability')) return '业务配置'
  return '节点配置'
}

function stripNodeName(title = '', nodeName = '') {
  return nodeName && title.startsWith(`${nodeName}：`) ? title.slice(nodeName.length + 1) : title
}

function focusFlowName() {
  inspectorOpen.value = true
  basicConfigOpen.value = true
  nextTick(() => nameInput.value?.focus())
}

function ensureFlowName() {
  if (!nameMissing.value) return true
  focusFlowName()
  checkSectionOpen.value = true
  ElMessage.warning('请先在右侧「基本配置」填写流程名称')
  return false
}

async function runValidation() {
  closeElementDrawer()
  if (checking.value) return
  if (!ensureFlowName()) return
  inspectorOpen.value = true
  validating.value = true
  simulating.value = false
  checkPhase.value = 'structure'
  checkSectionOpen.value = true
  structureExpanded.value = false
  walkExpanded.value = false
  const fingerprint = workflowCheckFingerprint(form)
  let definitionIssues: any[] = []
  try {
    const payload = toWorkflowModelDocument(form)
    const response = await workflowApi.validate(payload)
    if (!response.data?.success) throw Error(response.data?.message || '校验失败')
    const prepared = response.data.data
    definitionIssues = prepared.issues || []
    setWorkflowIssues(definitionIssues)
    const definitionPassed = !!prepared.executable
    if (!definitionPassed) {
      lastCheck.value = {
        fingerprint,
        definitionPassed: false,
        issues: definitionIssues,
        simulationReport: null,
        walkable: false,
      }
      structureExpanded.value = true
      const blocking = definitionIssues.filter((issue:any) => issue.blocking).length
      ElMessage.error(blocking ? `流程定义校验未通过，有 ${blocking} 个阻断问题` : '流程定义校验未通过，请按右侧清单处理')
      return
    }

    // 静态定义校验通过：立即写入 lastCheck 状态，以便在推演进行中时第一阶段面板展示通过清单与已通过徽标
    lastCheck.value = {
      fingerprint,
      definitionPassed: true,
      issues: definitionIssues,
      simulationReport: null,
      walkable: false,
    }

    validating.value = false
    simulating.value = true
    checkPhase.value = 'walk'
    const simResponse = await workflowApi.simulate({
      flowModelId: form.id || undefined,
      document: payload,
    })
    if (!simResponse.data?.success) throw Error(simResponse.data?.message || '结构检查失败')
    const report = simResponse.data.data
    lastCheck.value = {
      fingerprint,
      definitionPassed: true,
      issues: definitionIssues,
      simulationReport: report,
      walkable: !!report?.walkable,
    }
    walkExpanded.value = !report?.walkable
    if (report?.walkable) ElMessage.success('校验通过：流程定义与结构检查均已通过')
    else ElMessage.error(report?.issues?.[0]?.message || '结构检查未通过')
  } catch (error:any) {
    const simulationError = error.code === 'ECONNABORTED'
      ? '结构检查等待超过 10 分 30 秒，请检查后端报告与当前设备节点'
      : error.response?.data?.message || error.message || '结构检查失败'
    if (checkPhase.value === 'walk') {
      lastCheck.value = {
        fingerprint,
        definitionPassed: true,
        issues: definitionIssues,
        simulationReport: {
          walkable: false,
          issues: [{ code: 'SIM_FAILED', message: simulationError }],
        },
        walkable: false,
      }
      walkExpanded.value = true
    }
    ElMessage.error(simulationError)
  } finally {
    validating.value = false
    simulating.value = false
  }
}

function toggleStructureFold() {
  structureExpanded.value = !structureExpanded.value
}

function toggleWalkFold() {
  walkExpanded.value = !walkExpanded.value
}

function focusSimulationIssue(issue: any) {
  const nodeId = issue?.elementId == null ? '' : String(issue.elementId)
  const byRef = form.nodesDef.find((node: any) =>
    String(node.nodeIdRef ?? node.nodeId ?? '') === nodeId)
  if (byRef?.name && nodeByName(byRef.name)) {
    openNodeDrawer(byRef.name)
    return
  }
  const fromMessage = String(issue?.message || '').split(':')[0].trim()
  if (fromMessage && nodeByName(fromMessage)) {
    openNodeDrawer(fromMessage)
    return
  }
  ElMessage.info(issue?.suggestion || issue?.message || '根据错误修复流程后重试')
}

function focusValidationIssue(issue:ValidationIssue) {
  if (issue.code === 'flow-name') {
    focusFlowName()
    return
  }
  if (issue.scope === 'node' && issue.nodeName && nodeByName(issue.nodeName)) openNodeDrawer(issue.nodeName)
  else ElMessage.info(issue.detail)
}

function closeElementDrawer() {
  elementDrawerVisible.value = false
}

function clearElementSelection() {
  selectedNodeName.value = ''
  selectedEdgeId.value = ''
}

function currentLayoutKey() {
  return layoutKey(form.id, draftLayoutKey.value)
}

function readLayout() {
  try {
    return unwrapStoredLayout(JSON.parse(localStorage.getItem(currentLayoutKey()) || 'null'))
  } catch {
    return {}
  }
}

function persistLayout() {
  if (!canEdit.value && form.id) return
  try {
    localStorage.setItem(currentLayoutKey(), JSON.stringify(wrapStoredLayout(flowNodes.value)))
  } catch {
    ElMessage.warning('浏览器无法保存画布布局，本次编辑仍可继续')
  }
}

function snapDraggedNode(event: any) {
  const node = event?.node
  if (!node) return
  const snapped = snapWorkflowNodePosition(nodeByName(node.data?.nodeName), node.position.x, node.position.y)
  node.position.x = snapped.x
  node.position.y = snapped.y
}

function onNodeDragStop(event: any) {
  snapDraggedNode(event)
  if (!dirty.value && form.id) {
    persistLayout()
  }
}

function rebuildCanvas(layout = readLayout()) {
  const auto = buildWorkflowAutoLayout(form.nodesDef, executionConnections.value, form.portConnections)
  flowNodes.value = buildFlowNodes(form.nodesDef, { ...auto, ...layout })
  flowEdges.value = buildFlowEdges(form.interfaceConnections, form.portConnections, form.nodesDef)
  selectedEdgeId.value = ''
  void nextTick(() => fitCanvas())
}

function reset(value:any, layout?:any) {
  const designer = toDesignerWorkflow(value)
  const targetId = designer.id || null
  const targetLayout = layout !== undefined
    ? layout
    : unwrapStoredLayout(JSON.parse(localStorage.getItem(layoutKey(targetId, targetId ? null : draftLayoutKey.value)) || 'null'))

  flowNodes.value = []
  flowEdges.value = []
  const blank = empty()
  Object.keys(form).forEach(k => delete (form as any)[k])
  Object.assign(form, blank, designer, {
    nodesDef: rehydrateWorkflowNodes(designer.nodesDef || []),
    interfaceConnections: designer.interfaceConnections || [],
    portConnections: designer.portConnections || []
  })
  closeElementDrawer()
  clearElementSelection()
  openedWorkflowId.value = targetId
  rebuildCanvas(targetLayout)
  dirty.value = false
}

async function confirmDiscardChanges() {
  if (!isEditing.value) return true
  const hasCanvasContent = (form.nodesDef && form.nodesDef.length > 0) || (form.interfaceConnections && form.interfaceConnections.length > 0)
  if (!hasCanvasContent && !dirty.value) return true
  try {
    await ElMessageBox.confirm(
      '加载新流程将清空当前画布中的所有节点与配置，未保存的修改将会丢失。是否确认清空画布并加载？',
      '切换流程确认',
      {
        type: 'warning',
        confirmButtonText: '确认加载',
        cancelButtonText: '取消'
      }
    )
    return true
  } catch {
    return false
  }
}

async function create() {
  if (!await confirmDiscardChanges()) return
  draftLayoutKey.value = newDraftKey()
  openedWorkflowId.value = null
  setWorkflowIssues()
  clearCheck()
  reset(empty())
  isEditing.value = true
}

function triggerImportWorkflow() {
  if (!importFileInput.value) return
  importFileInput.value.value = ''
  importFileInput.value.click()
}

function onImportFileChange(event: Event) {
  const input = event.target as HTMLInputElement | null
  const file = input?.files?.[0]
  if (file) void importWorkflowFile(file)
  if (input) input.value = ''
}

function isFileDrag(event: DragEvent) {
  const types = event.dataTransfer?.types
  if (!types) return false
  return Array.from(types).includes('Files')
}

function onStageDragEnter(event: DragEvent) {
  if (!isFileDrag(event)) return
  event.preventDefault()
  jsonDragActive.value = true
}

function onStageDragOver(event: DragEvent) {
  if (!isFileDrag(event)) return
  if (event.dataTransfer) event.dataTransfer.dropEffect = 'copy'
  jsonDragActive.value = true
}

function onStageDragLeave(event: DragEvent) {
  const stage = event.currentTarget as HTMLElement | null
  const nextTarget = event.relatedTarget as Node | null
  if (!nextTarget || !stage?.contains(nextTarget)) {
    jsonDragActive.value = false
  }
}

async function importWorkflowFile(file: File) {
  const isJson = /\.json$/i.test(file.name || '') || file.type === 'application/json'
  if (!isJson) {
    ElMessage.warning('请拖入或选择 .json 格式的流程模型文件')
    return
  }
  if (!contractReady.value) {
    ElMessage.error(contractError.value || '工作流系统模板尚未加载，暂时不能导入流程')
    return
  }
  let importedWorkflow: any
  try {
    const rawText = await file.text()
    importedWorkflow = parseImportedWorkflowJson(rawText, file.name)
  } catch (error: any) {
    ElMessage.error(error?.message || '流程 JSON 解析失败')
    return
  }
  if (!await confirmDiscardChanges()) return

  draftLayoutKey.value = newDraftKey()
  openedWorkflowId.value = null
  setWorkflowIssues()
  clearCheck()
  reset(importedWorkflow, {})
  isEditing.value = true
  dirty.value = true
  persistLayout()

  const missingModelIds = Array.from(new Set(
    form.nodesDef
      .filter((node: any) => node.nodeType === 'DEV_NODE' && node.deviceModelId != null)
      .map((node: any) => Number(node.deviceModelId))
      .filter((id: number) => Number.isFinite(id) && !modelById(id))
  ))
  ElMessage.success(`已导入流程“${form.name}”（${form.nodesDef.length} 节点），保存前不会写入数据库`)
  if (missingModelIds.length) {
    ElMessage.warning(`当前环境中未找到设备模型 ID：${missingModelIds.join('、')}，请检查设备节点绑定`)
  }
}

function exportWorkflow() {
  void downloadWorkflowDocument()
}

async function downloadWorkflowDocument() {
  try {
    let modelDocument
    if (form.id && !dirty.value) {
      const response = await workflowApi.export(form.id)
      if (!response.data?.success) throw Error(response.data?.message || '导出失败')
      modelDocument = response.data.data
    } else {
      modelDocument = toWorkflowModelDocument(form)
    }
    const json = JSON.stringify(modelDocument, null, 2)
    const blob = new Blob([json], { type: 'application/json' })
    const url = URL.createObjectURL(blob)
    const anchor = window.document.createElement('a')
    const safeName = (form.name || '未命名流程').replace(/[\\/:*?"<>|]/g, '_')
    anchor.href = url
    anchor.download = `${safeName}_V${form.version || 1}.json`
    anchor.click()
    URL.revokeObjectURL(url)
  } catch (error:any) {
    ElMessage.error(error.message || '导出失败')
  }
}

function uniqueName(prefix:string) {
  let index = 1
  while (form.nodesDef.some((node:any) => node.name === prefix+index)) index++
  return prefix+index
}

function createResourceNode(data:any):NodeDefinition | null {
  if (data.kind === 'model') return createDeviceNode(data.model, uniqueName('device'))
  if (data.kind === 'workflow') return createSubflowNode(data.workflow, uniqueName('subflow'))
  if (data.kind === 'subflow-slot') return createSubflowSlotNode(data.flowModelClass || '', uniqueName('subflow'))
  if (data.kind === 'function') return createFunctionNode(data.type, uniqueName(data.type === 'START' ? 'start' : data.type === 'END' ? 'end' : data.type === 'BRANCH' ? 'branch' : 'aggregate'))
  return null
}

function drag(event:DragEvent, data:any) {
  if (!canEdit.value) return event.preventDefault()
  if (data.kind === 'workflow' && !canDragWorkflowResource(data.workflow, form.id, canEdit.value)) return event.preventDefault()
  if (!['model', 'workflow', 'subflow-slot', 'function'].includes(data.kind)) return event.preventDefault()
  const payload = data.kind === 'model' ? { kind:'model', model:data.model } : data
  event.dataTransfer?.setData('workflow-resource', JSON.stringify(payload))
  if (event.dataTransfer) event.dataTransfer.effectAllowed = 'copy'
}

function suggestedPosition() {
  if (!flowNodes.value.length) return { x: 80, y: 120 }
  const startY = flowNodes.value.find((node:any) => node.data?.functionType === 'START')?.position?.y
  const rowY = Number.isFinite(Number(startY)) ? Number(startY) : (Number(flowNodes.value[0].position?.y) || 120)
  const right = Math.max(...flowNodes.value.map((node:any) => Number(node.position?.x) || 0))
  return { x: right + 280, y: rowY }
}

function drop(event:DragEvent) {
  jsonDragActive.value = false
  const files = Array.from(event.dataTransfer?.files || [])
  if (files.length) {
    const jsonFile = files.find(file => /\.json$/i.test(file.name || '') || file.type === 'application/json') || files[0]
    void importWorkflowFile(jsonFile)
    return
  }
  try {
    if (!canEdit.value) return
    const data = JSON.parse(event.dataTransfer?.getData('workflow-resource') || '{}')
    const point = screenToFlowCoordinate({ x:event.clientX, y:event.clientY })
    addResource(data, { x:point.x-110, y:point.y-55 })
  } catch {
    ElMessage.error('无法识别拖入的资源')
  }
}

function addResource(data:any, position = suggestedPosition()) {
  if (!canEdit.value) return
  if (data.kind === 'workflow' && !canDragWorkflowResource(data.workflow, form.id, canEdit.value)) {
    return ElMessage.warning('当前流程不能引用自身')
  }
  if (!contractReady.value) return ElMessage.error(contractError.value || '工作流系统模板尚未加载，暂时不能添加节点')
  let node:NodeDefinition | null
  try {
    node = createResourceNode(data)
  } catch (error:any) {
    return ElMessage.error(error.message || '无法创建节点')
  }
  if (!node) return

  if (node.nodeType === 'DEV_NODE') {
    const model = models.value.find((item:any) => Number(item.id) === Number(node.deviceModelId))
    const deviceIn = (model?.stateMachineInterfaces || []).find((item:any) => item.direction === 'IN' && item.interfaceType === 'WORKFLOW')?.name
    const deviceOut = (model?.stateMachineInterfaces || []).find((item:any) => item.direction === 'OUT' && item.interfaceType === 'STATE')?.name
    if (!deviceIn || !deviceOut) return ElMessage.error('设备模型缺少WORKFLOW输入接口或STATE输出接口')
    const stateOutputs = (node.interfaces || []).filter((item:any) => item.direction === 'OUT' && item.interfaceType === 'STATE')
    const stateInputs = (node.interfaces || []).filter((item:any) => item.direction === 'IN' && item.interfaceType === 'STATE')
    if (stateOutputs.length !== 1 || stateInputs.length !== 1 || !stateOutputs[0].name || !stateInputs[0].name) {
      return ElMessage.error('DEV_NODE系统模板必须各包含一个命名的STATE输入和输出接口')
    }
    form.interfaceConnections.push(
      { connectionType:'NODE_TO_DEVICE', source:{ nodeName:node.name, interfaceName:stateOutputs[0].name }, target:{ deviceModelId:node.deviceModelId, interfaceName:deviceIn } },
      { connectionType:'DEVICE_TO_NODE', source:{ deviceModelId:node.deviceModelId, interfaceName:deviceOut }, target:{ nodeName:node.name, interfaceName:stateInputs[0].name } }
    )
  }

  form.nodesDef.push(node)
  markDirty()
  const canvasNode = buildFlowNodes([node], { [node.name]:position })[0]
  flowNodes.value = [...flowNodes.value.map(item => ({ ...item, selected: false })), { ...canvasNode, selected: true }]
  selectedNodeName.value = node.name
  selectedEdgeId.value = ''
  syncEdges()
}

function syncEdges() {
  flowEdges.value = buildFlowEdges(form.interfaceConnections, form.portConnections, form.nodesDef)
}

function connectNodes(params:any) {
  if (!canEdit.value) return
  const sourceNodeName = flowNodes.value.find(node => node.id === params.source)?.data?.nodeName
  const targetNodeName = flowNodes.value.find(node => node.id === params.target)?.data?.nodeName
  try {
    const created = createCanvasConnection({
      sourceNodeName,
      targetNodeName,
      sourceHandle: params.sourceHandle,
      targetHandle: params.targetHandle,
      nodes: form.nodesDef,
      interfaceConnections: form.interfaceConnections,
      portConnections: form.portConnections
    })
    form[created.collection].push(created.value)
    markDirty()
    syncEdges()
    ElMessage.success(created.collection === 'portConnections' ? '数据端口连接已创建' : '流程接口连接已创建')
  } catch (error:any) {
    ElMessage.error(error.message || '无法创建连接')
  }
}

function beginCanvasConnection() {
  connectionInProgress.value = true
}

function endCanvasConnection() {
  connectionInProgress.value = false
}

function selectCanvasNode(event:any) {
  openNodeDrawer(event.node.data.nodeName)
}

function openNodeDrawer(nodeName:string) {
  selectedNodeName.value = nodeName
  selectedEdgeId.value = ''
  elementDrawerVisible.value = true
}

function clearSelection() {
  closeElementDrawer()
}

function selectEdge(event:any) {
  selectedEdgeId.value = event.edge.id
  selectedNodeName.value = ''
  elementDrawerVisible.value = true
}

function removeEdge(edge:any) {
  const next = removeCanvasEdge(edge, form.interfaceConnections, form.portConnections)
  form.interfaceConnections = next.interfaceConnections
  form.portConnections = next.portConnections
  markDirty()
}

function removeDeletedEdges(edges:any[]) {
  if (!canEdit.value) return syncEdges()
  edges.forEach(removeEdge)
  syncEdges()
}

function deleteSelectedEdge() {
  if (!canEdit.value) return
  const edge = flowEdges.value.find(item => item.id === selectedEdgeId.value)
  if (!edge) return
  removeEdge(edge)
  closeElementDrawer()
  syncEdges()
}

function renameSelectedNode(value:string) {
  if (!canEdit.value) return
  const node = selectedNode.value
  if (!node) return
  const oldName = node.name
  const newName = value.trim()
  if (!newName) return ElMessage.error('节点名称不能为空')
  if (form.nodesDef.some((item:any) => item !== node && item.name === newName)) return ElMessage.error('节点名称不能重复')
  if (oldName === newName) return
  markDirty()
  const layout = serializeLayout(flowNodes.value)
  layout[newName] = layout[oldName] || suggestedPosition()
  delete layout[oldName]
  renameNodeConnections(form.interfaceConnections, oldName, newName)
  renameNodeConnections(form.portConnections, oldName, newName)
  node.name = newName
  selectedNodeName.value = newName
  rebuildCanvas(layout)
  persistLayout()
}

function replaceSelectedNode(node:NodeDefinition) {
  if (!canEdit.value) return
  const index = form.nodesDef.findIndex((item:any) => item.name === selectedNodeName.value)
  if (index < 0) return
  markDirty()
  form.nodesDef[index] = node
  selectedNodeName.value = node.name
  flowNodes.value = flowNodes.value.map(item => item.data?.nodeName === node.name ? {
    ...item,
    data: { ...item.data, nodeName:node.name, nodeType:node.nodeType, functionType:node.functionType, interfaces:node.interfaces || [], ports:node.ports || [] }
  } : item)
  syncEdges()
  const canvasNode = flowNodes.value.find(item => item.data?.nodeName === node.name)
  void nextTick(() => updateNodeInternals(canvasNode ? [canvasNode.id] : undefined))
}

function replacePortConnections(connections:any[]) {
  if (!canEdit.value) return
  form.portConnections = connections
  markDirty()
  syncEdges()
}

function replaceInterfaceConnections(connections:any[]) {
  if (!canEdit.value) return
  form.interfaceConnections = connections
  markDirty()
  syncEdges()
}

function portConnectionsFor(nodeName:string, portName:string) {
  return form.portConnections.filter((connection:any) =>
    (connection.source?.nodeName === nodeName && connection.source?.portName === portName) ||
    (connection.target?.nodeName === nodeName && connection.target?.portName === portName))
}

function portConnectionLabel(connection:any) {
  return `${connection.source?.nodeName}.${connection.source?.portName} → ${connection.target?.nodeName}.${connection.target?.portName}`
}

async function confirmRemovePort(portName:string) {
  if (!canEdit.value) return
  const node = selectedNode.value
  if (!node) return
  const connections = portConnectionsFor(node.name, portName)
  try {
    await ElMessageBox.confirm(`端口 ${portName} 正在被以下连接使用，确认后将同时删除：\n${connections.map(portConnectionLabel).join('\n')}`, '确认删除端口', { type:'warning', confirmButtonText:'删除端口及连接' })
  } catch {
    return
  }
  const next = removePort(node, portName, form.portConnections)
  replaceSelectedNode(next.node)
  replacePortConnections(next.portConnections)
}

async function removeSelectedNode() {
  if (!canEdit.value) return
  const node = selectedNode.value
  if (!node) return
  try {
    await ElMessageBox.confirm('删除节点后，与该节点相关的全部连接也会删除','确认删除节点',{ type:'warning' })
  } catch {
    return
  }
  form.nodesDef = form.nodesDef.filter((item:any) => item !== node)
  form.interfaceConnections = form.interfaceConnections.filter((item:any) => item.source?.nodeName !== node.name && item.target?.nodeName !== node.name)
  form.portConnections = form.portConnections.filter((item:any) => item.source?.nodeName !== node.name && item.target?.nodeName !== node.name)
  flowNodes.value = flowNodes.value.filter(item => item.data?.nodeName !== node.name)
  closeElementDrawer()
  markDirty()
  syncEdges()
}

function autoLayout() {
  if (!canEdit.value) return
  const layout = buildWorkflowAutoLayout(form.nodesDef, executionConnections.value, form.portConnections)
  flowNodes.value = buildFlowNodes(form.nodesDef, layout)
  if (!dirty.value) persistLayout()
  void nextTick(() => {
    updateNodeInternals(flowNodes.value.map(node => node.id))
    fitCanvas()
  })
}

function fitCanvas() {
  if (flowNodes.value.length) void fitView({ padding: 0.14, minZoom: 0.25, maxZoom: 1.0, duration: 260 })
}

function modelById(id:any) {
  return models.value.find((item:any) => Number(item.id) === Number(id)) || null
}

function capabilitiesForCanvasNode(nodeName:string) {
  const node = nodeByName(nodeName)
  if (!node || node.nodeType !== 'DEV_NODE') return []
  return modelById(node.deviceModelId)?.capabilities || []
}

function subflowLabelForCanvasNode(nodeName:string) {
  const node = nodeByName(nodeName)
  if (!node || node.nodeType !== 'SUBFLOW_NODE') return ''
  const subId = Number(node.subFlowModelId)
  const matched = Number.isInteger(subId) && subId > 0
    ? workflows.value.find((w:any) => Number(w.id) === subId)
    : null
  const name = node.subFlowModelName || (matched ? workflowModelName(matched) : '')
  const version = node.subFlowModelVersion || matched?.version || null
  if (name) return version ? `${name} v${version}` : name
  return ''
}

function designerOverlayForNode(nodeName:string) {
  const node = nodeByName(nodeName)
  if (!node || node.nodeType !== 'DEV_NODE') return {}
  const instanceId = Number(node.deviceInstanceId)
  if (!Number.isInteger(instanceId) || instanceId <= 0) return {}
  const inst = deviceInstances.value.find((item:any) => Number(item.id) === instanceId)
  return {
    bound: true,
    boundLabel: inst ? (inst.instanceName || inst.deviceName || `#${instanceId}`) : `实例#${instanceId}`
  }
}

function nodeByName(nodeName:string) {
  return form.nodesDef.find((node:any) => node.name === nodeName) || null
}

function nodeIssues(nodeName:string) {
  return nodeValidationIssues.value
    .filter(issue => issue.nodeName === nodeName)
    .map(issue => ({ path:issue.path, title:stripNodeName(issue.title, issue.nodeName), message:issue.detail, nodeName }))
}

function serverValidationIssues():ValidationIssue[] {
  return workflowIssueIndex.value.all.map((issue:any, index:number) => ({
    code: `server-${issue.code || index}-${issue.path || issue.elementId || 'workflow'}`,
    severity: issue.blocking ? 'error' : 'warning',
    scope: nodeNameForIssue(issue) ? 'node' : 'flow',
    title: serverIssueTitle(issue),
    detail: [issue.message, issue.suggestion].filter(Boolean).join('。'),
    nodeName: nodeNameForIssue(issue),
    path: issue.path,
  }))
}

function serverIssueTitle(issue:any) {
  const nodeName = nodeNameForIssue(issue)
  if (nodeName) return `${nodeName}：${nodeIssueTitle(issue.path || '')}`
  if (issue.stage === 'CANONICALIZATION') return '模型定义已自动修正'
  if (issue.stage === 'COMPILATION') return '流程定义无法执行'
  return issue.blocking ? '流程检查未通过' : '流程检查提醒'
}

function nodeNameForIssue(issue:any) {
  if (issue.elementType === 'NODE' && nodeByName(issue.elementId)) return issue.elementId
  const match = String(issue.path || '').match(/^nodes\[(\d+)]/)
  return match ? form.nodesDef[Number(match[1])]?.name : undefined
}

function setWorkflowIssues(issues:any[] = []) {
  workflowIssueIndex.value = indexWorkflowIssues(issues)
}

function loadList() {
  if (!workflowListPromise) {
    workflowListPromise = (async () => {
      const response = await workflowApi.list()
      if (!response.data?.success) throw Error(response.data?.message || '加载失败')
      workflows.value = response.data.data || []
    })().finally(() => {
      workflowListPromise = null
    })
  }
  return workflowListPromise
}

async function loadCreationResources() {
  const [modelResponse, categoryResponse, instanceResponse] = await Promise.all([
    axios.get('/api/device/model/list'),
    axios.get('/api/device/category/list'),
    axios.get('/api/device/instance/page', { params: { pageSize: 500, lifecycleStatus: 'IN_USE' } }).catch(() => ({ data: { success: false } })),
  ])
  if (modelResponse.data?.success) models.value = modelResponse.data.data || []
  if (categoryResponse.data?.success) categories.value = categoryResponse.data.data || []
  if (instanceResponse.data?.success) deviceInstances.value = instanceResponse.data.data?.records || []
}

function initializeContract() {
  if (!contractInitializationPromise) {
    contractInitializationPromise = (async () => {
      try {
        const metadata = await loadFrontendContractMetadata()
        configureWorkflowNodeTemplates(metadata?.workflow?.nodeTemplates)
        protocolMetadata.value = metadata?.protocol || {}
        contractError.value = ''
        contractReady.value = true
      } catch (error:any) {
        invalidateFrontendContractMetadata()
        contractReady.value = false
        contractError.value = `工作流系统模板加载失败：${error.message || '请检查后端契约服务'}`
        ElMessage.error(contractError.value)
        return
      }
      try {
        await loadCreationResources()
      } catch (error:any) {
        ElMessage.error(error.message || '加载设计资源失败')
      }
    })().finally(() => {
      contractInitializationPromise = null
    })
  }
  return contractInitializationPromise
}

async function loadAll() {
  const [workflowResult] = await Promise.allSettled([loadList(), initializeContract()])
  if (workflowResult.status === 'rejected') ElMessage.error(workflowResult.reason?.message || '加载已有工作流失败')
}

async function openSuccessorIfPresent(body:any) {
  const conflict = workflowSuccessorConflict(body)
  if (!conflict) return false
  try {
    await ElMessageBox.confirm(
      conflict.message || '已有后续版本，请打开该版本继续编辑。',
      '已有后续版本',
      { type:'warning', confirmButtonText:'打开该版本', cancelButtonText:'留在当前页' },
    )
  } catch {
    return true
  }
  dirty.value = false
  await loadWorkflow(conflict.successorId)
  return true
}

async function saveDraft() {
  if (!canEdit.value) return ElMessage.warning('请先点击编辑')
  if (!ensureFlowName()) return
  draftSaving.value = true
  const previousLayoutKey = currentLayoutKey()
  const currentLayout = serializeLayout(flowNodes.value)
  try {
    const payload = toWorkflowModelDocument(form)
    const response = await workflowApi.saveDraft(payload)
    if (!response.data?.success) {
      if (await openSuccessorIfPresent(response.data)) return
      throw Error(response.data?.message || '保存失败')
    }
    const prepared = response.data.data
    const definition = adoptPreparedWorkflow(prepared)
    if (!Array.isArray(definition?.nodesDef)) throw Error('服务端没有返回规范化流程定义')
    setWorkflowIssues(prepared.issues || [])
    reset(definition, currentLayout)
    persistLayout()
    if (previousLayoutKey !== currentLayoutKey()) localStorage.removeItem(previousLayoutKey)
    ElMessage.success(definition.predecessorId ? `已保存为草稿 ${workflowVersionLabel(definition)}` : '流程草稿已保存')
    await loadList()
  } catch (error:any) {
    ElMessage.error(error.message || '保存失败')
  } finally {
    draftSaving.value = false
  }
}

async function saveAsNew() {
  if (copySaving.value) return
  if (!ensureFlowName()) return
  copySaving.value = true
  const currentLayout = serializeLayout(flowNodes.value)
  try {
    const payload = toWorkflowModelDocument(form)
    const response = await workflowApi.saveAsNew(payload)
    if (!response.data?.success) throw Error(response.data?.message || '保存失败')
    const prepared = response.data.data
    const definition = adoptPreparedWorkflow(prepared)
    if (!Array.isArray(definition?.nodesDef)) throw Error('服务端没有返回规范化流程定义')
    setWorkflowIssues(prepared.issues || [])
    clearCheck()
    isEditing.value = true
    reset(definition, currentLayout)
    persistLayout()
    ElMessage.success(`已保存为新流程 ${workflowVersionLabel(definition)}`)
    await loadList()
  } catch (error:any) {
    ElMessage.error(error.message || '保存失败')
  } finally {
    copySaving.value = false
  }
}



async function publishAndValidate() {
  if (!canPublishWorkflow(form, { contractReady: contractReady.value, isEditing: isEditing.value })) {
    return ElMessage.warning('请先点击编辑')
  }
  if (!checkPassed.value) return ElMessage.warning('请先完成校验')
  publishSaving.value = true
  const previousLayoutKey = currentLayoutKey()
  const currentLayout = serializeLayout(flowNodes.value)
  try {
    const payload = toWorkflowModelDocument(form)
    const response = await workflowApi.publish(payload)
    if (!response.data?.success) {
      if (await openSuccessorIfPresent(response.data)) return
      throw Error(response.data?.message || '发布失败')
    }
    const prepared = response.data.data
    const definition = adoptPreparedWorkflow(prepared)
    if (!Array.isArray(definition?.nodesDef)) throw Error('服务端没有返回规范化流程定义')
    setWorkflowIssues(prepared.issues || [])
    if (prepared.published) {
      reset(definition, currentLayout)
      persistLayout()
      if (previousLayoutKey !== currentLayoutKey()) localStorage.removeItem(previousLayoutKey)
      isEditing.value = false
      ElMessage.success(prepared.predecessorId
        ? `已发布为 ${workflowVersionLabel(definition)}，原已启用版本仍保留给已绑定任务`
        : '流程已保存并启用')
    } else {
      reset(definition, currentLayout)
      persistLayout()
      if (previousLayoutKey !== currentLayoutKey()) localStorage.removeItem(previousLayoutKey)
      ElMessage.warning(prepared.predecessorId
        ? `已创建草稿 ${workflowVersionLabel(definition)}，发布检查未通过，请按右侧清单修复后重新发布`
        : '发布检查未通过，请修复问题后重新发布')
    }
    await loadList()
  } catch (error) {
    ElMessage.error(error.message || '发布失败')
  } finally {
    publishSaving.value = false
  }
}

async function generateFromPrompt() {
  if (!await confirmDiscardChanges()) return
  let prompt = ''
  try {
    const result = await ElMessageBox.prompt('保存为草稿，不发布。', '用自然语言生成', {
      confirmButtonText: '生成草稿',
      cancelButtonText: '取消',
      inputType: 'textarea',
      inputPlaceholder: '例如：用加热套把样品加热到 80℃，到达温度后结束',
      inputValidator: value => (value && String(value).trim() ? true : '请输入流程描述'),
    })
    prompt = String(result.value || '').trim()
  } catch {
    return
  }
  generating.value = true
  try {
    const response = await workflowApi.generate(prompt)
    if (!response.data?.success) throw Error(response.data?.message || '生成失败')
    const prepared = response.data.data || {}
    const definition = adoptPreparedWorkflow(prepared)
    if (!definition.id) throw Error('生成成功但未返回草稿 ID')
    setWorkflowIssues(prepared.issues || [])
    clearCheck()
    reset(definition)
    isEditing.value = false
    await loadList()
    ElMessage.success(`已生成草稿 ${workflowVersionLabel(definition)}，请检查后发布`)
  } catch (error:any) {
    if (error === 'cancel' || error === 'close') return
    ElMessage.error(error.response?.data?.message || error.message || '生成失败')
  } finally {
    generating.value = false
  }
}

function queryWorkflowId() {
  const raw = route.query.id
  const value = Array.isArray(raw) ? raw[0] : raw
  const id = Number(value)
  return Number.isInteger(id) && id > 0 ? id : null
}

async function openWorkflowFromQuery() {
  const id = queryWorkflowId()
  if (!id) return
  await loadWorkflow(id)
}

async function loadWorkflow(id:number | null) {
  if (!id) return
  const previousId = form.id || null
  if (Number(id) === Number(previousId) && !dirty.value) return
  if (!await confirmDiscardChanges()) {
    openedWorkflowId.value = previousId
    return
  }
  try {
    await initializeContract()
    if (!contractReady.value) throw Error(contractError.value || '工作流系统模板尚未加载')
    const response = await workflowApi.detail(id)
    if (!response.data?.success) throw Error(response.data?.message || '加载失败')
    const workflow = response.data.data
    setWorkflowIssues()
    clearCheck()
    reset(workflow)
    isEditing.value = false
  } catch (error:any) {
    openedWorkflowId.value = previousId
    ElMessage.error(error.message || '加载流程失败')
  }
}

function handleBeforeUnload(event:BeforeUnloadEvent) {
  if (!dirty.value) return
  event.preventDefault()
  event.returnValue = ''
}

onMounted(() => {
  window.addEventListener('beforeunload', handleBeforeUnload)
  void loadAll().then(() => openWorkflowFromQuery())
})
watch(() => route.query.id, () => { void openWorkflowFromQuery() })
onBeforeUnmount(() => window.removeEventListener('beforeunload', handleBeforeUnload))
</script>

<style scoped>
/* SmartLab 2.0 Workflow Designer — Design System SSOT (Release 1.3) */
.workflow-page {
  height: calc(100vh - 50px);
  padding: 10px 14px 14px;
  box-sizing: border-box;
  overflow: hidden;
  background: var(--sl-bg-page);
  color: var(--sl-text-body, #334155);
  font-family: var(--sl-font-family);
}

.designer-grid {
  height: 100%;
  min-height: 0;
  display: grid;
  grid-template-columns: 270px minmax(0, 1fr) 304px;
  background: var(--sl-bg-surface, #ffffff);
  border: 1px solid var(--sl-border-base, #e2e8f0);
  border-radius: var(--sl-radius-lg, 10px);
  overflow: hidden;
  box-shadow: var(--sl-shadow-container);
}

.designer-grid.is-inspector-collapsed {
  grid-template-columns: 270px minmax(0, 1fr);
}

.designer-grid.is-inspector-collapsed .canvas-panel {
  border-right: 0;
}

.resource-panel,
.canvas-panel,
.inspector-panel {
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: #ffffff;
  overflow: hidden;
}

.canvas-panel {
  border-right: 1px solid var(--sl-border-base, #e2e8f0);
}

.panel-titlebar {
  height: 36px;
  display: flex;
  align-items: center;
  justify-content: flex-start;
  flex: none;
  padding: 0 12px;
  border-bottom: 1px solid var(--sl-border-base, #e2e8f0);
  background: #ffffff;
  box-sizing: border-box;
}

.panel-titlebar > div {
  display: flex;
  align-items: baseline;
  gap: 8px;
  min-width: 0;
}

.panel-titlebar strong {
  color: var(--sl-text-heading, #0f172a);
  font-size: 13px;
  font-weight: 600;
  line-height: 20px;
}

.panel-titlebar span {
  overflow: hidden;
  color: var(--sl-text-secondary, #64748b);
  font-size: 12px;
  font-weight: 400;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.resource-tabs {
  min-height: 0;
  display: flex;
  flex: 1;
  flex-direction: column;
  padding: 0;
  height: 100%;
}

.resource-tabs :deep(.el-tabs__header) {
  margin: 0;
  height: 36px;
  min-height: 36px;
  max-height: 36px;
  box-sizing: border-box;
  border-bottom: 1px solid var(--sl-border-base, #e2e8f0);
  background: #ffffff;
  flex: none;
}

.resource-tabs :deep(.el-tabs__nav-wrap) {
  padding: 0 4px;
  height: 35px;
  background: transparent;
}

.resource-tabs :deep(.el-tabs__nav-wrap:after) {
  display: none;
}

.resource-tabs :deep(.el-tabs__nav-scroll) {
  height: 35px;
}

.resource-tabs :deep(.el-tabs__nav) {
  height: 35px;
}

.resource-tabs :deep(.el-tabs__item) {
  height: 35px;
  line-height: 35px;
  color: var(--sl-text-secondary, #64748b);
  font-size: 12.5px;
  font-weight: 500;
  box-sizing: border-box;
}

.resource-tabs :deep(.el-tabs__item.is-active) {
  color: var(--sl-primary, #2563eb);
  font-weight: 600;
}

.resource-tabs :deep(.el-tabs__active-bar) {
  height: 2px;
  background: var(--sl-primary, #2563eb);
  bottom: 0;
}

.resource-tabs :deep(.el-tabs__content) {
  min-height: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  padding: 0;
}

.resource-tabs :deep(.el-tab-pane) {
  height: 100%;
  display: flex;
  flex-direction: column;
  min-height: 0;
}

.canvas-commandbar {
  height: 36px;
  min-height: 36px;
  max-height: 36px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 0 12px;
  border-bottom: 1px solid var(--sl-border-base, #e2e8f0);
  background: #ffffff;
  box-sizing: border-box;
  flex: none;
}

.island-left {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.flow-title-row {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.flow-title-row > strong {
  max-width: 220px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--sl-text-heading, #0f172a);
  font-size: 13px;
  font-weight: 600;
  line-height: 20px;
}

.flow-title-row > strong.is-missing-name {
  color: var(--sl-danger, #dc2626);
  font-weight: 600;
}

.status-chip,
.meta-chip,
.stats-chip,
.dirty-mark,
.error-badge {
  height: 20px;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 0 6px;
  border: 1px solid var(--sl-border-base, #e2e8f0);
  border-radius: var(--sl-radius-sm, 3px);
  background: var(--sl-bg-hover, #f8fafc);
  color: var(--sl-text-secondary, #64748b);
  font-size: 10.5px;
  font-weight: 500;
  white-space: nowrap;
}

.status-chip .chip-dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--sl-text-secondary, #64748b);
}

.status-chip.is-active {
  border-color: #bbf7d0;
  background: #f0fdf4;
  color: #15803d;
}

.status-chip.is-active .chip-dot {
  background: var(--sl-success, #16a34a);
}

.version-chip {
  font-family: var(--sl-font-mono);
  font-weight: 600;
  color: #475569;
  background: #f1f5f9;
}

.class-chip {
  max-width: 112px;
  overflow: hidden;
  text-overflow: ellipsis;
  border-color: #99f6e4;
  background: #f0fdfa;
  color: #0f766e;
  font-weight: 600;
}

.cmd-divider {
  width: 1px;
  height: 14px;
  margin: 0 2px;
  background: #e2e8f0;
  flex: none;
}

.btn-new-flow {
  border-color: #bfdbfe !important;
  background: #eff6ff !important;
  color: #1d4ed8 !important;
  font-weight: 600;
}

.btn-new-flow:hover:not(:disabled) {
  border-color: #93c5fd !important;
  background: #dbeafe !important;
}

.btn-ai-gen {
  border-color: #ddd6fe !important;
  background: #f5f3ff !important;
  color: #6d28d9 !important;
  font-weight: 500;
}

.btn-ai-gen:hover:not(:disabled) {
  border-color: #c4b5fd !important;
  background: #ede9fe !important;
}

.btn-edit-flow {
  border-color: #cbd5e1 !important;
  color: #0f172a !important;
  font-weight: 600;
}

.error-badge {
  border-color: var(--sl-danger-border, #fecaca);
  background: var(--sl-danger-light, #fef2f2);
  color: var(--sl-danger, #dc2626);
}

.dirty-mark {
  border-color: var(--sl-warning-border, #fde68a);
  background: var(--sl-warning-light, #fffbeb);
  color: var(--sl-warning, #d97706);
}

.island-right {
  display: flex;
  align-items: center;
  flex-wrap: nowrap;
  justify-content: flex-end;
  gap: 5px;
  flex: none;
}

.island-right .btn-aliyun,
.island-right .btn-aliyun-cta,
.island-right .btn-primary-blue {
  flex-shrink: 0;
  height: 24px;
  padding: 0 8px;
  font-size: 11.5px;
  border-radius: 3px;
  gap: 3px;
}

.island-right .btn-link {
  font-size: 11.5px;
  padding: 2px 4px;
}

.island-right .btn-aliyun:disabled,
.island-right .btn-primary-blue:disabled,
.island-right .btn-link:disabled {
  opacity: 0.55;
  cursor: not-allowed;
  transform: none;
  box-shadow: none;
}

.flow-stage {
  position: relative;
  min-height: 0;
  flex: 1;
  background: #f8fafc;
}

.flow-stage.is-json-drop-active {
  outline: 2px dashed var(--sl-primary, #2563eb);
  outline-offset: -4px;
}

.json-drop-overlay {
  position: absolute;
  inset: 0;
  z-index: 40;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(37, 99, 235, 0.08);
  backdrop-filter: blur(1px);
  pointer-events: none;
}

.json-drop-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  padding: 20px 32px;
  border: 1.5px dashed var(--sl-primary, #2563eb);
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.96);
  box-shadow: 0 12px 32px rgba(15, 23, 42, 0.12);
  color: var(--sl-text-primary, #0f172a);
}

.json-drop-card strong {
  font-size: 15px;
  color: var(--sl-primary, #2563eb);
}

.json-drop-card span {
  font-size: 12px;
  color: var(--sl-text-secondary, #64748b);
}

.canvas-floating-controls {
  position: absolute;
  top: 10px;
  left: 10px;
  z-index: 15;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 5px 10px;
  border: 1px solid rgba(203, 213, 225, 0.85);
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.94);
  backdrop-filter: blur(8px);
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.06);
}

.control-divider {
  width: 1px;
  height: 16px;
  background: #e2e8f0;
  flex: none;
}

.control-bar-label {
  font-size: 11px;
  font-weight: 600;
  color: var(--sl-text-secondary, #64748b);
}

.control-btn-group {
  display: flex;
  align-items: center;
  gap: 4px;
}

.flow-control-tool {
  height: 28px;
  padding: 0 8px;
  display: flex;
  align-items: center;
  gap: 6px;
  border: 1px solid var(--sl-border-input, #cbd5e1);
  border-radius: var(--sl-radius-sm, 6px);
  background: #ffffff;
  color: var(--sl-text-heading, #0f172a);
  cursor: grab;
  transition: var(--sl-ease-smooth);
}

.flow-control-tool:hover:not(:disabled) {
  border-color: var(--sl-primary, #2563eb);
  background: var(--sl-primary-light, #eff6ff);
}

.flow-control-tool:disabled {
  cursor: not-allowed;
  opacity: 0.5;
}

.flow-control-tool .tool-icon {
  width: 16px;
  height: 16px;
  display: grid;
  place-items: center;
  border-radius: 4px;
  background: var(--sl-primary-light, #eff6ff);
  color: var(--sl-primary, #2563eb);
  font-size: 9px;
  font-weight: 700;
}

.flow-control-tool .tool-icon.start {
  background: var(--sl-success-light, #f0fdf4);
  color: var(--sl-success, #16a34a);
}

.flow-control-tool .tool-icon.end {
  background: var(--sl-bg-page, #f1f5f9);
  color: var(--sl-text-secondary, #64748b);
}

.flow-control-tool .tool-icon.branch {
  background: var(--sl-warning-light, #fffbeb);
  color: var(--sl-warning, #d97706);
}

.flow-control-tool .tool-icon.aggregate {
  background: #f5f3ff;
  color: #6d28d9;
}

.flow-control-tool .tool-icon.subflow {
  background: #f0fdfa;
  color: #0f766e;
}

.flow-control-tool.is-slot-tool {
  border-style: dashed;
  border-color: #99f6e4;
  background: #f0fdfa;
  color: #0f766e;
}

.flow-control-tool.is-slot-tool:hover:not(:disabled) {
  border-color: #0d9488;
  background: #ccfbf1;
}

.flow-control-tool .tool-name {
  font-size: 12px;
  font-weight: 500;
}

.workflow-flow {
  width: 100%;
  height: 100%;
}

.workflow-flow :deep(.vue-flow__pane) {
  cursor: grab;
}

.workflow-flow :deep(.vue-flow__edge-path) {
  stroke: #7c93b8;
  stroke-width: 1.8;
  fill: none;
}

.workflow-flow :deep(.execution-edge .vue-flow__edge-path) {
  stroke: #7c93b8;
}

.workflow-flow :deep(.execution-edge:hover .vue-flow__edge-path),
.workflow-flow :deep(.execution-edge.selected .vue-flow__edge-path) {
  stroke: #3b6fd4;
}

.workflow-flow :deep(.data-edge .vue-flow__edge-path) {
  stroke: #9a8ab5;
  stroke-dasharray: 6 5;
}

.workflow-flow :deep(.data-edge:hover .vue-flow__edge-path),
.workflow-flow :deep(.data-edge.selected .vue-flow__edge-path) {
  stroke: #7a5fc0;
}

.workflow-flow :deep(.vue-flow__edge) {
  cursor: pointer;
}

.workflow-flow :deep(.vue-flow__edge:hover) {
  z-index: 12;
}

.workflow-flow :deep(.vue-flow__edge:hover .vue-flow__edge-path),
.workflow-flow :deep(.vue-flow__edge.selected .vue-flow__edge-path) {
  stroke-width: 2.2;
}

.workflow-flow :deep(.vue-flow__controls) {
  overflow: hidden;
  border: 1px solid var(--sl-border-base, #e2e8f0);
  border-radius: var(--sl-radius-sm, 6px);
  box-shadow: var(--sl-shadow-sm);
}

.workflow-flow :deep(.vue-flow__controls-button) {
  border-bottom-color: var(--sl-border-base, #e2e8f0);
  background: #ffffff;
}

.empty-workbench {
  position: absolute;
  left: 50%;
  top: 50%;
  z-index: 3;
  width: 360px;
  border: 1px solid var(--sl-border-base, #e2e8f0);
  border-radius: var(--sl-radius-md, 8px);
  background: #ffffff;
  transform: translate(-50%, -50%);
  box-shadow: var(--sl-shadow-container);
}

.empty-head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 16px;
  border-bottom: 1px solid var(--sl-border-base, #e2e8f0);
  background: var(--sl-bg-hover, #f8fafc);
}

.empty-head > span {
  color: var(--sl-primary, #2563eb);
  font-size: 11px;
  font-weight: 700;
  font-family: var(--sl-font-mono);
}

.empty-head strong {
  display: block;
  color: var(--sl-text-heading, #0f172a);
  font-size: 13px;
  font-weight: 600;
}

.empty-head small {
  color: var(--sl-text-secondary, #64748b);
  font-size: 12px;
}

.quick-start.single-action {
  display: flex;
  justify-content: center;
  align-items: center;
  padding: 16px;
}

.quick-start.single-action button {
  width: 100%;
  max-width: 240px;
  height: 36px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  border: 1px solid var(--sl-primary, #2563eb);
  border-radius: var(--sl-radius-sm, 6px);
  background: #ffffff;
  color: var(--sl-primary, #2563eb);
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
}

.quick-start.single-action button:hover:not(:disabled) {
  background: var(--sl-primary, #2563eb);
  color: #ffffff;
}

.quick-start.single-action button:disabled {
  cursor: not-allowed;
  opacity: 0.5;
}

.canvas-statusbar {
  height: 28px;
  display: flex;
  align-items: center;
  justify-content: flex-start;
  gap: 16px;
  flex: none;
  padding: 0 16px;
  border-top: 1px solid var(--sl-border-base, #e2e8f0);
  background: #ffffff;
  color: var(--sl-text-secondary, #64748b);
  font-size: 12px;
}

.canvas-statusbar span {
  display: flex;
  align-items: center;
  gap: 6px;
}

.status-grow {
  flex: 1;
}

.legend-line {
  width: 16px;
  height: 0;
  border-top: 2px solid #7c93b8;
}

.legend-line.data {
  border-top-color: #9a8ab5;
  border-top-style: dashed;
}

.status-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--sl-text-secondary, #64748b);
}

.inspector-scroll {
  min-height: 0;
  flex: 1;
  overflow: auto;
  scrollbar-width: thin;
  scrollbar-color: #cbd5e1 transparent;
}

.inspector-scroll::-webkit-scrollbar {
  width: 6px;
}

.inspector-scroll::-webkit-scrollbar-thumb {
  background: #cbd5e1;
  border-radius: 6px;
}

.overview-view,
.edge-view {
  min-height: 100%;
  box-sizing: border-box;
}

/* 常驻右侧面板：流程属性与建模检查（扁平流式无嵌套卡片规范） */
.overview-title-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.overview-status-tag {
  font-size: 10.5px;
  padding: 1px 6px;
  border-radius: 3px;
  background: #f1f5f9;
  color: #475569;
  font-weight: 500;
  white-space: nowrap;
}

.overview-status-tag.is-active {
  background: #f0fdf4;
  color: #15803d;
  border: 1px solid #bbf7d0;
}

/* 1. 扁平区块 */
.overview-section {
  display: flex;
  flex-direction: column;
  border-bottom: 1px solid var(--sl-border-base, #e2e8f0);
}

.section-title-row {
  min-height: 34px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 12px;
  background: #ffffff;
  border-bottom: 1px solid var(--sl-border-subtle, #f1f5f9);
}

.section-title-row strong {
  color: var(--sl-text-heading, #0f172a);
  font-size: 12.5px;
  font-weight: 600;
}

.section-title-row span {
  color: var(--sl-text-secondary, #64748b);
  font-size: 11px;
}

.fold-row {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 9px 12px;
  border: 0;
  border-bottom: 1px solid var(--sl-border-subtle, #f1f5f9);
  background: #ffffff;
  text-align: left;
  cursor: pointer;
}

.fold-row:hover {
  background: #f8fafc;
}

.fold-row.locked {
  cursor: default;
}

.fold-row.locked:hover {
  background: #ffffff;
}

.fold-left,
.fold-right {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.fold-right {
  flex: none;
}

.fold-chev {
  display: inline-block;
  width: 12px;
  color: #94a3b8;
  font-size: 10px;
  transition: transform 0.15s;
}

.fold-row.open .fold-chev {
  transform: rotate(90deg);
}

.fold-row.locked .fold-chev {
  color: #e2e8f0;
}

.fold-row strong {
  color: var(--sl-text-heading, #0f172a);
  font-size: 12.5px;
  font-weight: 600;
}

.fold-meta {
  color: var(--sl-text-secondary, #64748b);
  font-size: 11px;
  white-space: nowrap;
}

.fold-meta.is-warning {
  color: var(--sl-danger, #dc2626);
  font-weight: 600;
}

.identity-block {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 12px 12px 14px;
  background: #ffffff;
}

.prop-field {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.prop-field-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 6px;
}

.prop-field-head label {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--sl-text-heading, #0f172a);
}

.prop-required {
  font-size: 10px;
  font-weight: 600;
  color: #dc2626;
  background: #fef2f2;
  padding: 0 5px;
  border-radius: 3px;
  line-height: 16px;
}

.prop-optional {
  font-size: 10.5px;
  color: #94a3b8;
}

.id-name,
.id-desc {
  width: 100%;
  box-sizing: border-box;
  border: 1px solid #e2e8f0;
  outline: none;
  background: #ffffff;
  font-family: inherit;
  border-radius: 6px;
  transition: border-color 0.15s ease, box-shadow 0.15s ease, background 0.15s ease;
}

.id-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--sl-text-heading, #0f172a);
  line-height: 1.4;
  padding: 6px 9px;
  margin: 0;
}

.id-desc {
  resize: vertical;
  font-size: 12px;
  color: var(--sl-text-body, #334155);
  line-height: 1.5;
  padding: 7px 9px;
  margin: 0;
  min-height: 68px;
}

.id-name:hover:not(:disabled),
.id-desc:hover:not(:disabled) {
  border-color: #cbd5e1;
}

.id-name:focus,
.id-desc:focus {
  border-color: var(--sl-primary, #2563eb);
  box-shadow: 0 0 0 2px rgba(37, 99, 235, 0.12);
  background: #ffffff;
}

.id-name.is-invalid {
  border-color: #fca5a5;
  box-shadow: 0 0 0 2px rgba(220, 38, 38, 0.1);
  background: #fef2f2;
}

.name-missing-hint {
  margin: 0;
  color: var(--sl-danger, #dc2626);
  font-size: 11px;
  line-height: 1.4;
}

.id-name:disabled,
.id-desc:disabled {
  cursor: default;
  background: #f8fafc;
  color: #475569;
  border-color: #eef2f6;
}

.id-name:disabled:hover,
.id-desc:disabled:hover {
  background: #f8fafc;
}

.id-name::placeholder,
.id-desc::placeholder {
  color: #94a3b8;
  font-weight: 400;
}

.check-progress {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 12px 16px 10px;
  gap: 8px;
  background: #ffffff;
  border: 1px solid var(--sl-border-base, #e2e8f0);
  border-radius: var(--sl-radius-md, 8px);
  margin: 6px 12px 8px;
}

.check-spinner {
  width: 26px;
  height: 26px;
  border: 2.5px solid #dbeafe;
  border-top-color: var(--sl-primary, #2563eb);
  border-radius: 50%;
  animation: check-spin 0.7s linear infinite;
}

@keyframes check-spin {
  to { transform: rotate(360deg); }
}

.check-phase {
  font-size: 13px;
  font-weight: 650;
  color: var(--sl-text-heading, #0f172a);
}

.check-item {
  font-size: 12px;
  color: var(--sl-text-secondary, #64748b);
  text-align: center;
  line-height: 1.4;
}

.check-idle {
  padding: 12px 14px;
  font-size: 12px;
  color: var(--sl-text-secondary, #64748b);
  line-height: 1.5;
  text-align: center;
}

.check-body {
  display: flex;
  flex-direction: column;
}

.check-tree {
  margin: 6px 12px 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.check-child {
  background: #ffffff;
  border: 1px solid var(--sl-border-base, #e2e8f0);
  border-radius: var(--sl-radius-md, 8px);
  overflow: hidden;
  transition: var(--sl-ease-smooth, all 0.18s ease);
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.03);
}

.check-child:hover {
  border-color: #cbd5e1;
}

.check-child.is-running {
  border-color: #93c5fd;
  box-shadow: 0 0 0 1px #bfdbfe;
}

.check-child .fold-row {
  padding: 9px 12px;
  background: #ffffff;
  border-bottom: 0;
  cursor: pointer;
  transition: background 0.15s ease;
}

.check-child .fold-row.open {
  background: #ffffff;
  border-bottom: 1px solid var(--sl-border-base, #e2e8f0);
}

.check-child .fold-row:hover {
  background: #f8fafc;
}

.check-child .fold-row strong {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--sl-text-heading, #0f172a);
}

.check-child .check-panel {
  background: #ffffff;
  padding: 4px 0 6px;
}

.check-pass-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 8px 12px 10px;
}

.check-pass-item {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: var(--sl-success, #16a34a);
  line-height: 1.5;
}

.check-pass-item .dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--sl-success, #16a34a);
  flex-shrink: 0;
}

.check-panel {
  padding: 0 0 8px;
}

.validation-badge-idle {
  font-size: 10.5px;
  font-weight: 600;
  color: #64748b;
  background: #f1f5f9;
  border: 1px solid var(--sl-border-base, #e2e8f0);
  padding: 1px 6px;
  border-radius: 4px;
}

.validation-badge-run {
  font-size: 10.5px;
  font-weight: 600;
  color: var(--sl-primary, #2563eb);
  background: #eff6ff;
  border: 1px solid #bfdbfe;
  padding: 1px 6px;
  border-radius: 4px;
}

.overview-form {
  padding: 10px 12px 2px;
}

.overview-form :deep(.el-form-item) {
  margin-bottom: 10px;
}

.overview-form :deep(.el-form-item__label) {
  height: 20px;
  padding: 0;
  color: var(--sl-text-secondary, #64748b);
  font-size: 11.5px;
  line-height: 20px;
}

.overview-form :deep(.el-input__wrapper),
.overview-form :deep(.el-textarea__inner) {
  min-height: 28px;
  border-radius: var(--sl-radius-sm, 4px);
  font-size: 12px;
}

/* 状态徽标 */
.validation-badge-error {
  font-size: 10.5px;
  font-weight: 600;
  color: var(--sl-danger, #dc2626);
  background: var(--sl-danger-light, #fef2f2);
  border: 1px solid #fecaca;
  padding: 1px 6px;
  border-radius: 4px;
}

.validation-badge-warn {
  font-size: 10.5px;
  font-weight: 600;
  color: var(--sl-warning, #d97706);
  background: var(--sl-warning-light, #fffbeb);
  border: 1px solid #fed7aa;
  padding: 1px 6px;
  border-radius: 4px;
}

.validation-badge-pass {
  font-size: 10.5px;
  font-weight: 600;
  color: var(--sl-success, #16a34a);
  background: #f0fdf4;
  border: 1px solid #bbf7d0;
  padding: 1px 6px;
  border-radius: 4px;
}

.overview-empty-state {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 12px;
  background: #ffffff;
}

.overview-empty-state .pass-dot {
  color: var(--sl-success, #16a34a);
  font-size: 12px;
  line-height: 16px;
}

.overview-empty-state strong {
  display: block;
  font-size: 12px;
  font-weight: 600;
  color: var(--sl-text-heading, #0f172a);
  margin-bottom: 2px;
}

.overview-empty-state p {
  margin: 0;
  font-size: 11px;
  color: var(--sl-text-secondary, #64748b);
  line-height: 1.4;
}

.sim-report {
  margin-top: 12px;
  border: 1px solid var(--sl-border-base, #e2e8f0);
  border-radius: 6px;
  background: #fff;
  overflow: hidden;
}

.sim-hint,
.sim-ok {
  margin: 8px 12px;
  color: var(--sl-text-secondary, #64748b);
  font-size: 11px;
  line-height: 1.5;
}

.sim-ok {
  color: var(--sl-success, #16a34a);
}

.sim-routes {
  display: grid;
  gap: 8px;
  padding: 8px 10px 10px;
}

.sim-routes-title {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--sl-text-secondary, #64748b);
  padding: 0 2px;
}

.sim-route {
  display: grid;
  gap: 6px;
  width: 100%;
  text-align: left;
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  background: #ffffff;
  padding: 8px 10px;
  cursor: default;
  transition: all 0.15s ease;
}

.sim-route:hover {
  background: #f8fafc;
  border-color: #cbd5e1;
}

.sim-route.failed {
  background: #fff8f8;
  border-color: #fecaca;
}

.sim-route-label {
  font-size: 10.5px;
  font-weight: 700;
  letter-spacing: 0.02em;
  color: var(--sl-text-secondary, #64748b);
}

.sim-route.failed .sim-route-label {
  color: var(--sl-danger, #dc2626);
}

.sim-route-nodes {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px;
}

.sim-node {
  display: inline-flex;
  align-items: center;
  max-width: 100%;
  padding: 2px 9px;
  border-radius: 999px;
  background: #ffffff;
  border: 1px solid #cbd5e1;
  color: var(--sl-text-heading, #0f172a);
  font-size: 11.5px;
  line-height: 18px;
  font-weight: 500;
  cursor: pointer;
  transition: all 0.15s ease;
}

.sim-node:hover {
  border-color: #3b82f6;
  color: #1d4ed8;
  background: #eff6ff;
  box-shadow: 0 1px 2px rgba(37, 99, 235, 0.12);
}

.sim-node.is-end {
  background: #f0fdf4;
  border-color: #86efac;
  color: #15803d;
  font-weight: 600;
}

.sim-arrow {
  color: #94a3b8;
  font-size: 11px;
}

.sim-jump-arrow {
  color: #dc2626;
  font-size: 14px;
  font-weight: 600;
  align-self: center;
}

.sim-path {
  margin: 8px 12px 8px;
  color: var(--sl-text-secondary, #64748b);
  font-size: 12px;
  line-height: 1.5;
}

.validation-groups {
  display: grid;
}

.issue-group-heading {
  height: 32px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 12px;
  border-bottom: 1px solid var(--sl-border-base, #e2e8f0);
  background: #ffffff;
}

.issue-group-heading strong {
  color: var(--sl-text-heading, #0f172a);
  font-size: 12px;
  font-weight: 600;
}

.issue-group-heading span {
  color: var(--sl-text-secondary, #64748b);
  font-size: 12px;
}

.issue-list {
  display: grid;
}

.issue-list button {
  display: grid;
  grid-template-columns: 38px minmax(0, 1fr) 12px;
  align-items: start;
  gap: 8px;
  padding: 8px 12px;
  border: 0;
  border-bottom: 1px solid var(--sl-border-base, #e2e8f0);
  background: #ffffff;
  text-align: left;
  cursor: pointer;
}

.issue-list button:hover {
  background: var(--sl-bg-hover, #f8fafc);
}

.issue-list button > b {
  padding: 2px 4px;
  border-radius: 4px;
  background: var(--sl-danger-light, #fef2f2);
  color: var(--sl-danger, #dc2626);
  font-size: 11px;
  font-weight: 500;
  text-align: center;
}

.issue-list button.warning > b {
  background: var(--sl-warning-light, #fffbeb);
  color: var(--sl-warning, #d97706);
}

.issue-list button > span {
  display: grid;
  gap: 2px;
}

.issue-list strong {
  color: var(--sl-text-heading, #0f172a);
  font-size: 12.5px;
}

.issue-list small {
  color: var(--sl-text-secondary, #64748b);
  font-size: 12px;
  line-height: 18px;
}

.issue-list i {
  color: var(--sl-text-disabled, #94a3b8);
}

.overview-empty {
  display: grid;
  gap: 4px;
  margin: 0;
  padding: 16px 14px 20px;
}

.overview-empty strong {
  color: var(--sl-text-heading, #0f172a);
  font-size: 13px;
  font-weight: 600;
}

.overview-empty span {
  color: var(--sl-text-secondary, #64748b);
  font-size: 12px;
  line-height: 18px;
}

.wide-action {
  width: calc(100% - 24px);
  margin: 12px;
  justify-content: center;
}

.connection-type {
  display: grid;
  gap: 4px;
  padding: 12px 16px;
  border-bottom: 3px solid var(--sl-primary, #2563eb);
  background: var(--sl-primary-light, #eff6ff);
}

.connection-type.port {
  border-color: #6d28d9;
  background: #f5f3ff;
}

.connection-type span {
  color: var(--sl-text-secondary, #64748b);
  font-size: 12px;
}

.connection-type b {
  color: var(--sl-text-heading, #0f172a);
  font-size: 13px;
}

.property-list {
  margin: 0;
  border-bottom: 1px solid var(--sl-border-base, #e2e8f0);
}

.property-list > div {
  display: grid;
  grid-template-columns: 90px 1fr;
  border-bottom: 1px solid var(--sl-border-subtle, #f1f5f9);
}

.property-list > div:last-child {
  border-bottom: 0;
}

.property-list dt,
.property-list dd {
  margin: 0;
  padding: 8px 12px;
  font-size: 12.5px;
  line-height: 20px;
}

.property-list dt {
  background: var(--sl-bg-hover, #f8fafc);
  color: var(--sl-text-secondary, #64748b);
}

.property-list dd {
  color: var(--sl-text-body, #334155);
  font-family: var(--sl-font-mono);
  white-space: normal;
  word-break: break-word;
}

.workflow-element-drawer-body {
  height: 100%;
  overflow: hidden;
  box-sizing: border-box;
  background: #ffffff;
}

.workflow-element-drawer-body > .edge-view {
  min-height: 100%;
  overflow-y: auto;
}

@media (max-width: 1280px) {
  .designer-grid {
    grid-template-columns: 240px minmax(0, 1fr) 280px;
  }

  .designer-grid.is-inspector-collapsed {
    grid-template-columns: 240px minmax(0, 1fr);
  }

  .flow-title-row > strong {
    max-width: 160px;
  }
}
.overview-version-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  border-bottom: 1px solid #e2e8f0;
  background: #f8fafc;
}
.version-bar-label {
  flex: none;
  font-size: 11.5px;
  font-weight: 600;
  color: #475569;
}
.version-history-select {
  flex: 1;
  min-width: 0;
}
.history-tag-mini {
  font-size: 10.5px;
  font-weight: 600;
  color: #b45309;
  background: #fffbeb;
  border: 1px solid #fde68a;
  border-radius: 3px;
  padding: 0 5px;
  line-height: 18px;
}
.history-latest-btn {
  flex: none;
  border: 0;
  background: transparent;
  color: #2563eb;
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
  padding: 0;
  white-space: nowrap;
}
.history-latest-btn:hover {
  text-decoration: underline;
}
.flow-class-select {
  width: 100%;
}
.group-status-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex: none;
  background: #94a3b8;
}
.group-status-dot.is-active {
  background: #16a34a;
}
.t-icon.category-icon.is-named-class {
  color: #0f766e;
}
.node-type-category.is-uncategorized .category-icon,
.node-type-category.is-uncategorized .category-label {
  color: #94a3b8;
}
.category-label {
  font-weight: 600;
  color: #334155;
}
.t-slot-hint {
  display: none;
  font-size: 10px;
  font-weight: 600;
  color: #0f766e;
  background: #f0fdfa;
  border: 1px dashed #99f6e4;
  border-radius: 3px;
  padding: 0 4px;
  line-height: 16px;
  white-space: nowrap;
}
.t-row:hover .t-slot-hint {
  display: inline-flex;
}
.t-badge.version-badge {
  font-family: var(--sl-font-mono);
  font-size: 10px;
  color: #64748b;
  background: #f1f5f9;
}
.tree-footer-hint {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  height: 28px;
  padding: 0 8px;
  border-top: 1px solid var(--sl-border-base, #e2e8f0);
  background: #f8fafc;
  color: #64748b;
  font-size: 10.5px;
  white-space: nowrap;
}
.tree-footer-hint i {
  font-style: normal;
  color: #cbd5e1;
}
.inspector-titlebar {
  justify-content: space-between;
}
.inspector-close-btn {
  width: 22px;
  height: 22px;
  display: grid;
  place-items: center;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: #64748b;
  font-size: 16px;
  line-height: 1;
  cursor: pointer;
}
.inspector-close-btn:hover {
  background: #f1f5f9;
  color: #0f172a;
}
.btn-inspector-toggle {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.btn-inspector-toggle.is-open {
  border-color: #bfdbfe !important;
  background: #eff6ff !important;
  color: #1d4ed8 !important;
  font-weight: 600;
}
.inspector-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex: none;
}
.inspector-dot.is-error {
  background: #dc2626;
}
.inspector-dot.is-pass {
  background: #16a34a;
}
</style>

<style>
.workflow-element-drawer {
  width: 600px !important;
  max-width: 92vw;
}

.workflow-element-drawer .el-drawer__body {
  min-height: 0;
  padding: 0;
  overflow: hidden;
  background: #ffffff;
}

/* 禁用工作流抽屉及相关下拉菜单的缓动/浮动动画，实现与方案1一致的瞬时极简响应 */
.workflow-element-drawer .el-select__wrapper,
.workflow-element-drawer .el-input__wrapper,
.workflow-element-drawer .el-tabs__active-bar,
.workflow-element-drawer .el-table {
  transition: none !important;
  animation: none !important;
}

.el-select__popper,
.el-select-dropdown,
.el-popper.is-pure,
.el-zoom-in-top-enter-active,
.el-zoom-in-top-leave-active {
  transition: none !important;
  animation: none !important;
}
</style>
