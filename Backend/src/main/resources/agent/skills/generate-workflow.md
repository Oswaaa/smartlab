# 生成工作流草稿

按顺序执行。某步发现前面不对，回到出错的那一步改完，再从该步起按顺序重做后面的步骤。

1. 分析用户描述，将需求拆解为具体操作步骤（如加热、冷却、搅拌、检测），识别每步可能涉及的设备类型或已有流程。不要直接把用户的措辞当作设备能力（`capability`）关键词——设备能力名和用户口语可能不同（如"热阱"和"反应釜"都与温度相关，但能力名各不相同）。对不上用户意图时，回到此步重新分析。
2. 调用 `list_device_catalog` 与 `list_workflow_catalog`。根据第 1 步的分析，从设备列表中按设备名称、类别或设备能力匹配候选设备；从已有流程列表中按名称或描述匹配可复用的已有流程。`list_workflow_catalog` 仅返回 ACTIVE 状态的已有流程。已经拿到列表后不要再整表列出。`deviceModelId`、`subFlowModelId` 只能来自工具返回值。
3. 对候选项做详细确认：
   - **3a.** 对初筛出的设备调用 `get_device_model`，根据设备能力、能力参数、设备属性、数据端口、状态机控制接口确认该设备满足需求。
   - **3b.** 对初筛出的已有流程调用 `get_workflow_model`，查看节点概览（包含的设备及设备能力、子流程引用）确认该流程覆盖所需操作。确认后可在工作流草稿中用 `SUBFLOW_NODE` 引用。
   - **3c. 做不了就拒绝。** 设备和已有流程都无法完成需求中的某项必要操作（不是参数取值不同，而是根本没有这种操作）时，不编写草稿，直接回复下面的 JSON 并停止，不再调用工具：
     ```json
     {"rejected": true, "reason": "缺少的操作，以及查过哪些设备和已有流程"}
     ```
     严禁为了凑出可执行流程而悄悄省略、跳过或替换需求中的任何物理操作；只要有任意一步没有对应设备能力，必须直接中止并列出缺失设备，禁止调用 `validate_workflow`/`save_draft` 提交残缺流程。也不要用功能不同的设备或能力顶替（例如用电磁阀开关冒充抽真空、用加热冒充超声清洗），更不要提交只有开始和结束的空流程。
4. 按下方「工作流模型结构说明」编写工作流草稿，覆盖用户需求。描述含糊时按最合理解读，把解读写入 `metadata.description`。
5. 调用 `validate_workflow`。返回的 `issues` 数组中，每条 issue 含 `blocking`、`code`、`path`、`message`，部分还带 `suggestion`、`repair`。依据返回的 issue 判断问题所在并改稿；不要抄返回里没有的 definition。
6. 有 blocking 时优先调用 `patch_workflow` 对当前草稿做局部增量修改（如通过 `upsertNodes`/`removeNodeNames` 修改个别节点，或通过 `addInterfaceConnections`/`removeInterfaceConnections`/`addPortConnections` 修改连线，无需重传整份工作流 JSON，工具会自动重新校验）；若需全部重写也可再次调用 `validate_workflow`。需要重新查看设备或已有流程时可重新调用对应工具。重复直到校验无 blocking。
   - 每次修改只针对 issue 涉及的元素，不要顺手改动无关部分。
   - `patch_workflow` 返回 `regression` 表示修改前的草稿校验无 blocking、修改后出现了 blocking。`regression.revertTo` 列出可退回的版本：单独传 `{"revertTo":"LAST_CLEAN"}` 退回最近一次校验无 blocking 的版本，`LAST_VERIFIED` 退回最近一次校验与走图都通过的版本。
   - 反复 blocking 无法解决时停止，不调用 `save_draft`。
