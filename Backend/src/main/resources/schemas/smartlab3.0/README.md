# SmartLab 3.0 模型规范

本目录是 SmartLab 3.0 的独立 JSON Schema 草案，版本为 `3.0.0`，采用 JSON Schema Draft-07。它描述以下过程：

**实验需求 → 大模型读取 Adapter 与手册 → 生成结构化方案 → 系统约束与人工监督 → Adapter 执行 → 状态、数据与审计反馈。**

Adapter 的公开操作是能力来源。设备能力文档是从驱动和手册派生的说明，操作直接引用 Adapter 的 `commandName`，没有第二套 `capabilityName → adapterCommandName` 映射。`displayName` 仅用于展示。

这些文件目前是数据契约，尚未接入 SmartLab 2.0 的运行时。通过 schema 校验只说明结构合法，不表示驱动确实支持该操作、内容可信、已获授权或实验安全。

## 1. 文件职责

| 文件 | 描述内容 | 主要生产者 |
|---|---|---|
| [common.schema.json](common.schema.json) | 标识、文档引用、Adapter 引用、来源、条件树、参数 schema | 规范维护者 |
| [adapter-capability.schema.json](adapter-capability.schema.json) | 原始命令、输入输出、单位、用途、前置条件、效果、完成判据、停止与重试语义 | 大模型生成草稿，驱动维护者核验 |
| [device-state-machine.schema.json](device-state-machine.schema.json) | Adapter 事件到命令状态的映射、业务状态区域与转移 | 大模型生成草稿，驱动维护者核验 |
| [device-state-snapshot.schema.json](device-state-snapshot.schema.json) | 实时观测、质量、采样时间、命令状态与业务状态 | 设备接入和状态服务 |
| [experiment-plan.schema.json](experiment-plan.schema.json) | 实验需求、步骤、目标设备、实际调用参数、条件、验收标准及采集要求 | 大模型提出方案 |
| [execution-policy.schema.json](execution-policy.schema.json) | 授权范围、调用前拒绝、人工审批要求、运行监控与处置 | 系统管理员/实验负责人审核，策略服务发布 |
| [approval-record.schema.json](approval-record.schema.json) | 对具体文档版本的批准、拒绝或撤销 | 认证后的人工审核服务 |
| [execution-event.schema.json](execution-event.schema.json) | 策略决策、实际调用、回执、人工干预、方案修订及步骤状态 | 可信执行与审计服务 |
| [knowledge-document.schema.json](knowledge-document.schema.json) | 代码/文档切片、来源定位、版本、访问范围、向量索引引用 | 知识处理服务 |

Schema 文件名与 `$id` 使用 ASCII；标题、字段说明和实例内容可以使用中文。所有文件引用均可在本目录离线解析。

## 2. 两个阶段

### 设备接入与知识准备

1. 登记实际 Adapter 的身份、实现版本和内容摘要，以及设备实例与点位。
2. 读取代码、接口、注释和设备手册，生成能力文档与状态语义文档。
3. 文档内保留 `sources`，定位到源文件/函数或手册章节。不能确认的行为应明确写入说明或 `limitations`，不能凭空补全。
4. 核验公开命令、参数、返回值、事件和安全相关说明，形成独立审核记录。
5. 将 Adapter 资料及派生文档切片，建立向量索引。知识库保存向量记录 ID、嵌入模型版本和文本摘要；向量值由向量存储管理。

### 实验执行

1. 根据实验需求检索知识，读取完整接口与必要上下文。
2. 生成绑定具体设备和 Adapter 版本的结构化方案。
3. 校验引用、参数、依赖、授权、约束及必要的人工审核。
4. 每次发送命令前复查实时状态和授权，通过统一执行入口调用 Adapter。
5. 记录调用、回执、观测数据及验收结果；需要修改方案时生成新修订。

## 3. 文档版本、摘要和审核

- `metadata.documentId + revision` 标识不可变文档版本。发布后不得原位改写；修改内容须增加修订号。
- `DocumentRef.contentHash` 是被引用文档**实际存档字节**的 SHA-256，使用 64 位小写十六进制。示例文件使用 UTF-8、无 BOM、LF 换行。空白和键顺序变化同样会改变摘要；服务必须保存原始字节，不能校验时重新序列化后随意换算。
- `AdapterRef.contentHash` 是注册的驱动发布物字节摘要。具体发布物由注册服务确定并锁定，不是模型对代码的总结文本摘要。`version` 是驱动版本，不是 schema 版本。
- `SourceRef.contentHash` 对应来源文件原始字节；切片的 `contentHash` 与 `embeddedTextHash` 对应切片 `text` 的 UTF-8 字节。
- 审核记录通过 `target` 指向被审核的文档。被审核文档不包含审核记录摘要，避免相互引用导致无法计算摘要。
- `documentStatus=READY_FOR_REVIEW` 仅表示作者已准备好送审，不能被解释为已批准。
- `reviewer.kind=HUMAN` 只能校验数据形状。审核服务仍必须验证登录身份、审核权限、有效时间和撤销状态，不能接受模型伪造的审核记录。
- 方案的设备、命令、参数、依赖或策略引用变化都会改变文档摘要。必须重新校验和授权，旧审核不覆盖新方案。

## 4. 方案与状态语义

工作流以步骤依赖构成有向无环图，支持 `INVOKE`、`WAIT`、`CHECK`、`HUMAN` 四种步骤。设备调用直接引用 `device + operation + capabilityDocument`，并给出实际 `input`。

