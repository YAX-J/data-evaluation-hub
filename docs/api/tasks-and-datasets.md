# 持久化任务与数据集版本（D1 / D2）

> D3（2026-12-06）已增加自动防泄漏、完整血缘和受控共享；以下人工防泄漏流程为 D1/D2 历史记录。当前评测版本还必须执行自动扫描，人工复核不能覆盖扫描失败，见 [D3 说明](./leakage-lineage-sharing.md)。

开发范围：F2.3、F3.1、F3.2。2026-12-04 已完成实现与验收；本文在开发前建立，以下补充最终行为与验证结果。

## 任务调度

- 控制面拥有 PostgreSQL 持久化队列。任务类型为 DATASET_IMPORT、LEAKAGE_SCAN、PIPELINE、EVALUATION、GATE_EVALUATION；门禁默认高优先级。D1/D2 当时只内置导入 Worker，未实现的加工、评测能力仅排队等待真实 Worker，不返回模拟完成；D3 增加 LEAKAGE_SCAN 内置 Worker，D4 起 `PIPELINE` 由 `hub-pipeline`、D7 起 `EVALUATION` 由 `hub-eval-engine` 领取，D11 的门禁判定在评测引擎同步执行（`GATE_EVALUATION` 类型用于优先级与权限映射）。
- 提交同时验证项目与对应业务权限，按项目、创建者、Idempotency-Key 幂等；规范化请求摘要不同返回 409，配额不足返回 429。预占、任务和审计同事务提交。
- 状态包含 QUEUED、PENDING、RUNNING、PAUSED、SUCCEEDED、FAILED、CANCELLED。终态不可恢复；暂停可重新排队。运行中取消是持久化取消请求，Worker 确认后结束；尚未运行的任务可立即取消。
- 领取使用 PostgreSQL 行锁和 SKIP LOCKED。租约过期可重领；每次领取生成新的随机租约，旧租约不能上报或提交结果。心跳、进度、累计用量和 Checkpoint 持久化，不依赖用户浏览器会话续期。
- Worker 领取和回报入口仅在服务身份与密钥通过后可用（R4：`X-Hub-Service` + 按调用方密钥），且绑定任务项目、租约及原创建者有效权限。异步结算仅可消费已绑定且终止的真实任务用量，不能任意结算其他预占。
- Kafka 事件载荷在 core 定义，任务状态事件在本库持久化；本轮队列以 PostgreSQL 为准，不宣称已经提供跨服务 Kafka 事件交付。

公开接口位于 `/api/v1/projects/{projectId}/tasks`，提供提交、分页、详情、取消、暂停和恢复。内部领取及进度/心跳入口位于 `/internal/v1/tasks`，由 hub-clients 提供契约，禁止公开任意 SQL 或执行动态代码。

## 数据导入与发布

- 数据集默认 PRIVATE，创建、导入、发布、分支及标签写入均要求 DATASET_WRITE；读取要求 PROJECT_READ。资源查找显式绑定项目和数据集，写入记录项目审计。
- 上传仅接受 JSONL、CSV、Parquet，单文件至多 100 MiB；拒绝压缩包、路径穿越文件名及无效格式。使用流式解析，限制单行/单值、嵌套和展开总量，错误只给出行号与安全原因。
- 原始输入先存入受控私有对象路径，再提交 DATASET_IMPORT 任务。控制面内置 Worker 真实解析和映射，按有界 Parquet 分片写入 `{projectId}/{datasetId}/{versionId}/...`，在分片边界保存断点。恢复只接受当前租约，失败和取消不得发布半成品。
- 样本目录保存稳定 sampleId、分区、内容指纹和分片定位，不把整批载荷留在 JVM 内存。样本预览分页读取受控分片；Diff 通过样本目录完整统计新增、删除和内容改变。
- 草稿 contentHash 尚未确定时返回 null。发布前固定内容指纹、分区计数、存储位置、父血缘和审核状态；发布后的版本、样本目录和分片元数据均不可更改。版本视图为 final 只读类，分区和父引用均防御性复制，不生成 setter。对象名称绑定版本和领取代次，旧 Worker 产生的对象不得被新快照引用。
- 分支可移动，但仅指向本数据集已发布版本；标签首次绑定后不可改指向。父版本必须已发布且属于同项目的同一数据集，新草稿显式记录血缘。
- 隐私和防泄漏状态不得因导入成功而自动置为 PASSED。由具备 PROJECT_MANAGE 的项目管理员人工复核并填写依据；保存不可修改的审核记录及项目审计后才允许发布。D3 已实现自动防泄漏扫描，D5 已实现 PII 脱敏算子；R3 起通过隐私复核必须绑定证据（真实脱敏执行或人工确认），缺证据的发布/共享/引用返回 409，接口见 [数据集隐私证据](./README.md)。

## 使用约定