7. 无 blocking 之后调用 `simulate_workflow`（推荐直接传空参 `{}` 自动复用当前会话草稿，无需重复上传 `document`）。在内存编译并走图，不保存草稿。设备节点走真实状态机与进程内 Adapter 模拟器。返回 `walkable`、`pathTaken`、`paths`、`issues`。未走通时，issue 的 `message` 会报告卡住的节点及其当时的状态（出口条件、汇聚计数、变量值、各条入边是否到达及其上游分支出口），据此判断原因，用 `patch_workflow` 改稿后再校验、走图；`SIM_NO_ADAPTER_EVENT` 通常改稿走不通，停止并向人说明。不要把走图失败当成引擎该改。
8. 走图通过之后，对照用户原话逐句自行验收，不到位就改稿，改完重新校验和走图：
   - 每个操作是否都有对应节点；用户点名的已有流程（子流程编号）逐个核对是否都引用了，顺序是否一致；
   - 能力参数的取值与单位是否与原话一致，分段参数是否按段填写；
   - 判断条件、阈值、分支走向是否与原话一致，条件用到的节点变量是否经数据端口拿到了值。
9. 验收通过后调用 `save_draft`（推荐直接传空参 `{}` 自动复用当前会话草稿，无需重复上传 `document`）。系统只接受先后通过校验和走图的当前版本。它不直接落库，而是生成一张待确认卡片，用户点「保存草稿」之后才写入。把含糊句的解读留在 `metadata.description`，交给人在设计器里修改。**调用完用两三句话说明流程就停**：不要说"已保存"、不要报草稿编号、不要再调工具。

# 工作流模型结构说明

该说明用于描述工作流模型的结构。它不是一份标准的样板流程，而是对每一部分的解释，供编写工作流草稿时对照。

约束：

1. 控制连线（`interfaceConnections`）与数据连线（`portConnections`）分离：控制连线表达谁激活谁、谁驱动设备；数据连线表达谁把节点变量的值交给谁。
2. 每个节点包含四项配置：业务配置、节点变量（`internalVariables`）、数据端口（`ports`）、控制接口（`interfaces`）。某项无内容时按 6.1 节该种类的组合规则省略字段或写空数组。
3. 节点变量必须先在 `internalVariables` 中声明，才能在触发器 `condition.object`、`expression` 赋值目标、数据端口 `internalVariableName` 中引用。系统标识（`nodeLifecycleState`、`taskLifecycleState`、`signalName`、`payload.stateName`、`aggregateCount`）除外——它们是引擎内置名，不在 `internalVariables` 中声明。`aggregateCount` 由引擎自动初始化为 0，仅在聚合节点（`AGGREGATE`）的触发器中可用。
4. 跨节点传递数据必须经数据端口和数据连线，不能通过控制连线传递，也不能直接引用其他节点的变量名。
5. 节点与物理动作严格一一对应（禁止冗余/占位节点）：流程中的每个 `DEV_NODE` 必须严格对应一次实际有物理意义的设备操作。严禁为了“获取设备属性”、“读取数据”、“传递变量”或“连接数据端口”，人为编造“持续时间为0”、“0秒加热”、“目标参数不变的假动作”等无实际物理意义的占位节点（Dummy Node）。当分支节点（`BRANCH`）需要依据设备属性做判断时，必须就近复用前置已执行物理动作的真实 `DEV_NODE`，在其上配置 `attributesMapping` 并经数据端口引出。

---

## 1. 流程总结构

工作流草稿由四段组成：

| 段 | 作用 |
|---|---|
| `metadata` | 流程名称与说明 |
| `nodes` | 节点列表 |
| `interfaceConnections` | 控制连线 |
| `portConnections` | 数据连线 |

```json
{
  "metadata": {
    "flowModelId": null,
    "flowModelName": "名称",
    "description": "说明"
  },
  "nodes": [],
  "interfaceConnections": [],
  "portConnections": []
}
```

新建时 `flowModelId` 为 `null`。`flowModelName` 必填。`nodes`、`interfaceConnections`、`portConnections` 必须为数组；`nodes` 非空；节点 `name` 在同一流程内唯一。