- `dependsOn` 引用同一方案中的步骤。依赖全部进入 `SUCCEEDED` 或 `SKIPPED` 后，步骤才有资格调度；失败、暂停或取消的依赖不会被视为满足。
- `runWhen` 缺省为执行。值为 false 时记为 `SKIPPED`，UNKNOWN 时进入 HOLD。它支持条件分支；分支汇合可依赖各分支终点。读取已跳过步骤的不存在输出会得到 UNKNOWN。
- `preconditions` 为执行前置条件；不满足或未知时阻断，不能当作成功或自动跳过。
- `successCriteria` 和全局 `acceptanceCriteria` 必须由观测结果检验，不能仅凭模型的文本回答判定实验成功。
- 当前版本不嵌入任意代码或无限循环。有限重复可展开成步骤；运行中调整方案通过新修订完成，并重新校验和授权。

`SMARTLAB_COMMAND_V1` 的基础生命周期：

| 状态 | 含义 |
|---|---|
| `IDLE` | 没有活动命令 |
| `QUEUED` | 命令进入待发送队列 |
| `DISPATCHED` | 已交给传输层；不等于设备已经执行 |
| `RUNNING` | 收到对应调用的执行反馈 |
| `SUCCEEDED` / `FAILED` | 收到经核对的成功/失败结果 |
| `CANCEL_REQUESTED` | 已请求停止，仍需等待设备反馈 |
| `CANCELLED` | 已确认相应调用被取消 |
| `UNKNOWN` | 超时、断线或反馈无法确认，不能断言动作未发生 |

常规路径为 `QUEUED → DISPATCHED → RUNNING → SUCCEEDED/FAILED`；允许设备直接返回终态而省略 RUNNING。停止路径必须经过实际回执或经验证的状态对账，不能因为停止指令发出就宣称设备已停止。UNKNOWN 仅能在取得匹配证据后更新。状态转移合法性由执行器校验。

状态机文档解释事件含义，不包含可以任意发送设备命令的 `SEND` 动作。Adapter 事件只映射到反馈状态；排队和发送状态由系统维护。`messageId`/调用 ID、设备、操作及版本必须匹配，迟到事件不能覆盖其他调用。

## 5. 约束与执行边界

`execution-policy` 同时描述允许范围和约束：

- 执行器必须加载独立注册的系统安全策略，再叠加方案引用的实验策略。模型不能通过少引用一个策略来绕过限制。
- 每份适用策略都必须有覆盖当前角色、设备、操作和执行模式的有效 grant；默认拒绝。多个适用策略取交集，任一 DENY 优先于授权或人工批准。
- `BEFORE_DISPATCH` 规则只允许 `DENY` 或 `REQUIRE_APPROVAL`。`when=true` 时触发；未知、过期、数据质量不合格或无法计算均进入 HOLD。
- `DURING_EXECUTION` 规则支持 `HOLD`、`STOP`、`ALERT`，`sustainMs` 表示条件连续成立多久才触发。
- `HOLD` 阻止后续调度，不保证正在运行的设备停止；`ABORT_PLAN` 同样不能被当成物理急停。需要停止时必须调用已登记、独立授权的停止操作，并确认实际结果。
- STOP 操作仍走受控执行入口。设备固有联锁和已配置的本地故障处置不依赖大模型、网络可用性或人工及时响应。
- 并发上限、调用频率、幂等键去重和审核撤销需在可信服务内原子地实施，不能仅靠模型遵守约定。
- `retry.maxAttempts > 1` 还必须满足已核验操作的幂等语义；填写幂等键不会使非幂等设备动作自动变得可重试。超时进入 `HOLD_AND_RECONCILE`，确认实际状态后再决策。

条件使用结构化 AST：`all/any/not` 或二元比较，不执行模型提供的任意代码。操作数可读取字面量、参数、可信上下文、设备观测、步骤结果和时间窗口。CONTEXT 的字段由系统提供，不能让模型伪造权限或在线状态。单位和类型必须相容；窗口聚合还要核验数据覆盖和质量。

## 6. Schema 之外仍须落实的检查

以下项目不能只靠本目录 JSON Schema 完成：

1. 文档、来源、驱动发布物、向量索引与审核记录的身份、摘要、版本及有效性验证。
2. Adapter 真实支持该命令；实际设备由相同驱动版本控制，设备绑定与操作引用一致。
3. 同一文档中的命令名、步骤 ID、状态名等唯一，所有引用存在；依赖图无环。
4. 将实际 `input` 和回执 `output` 按能力文档中的 `inputSchema/outputSchema` 再次验证。嵌入 schema 的 required 名称、上下限、单位和参数元数据路径也需一致性检查。
5. 前置条件、实时状态、数据新鲜度、业务联锁、资源互斥、步骤完成条件及实验验收。
6. 策略适用范围、授权主体、审批权限、撤销与有效期；规则有效时间先后关系。
7. 方案批准摘要与最终发送参数一致；策略决策事件、发送事件及设备回执关联同一次调用。
8. `commandName` 只能解析到受控注册表中的公开操作，不能解释为模型提供的任意 shell 命令、代码路径或 URL。
9. 知识库检索前的访问控制、驱动更新后的索引失效，以及向量对应的切片、模型版本和维度匹配。
10. 追加式日志存储、事件序号、数据产物关联和可信时间。Schema 不提供不可篡改存储能力。

## 7. 示例与校验

`examples/manifest.json` 指定八份示例分别使用哪份 schema。示例是固定日期的虚构仿真数据：驱动、来源 URI、向量记录和审核人均为占位内容，不代表真实注册资源或有效授权。示例参数不是物理设备的安全限值。

运行只读离线校验：

```powershell
python Backend/src/main/resources/schemas/smartlab3.0/validate.py
```

依赖本地已有的 `jsonschema` 与 `referencing` Python 包。校验器检查九份 schema、全部 `$ref`、八份示例、示例间文档摘要，以及示例调用参数。它不会连接设备、向量库或外部网络，也不是运行时授权执行器。
