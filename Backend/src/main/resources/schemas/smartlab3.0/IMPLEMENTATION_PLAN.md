# SmartLab 3.0 JSON Schema Implementation Plan

> **For agentic workers:** Use inline execution for this document-only task. The user has requested creation in this directory after reviewing the architecture and schema gaps.

**Goal:** 创建独立于 2.0 的 Adapter 派生文档、实验方案、约束、监督与审计 JSON Schema。

**Architecture:** Adapter 原始命令是操作引用的依据；能力与状态文档是有来源、可核验的派生文档。实验方案与独立约束策略经执行器检查，审核记录引用不可变文档版本，执行事件关联调用与数据。向量索引负责检索。

**Tech Stack:** JSON Schema Draft-07；本地相对引用；中文说明；Python jsonschema 做离线验证。

**Spec:** 本次聊天中确认的 SmartLab 3.0 架构；README.md 中的文件职责及运行时边界。

## Global Constraints

- 所有产物限定在本目录；不接入或修改 2.0 执行器。
- 不使用独立的 capabilityName → adapterCommandName 人工映射。
- 结构校验不能替代驱动核验、授权、设备联锁或来源可信性检查。
- 审核与安全策略不能由模型填写 APPROVED 等字段自行生效。

## Review Focus

- 命令引用的 Adapter 版本、设备绑定与已核验能力文档必须一致。
- 批准的文档摘要必须覆盖实际执行参数和设备。
- 未通过授权、缺少状态或状态过期时不得继续发送普通控制命令。
- 超时不能被记录为已停止或无条件重试。
- 所有跨文件引用可离线解析；例子及拒绝用例验证条件分支。

## Tasks

- [x] 1. 编写公共定义、设备能力与状态文档及状态快照。
- [x] 2. 编写实验工作流、约束策略与审核记录。
- [x] 3. 编写执行日志、知识索引及配套示例和说明。
- [x] 4. 验证 Draft-07 合法性、全部引用、正例及关键反例，完成自查。

## 验证结果

- 9 份 Draft-07 schema、97 处本地引用、8 份示例通过校验。
- 示例之间的不可变文档摘要、切片摘要、嵌入文本摘要及实际调用参数通过检查。
- 40 个非法文档被拒绝，14 个替代场景通过；4 个非法操作输入被拒绝。
- 自查修正：schema URI 使用 ASCII 文件名；审核结果移至外部记录，避免摘要循环和自我批准；执行结果等可信事件要求 SERVICE 生产者；补齐条件跳过和步骤状态事件。
- 本次仅创建数据规范、说明与离线校验工具。运行时授权、设备控制和数据库接入仍需另行实现。