---

## 2. 拓扑约束

以下入边、出边仅计入 `NODE_TO_NODE` 类型的控制连线。`NODE_TO_DEVICE`、`DEVICE_TO_NODE` 不计入。

1. 有且仅有一个 `nodeType=FUNC_NODE` 且 `functionType=START` 的节点。
2. 有且仅有一个 `nodeType=FUNC_NODE` 且 `functionType=END` 的节点。
3. START 无 `NODE_TO_NODE` 入边；END 无 `NODE_TO_NODE` 出边。
4. 其余每个节点均须同时具有 `NODE_TO_NODE` 入边与出边。
5. 控制连线不得成环；从 START 沿 `NODE_TO_NODE` 可达每一节点，每一节点可达 END。
6. 每个 `DEV_NODE` 须恰好各有一条 `NODE_TO_DEVICE` 与一条 `DEVICE_TO_NODE`。

---

## 3. 控制连线

每条控制连线须含 `connectionType`、`source`、`target`。禁止使用已废弃的 `fromNodeId`、`toNodeId` 字段，使用 `source`/`target` + `nodeName` + `interfaceName`。`interfaceName` 取第 5 节该种类的控制接口名。

**NODE_TO_NODE**（节点→节点）：

```json
{
  "connectionType": "NODE_TO_NODE",
  "source": { "nodeName": "<上游节点 name>", "interfaceName": "<上游 WORKFLOW + OUT 类型控制接口名>" },
  "target": { "nodeName": "<下游节点 name>", "interfaceName": "<下游 WORKFLOW + IN 类型控制接口名>" }
}
```

**NODE_TO_DEVICE**（节点→设备）：

```json
{
  "connectionType": "NODE_TO_DEVICE",
  "source": { "nodeName": "<DEV_NODE name>", "interfaceName": "Interface_state_out" },
  "target": { "deviceModelId": "<与该 DEV_NODE.deviceModelId 相同>", "interfaceName": "<设备模型状态机接口中 IN+WORKFLOW 的接口名>" }
}
```

**DEVICE_TO_NODE**（设备→节点）：

```json
{
  "connectionType": "DEVICE_TO_NODE",
  "source": { "deviceModelId": "<与该 DEV_NODE.deviceModelId 相同>", "interfaceName": "<设备模型状态机接口中 OUT+STATE 的接口名>" },
  "target": { "nodeName": "<DEV_NODE name>", "interfaceName": "Interface_state_in" }
}
```

---

## 4. 数据连线

无数据传递时 `portConnections` 为 `[]`，各节点 `ports` 为 `[]`。

```json
{
  "source": { "nodeName": "<源节点 name>", "portName": "<OUT 数据端口 name>" },
  "target": { "nodeName": "<目标节点 name>", "portName": "<IN 数据端口 name>" }
}
```

`source` 为 OUT 数据端口，`target` 为 IN 数据端口。两端绑定的节点变量的 `dataType` 必须相同。每个 IN 数据端口至多一条数据连线。

---

## 5. 节点种类

`nodeType` 取值：`FUNC_NODE`、`DEV_NODE`、`SUBFLOW_NODE`。
`functionType` 取值：`START`、`END`、`BRANCH`、`AGGREGATE`，仅 `FUNC_NODE` 拥有此字段。

控制连线的 `interfaceName` 按下表。未列出的控制接口名不得用于该种类的连线。

| 种类 | NODE_TO_NODE 入 | NODE_TO_NODE 出 | 设备连线控制接口 |
|---|---|---|---|
| START | 无 | `Interface_workflow_out` | 无 |
| END | `Interface_workflow_in` | 无 | 无 |
| BRANCH | `Interface_workflow_in` | 各出口控制接口的 `name`（见 6.5 节） | 无 |
| AGGREGATE | 第一条为 `Interface_workflow_in`；其余为额外入口控制接口的 `name`（见 6.5 节） | `Interface_workflow_out` | 无 |
| DEV_NODE | `Interface_workflow_in` | `Interface_workflow_out` | `NODE_TO_DEVICE` 用 `Interface_state_out`；`DEVICE_TO_NODE` 用 `Interface_state_in` |
| SUBFLOW_NODE | `Interface_workflow_in` | `Interface_workflow_out` | 无 |