1. 启用 `middleware` profile，部署 PostgreSQL V4/V5 迁移；准备已开启版本控制且无公开策略的私有 MinIO 桶。不要修改 V1–V3。
2. 创建数据集后，以 multipart 上传 `file`、`version`、`split`，可选 `parentVersionId` 和 `contract`（DataContract JSON 文本）；必须携带 `Idempotency-Key`。客户端在响应丢失后以同一键和相同内容重试。
3. 返回值为 TaskRun，轮询 `datasets/{datasetId}/imports/{taskId}`。SUCCEEDED 表示草稿实际导入完成；FAILED/CANCELLED 草稿不能发布。`versions` 返回 importTaskId，可在刷新页面后重新查看任务。
4. JSONL 错误行从 1 开始；CSV 错误行指不含表头的数据记录号，带引号的多行内容按一条记录计算。字段映射必填缺失、重复 sampleId 和解析错误只返回安全原因与逻辑行号。
5. 对完成的草稿调用 `versions/{versionId}/review`，正文为 `privacyPassed`、`privacyEvidence`（必填）、可选 `noSensitiveFieldsConfirmed`、`leakagePassed`、`reason`；`privacyPassed=true` 时自动证据要求版本已有真实脱敏记录，人工确认要求勾选确认标记，否则返回 422。两项均通过且存在证据后调用 `publish`。发布后更新、覆盖、删除版本或样本均返回 409。
6. `refs/BRANCH`、`refs/TAG` 接收 name、versionId。移动分支必须附 expectedVersionId，目标与原绑定不符返回 409；标签不能改指向。`versions/diff?fromVersionId=...&toVersionId=...` 返回完整 added/removed/changed/unchanged 计数。

D1/D2 当时仅内置 DATASET_IMPORT Worker（D3 增加 LEAKAGE_SCAN，D4/D7 起远程服务分别领取 PIPELINE 与 EVALUATION）。`HUB_TASK_WORKER_ENABLED=false` 可停止本实例领取和源对象清理；`HUB_TASK_LEASE_SECONDS` 默认 60 秒，`HUB_TASK_POLL_DELAY_MILLIS` 默认 1000。其他任务类型等待对应后续真实 Worker，不会自行完成。

内部 HTTP 使用 `X-Hub-Service`、按调用方配置的服务密钥和随机租约（R4）；领取返回 null 表示当前没有可领任务。每次领取刷新 attempt，旧代次不能提交分片或回报。终态上报只允许完全相同的状态、进度、断点及用量重放。Worker 错误正文不得含样本、秘密或上游堆栈。

源文件在任务终态后由清理任务删除指定对象版本；上传后数据库失败会补偿删除。进程恰在对象上传和数据库提交之间退出时，仍可能留下未引用对象；目前没有全桶孤儿扫描器，应按受控运维流程清理，不能按版本前缀盲目删除已引用分片。

## 迁移与验收

新增 V4（任务、租约、事件）和 V5（数据集样本/分片/引用及保护约束），不修改已部署 V1–V3。公共 DTO/VO/BO 仅在 hub-core，业务实现在控制面，其他服务通过 hub-clients 调用。

验收覆盖状态机、幂等冲突、配额与并发取消、租约隔离和恢复；导入格式/大小/深度、映射必填、真实 PostgreSQL 与 MinIO 分片、发布冻结、跨项目访问、分支/标签及 Diff。

- 当时快照（D2 验收）：根目录 JDK 21 `mvn '-Pisolated-build,database-it' verify`，294 项通过，包括 272 项单元测试和 22 项真实 PostgreSQL/HTTP 测试；新增历史 PUBLISHED 快照从 V1 升级至 V5 的保护验证。另有下述 5 项 D2 真实用例，总计 299 项不同用例。依赖树检查通过，无业务实现模块相互依赖。当前默认构建为 `mvn -B -Pisolated-build clean verify`，464 项通过、1 项跳过。
- D2：`mvn '-Pisolated-build,dataset-it' verify`，要求显式设置专用 `HUB_IT_PG_URL/USERNAME/PASSWORD`、`HUB_IT_S3_ENDPOINT/ACCESS_KEY/SECRET_KEY`；测试创建随机 Schema 和私有版本桶，结束时只清理自己创建的资源。5 项真实用例包含 512 MiB JVM 中十万行导入、租约过期重领、旧 Worker 隔离及无重复样本恢复。
- 前端：`npm run format:check` 与 `npm run check`，当时快照（2026-12-04）覆盖类型、OpenAPI 同步、28 项测试和生产构建。
- 浏览器真实联调：创建测试项目/数据集、上传 JSONL、轮询、Parquet 样本正文预览、审核失败拦截发布、通过后发布、刷新恢复状态、绑定 dev 分支及同版本 Diff（unchanged=1）。未使用模拟 API 或模拟成功数据。
- 243 个 Java 文件排版审计无发现；新增修改文件经 AST/SQL token 一致性校验后整理排版。

Kafka 状态事件仅持久化在控制面本库，尚无可靠投递器；全量血缘图查询、共享市场、自动泄漏扫描与 PII 脱敏算子已在 D3/D5 补齐，见 [D3 说明](./leakage-lineage-sharing.md) 与 [数据算子](./data-operators.md)。