### 5.1 设备节点

用 `DEV_NODE` 表达一次设备能力执行。`deviceModelId` 与 `capability` 必须来自设备模型。需要把设备属性交给后续节点时，在本节点声明节点变量并设置 `attributesMapping`，再经数据端口送出。

**能力与参数的选取约定**：
- **给出目标值时用带目标参数的能力**：需求给出某个量的目标值（如"调节压力至 0 MPa"），选用能设定该目标值的能力并填入该值（如加压能力设 `parameter_1: 0.0`），而不是无参的停止类能力。
- **分段程序写在一个节点里**：同一设备的一段连续程序（如"三段升温：80℃ 5 分钟、160℃ 15 分钟、300℃ 30 分钟"），若该能力本身声明了按段编号的参数（目标温度1/加热时间1、目标温度2/加热时间2……），用一个 `DEV_NODE` 按段依次填写。拆成多个节点相当于多次独立下发命令，段与段之间不再是同一条连续程序。

**禁止占位节点与数据读取复用规约**：
- 每一个 `DEV_NODE` 都会在物理硬件上真实下发指令。严禁为了传递属性或连接数据线而随意插入“持续时间为0”、“0秒加热/加压”、“参数重复无动作”的占位设备节点。
- 当后续分支（`BRANCH`）需要依据设备属性（如温度、压力）做判断时，直接在产生或到达该状态的前置真实 `DEV_NODE`（如刚刚完成加热30秒到300℃的节点）上声明节点变量并配置 `attributesMapping`，通过 OUT 数据端口直接连接到 `BRANCH` 的 IN 数据端口。严禁在两者之间插入中介设备节点。

### 5.2 功能节点（开始、结束、分支、聚合）

均为 `nodeType=FUNC_NODE`，用 `functionType` 区分。

- START：流程唯一入口。
- END：流程唯一出口。
- BRANCH：按本节点的节点变量把控制流分成多条互斥或可区分的出口。
- AGGREGATE：把多条控制入边汇成一条出边。汇聚门槛等于会到达的控制入边数；互斥分支汇合时汇聚门槛为 1。

### 5.3 子流程节点

用 `SUBFLOW_NODE` 引用已有流程目录中的 ACTIVE 流程。`subFlowModelId` 只能取目录里的 `flowModelId`。引用前确认该流程的节点覆盖了所需操作。列表里没有对应流程就不要写该种类，改用设备节点和功能节点直接编写。不要把子流程内部的节点抄进本稿。不要引用正在编写的这份工作流草稿。

---

## 6. 节点结构

每个节点必有 `name`、`nodeType`、`ports`。其余按种类组合。

### 6.1 各种类配置组合

| 种类 | 业务配置 | 节点变量 `internalVariables` | 数据端口 `ports` | 节点 JSON 中的控制接口 `interfaces` |
|---|---|---|---|---|
| START | 无 | 不写 | `[]` | 不写 |
| END | 无 | 不写 | `[]` | 不写 |
| BRANCH | 可选 `expression` | 判断所用变量必须在本节点声明 | 值来自其他节点时增加 IN 数据端口；否则 `[]` | 必须写：至少 2 个 OUT，每个含 6.6.4 节 BRANCH 出口默认触发器 |
| AGGREGATE | 可选 `expression` | 禁止声明名为 `aggregateCount` 的节点变量 | 无数据传递时为 `[]` | 必须写：额外 IN（6.6.4 节聚合入口默认触发器）+ `Interface_workflow_out`（6.6.4 节聚合出口默认触发器） |
| DEV_NODE | `deviceModelId`、`capability` | 需要向外传递设备属性时声明节点变量并填写 `attributesMapping`；否则不写 | 有向外传递时增加 OUT 数据端口；否则 `[]` | 不写 |
| SUBFLOW_NODE | `subFlowModelId` | 不写 | `[]` | 不写 |

> 6.1 表格中"不写"表示节点 JSON 中省略该字段；系统默认控制接口（如 `Interface_workflow_in`、`Interface_workflow_out`、`Interface_state_in`、`Interface_state_out`）由后端补全，不需要写入节点 JSON。

### 6.2 业务配置

| 种类 | 字段 |
|---|---|
| START、END | 无额外字段 |
| BRANCH、AGGREGATE | `expression` 可选。格式：`目标变量 = 计算式`。目标必须已在本节点 `internalVariables` 中声明。无需赋值则不写 |
| DEV_NODE | `deviceModelId`（仅来自设备模型）、`capability` |
| SUBFLOW_NODE | `subFlowModelId`（仅来自已有流程目录的 `flowModelId`）。可选 `subFlowModelDescription`，取目录中的 `description` |

`capability` 结构：

```json
{
  "capabilityName": "<与 capabilities[].capabilityName 一致>",
  "capabilityParameters": { "<参数名>": "<值>" }
}
```

能力参数键来自该设备能力定义。`required` 为 `false` 的参数可以不写进 `capabilityParameters`，不要用 `0` 或空字符串占位。禁止写 `capability.parameters`。禁止在节点顶层写 `capabilityName`。

### 6.3 节点变量

```json
{
  "name": "<节点内唯一>",
  "dataType": "INTEGER | DOUBLE | BOOLEAN | STRING | JSON",
  "initialValue": "<可选，类型与 dataType 一致>",
  "attributesMapping": "<可选，仅 DEV_NODE，值为设备模型中的设备属性名>",
  "stateMapping": "<可选，仅 DEV_NODE，值为设备模型中的 stateRegions[].regionName>"
}
```

- 触发器 `condition.object`、数据端口 `internalVariableName`、`expression` 赋值目标，除系统标识外，必须等于本节点某个 `internalVariables[].name`。
- 设备属性名不得直接作为 `condition.object`。在 `DEV_NODE` 用 `attributesMapping` 映射为节点变量；经数据连线传递后，接收节点用本节点的变量名判断。
- 仅 `DEV_NODE` 可写 `attributesMapping`。
- 需要设备当前业务状态（如「保温」「调节中」或异常）时，在 `DEV_NODE` 声明变量并写 `stateMapping`。`regionType` 为 `OPERATIONAL` 的区域，`dataType` 写 `STRING`，变量值是唯一状态名，触发器写 `变量 = 状态名`；`regionType` 为 `EXCEPTION` 的区域，`dataType` 写 `JSON`，变量值是当前异常状态名数组。状态名只能取该区域 `states` 里的值。
- 同一变量只能写 `attributesMapping` 或 `stateMapping` 其中一个。不要用 `UPDATE` 去抄设备状态，映射会自动同步。
- 禁止在 `internalVariables` 中声明名为 `aggregateCount` 的项。

### 6.4 数据端口

数据端口绑定的节点变量必须已在 `internalVariables` 中声明。

```json
{
  "name": "<数据端口名>",
  "direction": "IN | OUT",
  "internalVariableName": "<本节点 internalVariables[].name>"
}
```

`OUT` 输出绑定节点变量的当前值。`IN` 将接收值写入绑定的节点变量。

### 6.5 控制接口

仅 BRANCH 和 AGGREGATE 需要在节点 JSON 中书写控制接口。其余种类的系统默认控制接口由后端补全，节点 JSON 中不含 `interfaces`。

每个控制接口的字段结构：

```json
{
  "name": "<节点内唯一>",
  "direction": "IN | OUT",
  "interfaceType": "WORKFLOW",
  "allowedSignals": ["ACTIVE"],
  "bindingTriggers": [ /* 见 6.6 节 */ ]
}
```

固定规则：

- `interfaceType` 必须为 `WORKFLOW`
- `allowedSignals` 必须为 `["ACTIVE"]`
- `bindingTriggers` 至少一项，结构见 6.6 节
- EMIT 动作的 `signalName` 必须为 `ACTIVE`
- IN 控制接口用 `signalName` 判断时，`threshold` 必须为 `ACTIVE`

**BRANCH 控制接口命名与结构**：

| 控制接口 | `direction` | `name` | `bindingTriggers` |
|---|---|---|---|
| 出口 1 | OUT | `Interface_workflow_out_1` | 6.6.4 节 BRANCH 出口默认触发器 |
| 出口 2 | OUT | `Interface_workflow_out_2` | 6.6.4 节 BRANCH 出口默认触发器 |
| 出口 N | OUT | `Interface_workflow_out_N`（递增） | 6.6.4 节 BRANCH 出口默认触发器 |

至少 2 个 OUT。每个出口的默认触发器需修改 `condition` 以区分路径（见 6.6.4）。

**AGGREGATE 控制接口命名与结构**：

| 控制接口 | `direction` | `name` | `bindingTriggers` |
|---|---|---|---|
| 出口 | OUT | `Interface_workflow_out` | 6.6.4 节聚合出口默认触发器 |
| 额外入口 1 | IN | `Interface_workflow_in_1` | 6.6.4 节聚合入口默认触发器 |
| 额外入口 N | IN | `Interface_workflow_in_N`（递增） | 6.6.4 节聚合入口默认触发器 |

第一条控制入边使用系统默认的 `Interface_workflow_in`（不写入节点 JSON）。从第二条入边起，每条写入一个 IN 控制接口。出口必须写入 `Interface_workflow_out`。

### 6.6 触发器

位于 `interfaces[].bindingTriggers`。同一控制接口上各触发器独立求值。`condition` 从不成立变为成立时执行一次动作。多个条件须同时成立时使用 AND。

#### 6.6.1 字段

```json
{
  "condition": {},
  "action": {},
  "actions": []
}
```

> **`action` 与 `actions` 的关系**：`condition` 必填。`action` 与 `actions` 至少写其一。`action` 是单一动作，`actions` 是按顺序执行的动作列表。存在 `actions` 时，`action` 必须等于 `actions[0]`。单个动作时可只写 `action`；多个动作时必须写 `actions` 且 `action` 等于 `actions[0]`。

#### 6.6.2 条件

单个判断：

```json
{
  "object": "<标识>",
  "operator": "<运算符>",
  "threshold": "<阈值>"
}
```

AND 组合：`logic` 必须为 `AND`。`conditions` 仅含单个判断，禁止嵌套 AND。

```json
{
  "logic": "AND",
  "conditions": []
}
```

`object` 取值：

| `object` | 用途 | `threshold` |
|---|---|---|
| `nodeLifecycleState`（系统标识） | 本节点生命周期状态 | `PENDING`、`RUNNING`、`SUCCEEDED`、`FAILED`、`TERMINATING`、`TERMINATED` |
| `signalName`（系统标识） | 本 IN 控制接口收到的信号 | `ACTIVE` |
| 本节点 `internalVariables[].name` | 按节点变量判断 | 与该变量 `dataType` 兼容 |
| `aggregateCount`（系统标识） | 聚合节点已到达的控制入边计数 | 整数，不得大于该节点 `NODE_TO_NODE` 入边数 |

`operator`：`>`、`<`、`>=`、`<=`、`=`、`!=`、`BETWEEN`、`IN`。
`BETWEEN` 的 `threshold` 为含两个元素的数组。`IN` 的 `threshold` 为数组。状态名与 `ACTIVE` 使用 `=`。

#### 6.6.3 动作

**EMIT 动作**（通过控制接口发送信号）：

```json
{
  "actionName": "EMIT",
  "payload": {
    "targetInterfaceName": "<本节点 OUT 控制接口的 name>",
    "signalName": "ACTIVE"
  }
}
```

**UPDATE 动作——更新节点变量**：

```json
{
  "actionName": "UPDATE",
  "payload": {
    "updateType": "INTERNAL_VARIABLE",
    "targetName": "<本节点变量名 或 aggregateCount>",
    "valueExpression": "<表达式>"
  }
}
```

常量写入使用 `value` 字段，不得与 `valueExpression` 同时出现。

**UPDATE 动作——更新生命周期状态**：

```json
{
  "actionName": "UPDATE",
  "payload": {
    "updateType": "NODE_LIFECYCLE",
    "targetName": "<目标状态名>"
  }
}
```

#### 6.6.4 默认触发器

新增控制接口时必须写入下列对应结构。修改分支条件时只改 `condition`，不得删除 `actions` 中的 UPDATE 与 EMIT。

**BRANCH 出口**（`direction=OUT`）。将 `<出口名>` 换为该控制接口的 `name`。

```json
{
  "condition": {
    "object": "nodeLifecycleState",
    "operator": "=",
    "threshold": "RUNNING"
  },
  "action": {
    "actionName": "UPDATE",
    "payload": { "updateType": "NODE_LIFECYCLE", "targetName": "SUCCEEDED" }
  },
  "actions": [
    {
      "actionName": "UPDATE",
      "payload": { "updateType": "NODE_LIFECYCLE", "targetName": "SUCCEEDED" }
    },
    {
      "actionName": "EMIT",
      "payload": { "targetInterfaceName": "<出口名>", "signalName": "ACTIVE" }
    }
  ]
}
```

`BRANCH` 节点用于按出口触发器条件路由控制流：将 `condition` 改为 AND，保留 `nodeLifecycleState = RUNNING` 并追加对本节点变量的判断；当各出口条件互斥时，单次运行仅激活满足条件的 1 条支路；当多个出口条件同时成立时，可同时激活多条支路实现并行扇出。

**AGGREGATE 出口**（控制接口 `name` 必须为 `Interface_workflow_out`）。`AGGREGATE` 节点用于多路控制流的计数汇聚：每当任一控制入边收到 `ACTIVE`，内置变量 `aggregateCount` 自动加 1；达到设定门槛后触发出口并向 `Interface_workflow_out` 发出 `ACTIVE`。动作结构与 BRANCH 出口相同，`condition` 为：

```json
{
  "logic": "AND",
  "conditions": [
    { "object": "aggregateCount", "operator": ">=", "threshold": "<汇聚门槛 M>" },
    { "object": "nodeLifecycleState", "operator": "=", "threshold": "RUNNING" }
  ]
}
```

`threshold` 为汇聚门槛整数（须满足 `1 <= threshold <= 该节点实际 NODE_TO_NODE 控制入边数 N`），应根据上游到达语义与业务需求确定，不能一概写死为入边数：
- 若上游为多路并行执行且需等待全部支路完成后再推进（N 进 N 全汇聚），取 `N`；
- 若上游来自互斥 `BRANCH`、单次执行只会有 1 条支路到达该汇聚节点（N 进 1 汇合），取 `1`；
- 若业务要求部分支路到达即推进（N 进 M 门槛汇聚，如三进二、五进三），取对应门槛 `M`。

EMIT 动作的 `targetInterfaceName` 为 `Interface_workflow_out`。

**AGGREGATE 额外入口**（`direction=IN`）：

```json
{
  "condition": {
    "object": "signalName",
    "operator": "=",
    "threshold": "ACTIVE"
  },
  "action": {
    "actionName": "UPDATE",
    "payload": {
      "updateType": "INTERNAL_VARIABLE",
      "targetName": "aggregateCount",
      "valueExpression": "aggregateCount + 1"
    }
  }
}
```
