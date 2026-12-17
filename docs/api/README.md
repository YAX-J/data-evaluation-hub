# 工程分析与控制面契约

## 当前状态

当前已有 F1.1 核心契约、F1.2 插件 SPI 和 F1.3 中间件迁移基线。F2.1 增加真实本地账号、JDBC 持久化会话、项目及成员管理、四角色 RBAC、配额账本和只追加审计。D1/D2 已实现持久化任务及数据集真实导入、人工审核、不可变发布、分支标签和 Diff；D3 已实现自动防泄漏、完整血缘、版本范围共享审批及跨项目只读引用；D4 已实现本地 DAG 执行和真实数据版本回写，详见 [流水线 DAG](./pipeline-dag.md)。D5/D6 已实现内置清洗、去重、PII 脱敏与合成数据算子，D7 提供项目 SUT 管理和异步推理，D8/D9 已实现套件、客观指标、沙箱、裁判与盲测，D10 已实现报告、Regression Diff 与难例回流，D11 提供质量门禁与 CI 回写，D12 提供 SDK/Starter/CLI。R3 为数据集隐私复核绑定真实脱敏证据，R4 将内部服务凭证按调用方拆分并记录调用审计，R5 补齐项目概览接口并收敛只读模型，R6 完成控制台交互缺口，R7 引入格式/风格护栏、覆盖率报告与回归脚本。OpenAPI 共 94 条路径 / 117 个操作，全部有后端控制器实现。默认构建覆盖 10 个子模块（根 POM 共 11 个 Maven 工程，新增 `hub-infra`），配置中文 PDF 测试字体后，实测 470 项测试通过、0 失败、0 跳过。SPI 详情见 [plugin-spi.md](./plugin-spi.md)。

前端在已有的 `hub-web` 中实现，遵循 React 19 + TypeScript 方案，围绕“数据 → 版本 → 加工 → SUT → 评测 → 报告/门禁 → 难例回流”提供操作界面。通过独立服务层请求真实控制面，不引入 Java 模块间耦合，不模拟业务服务。

[`openapi.json`](./openapi.json) 由 `hub-web/scripts/export-openapi.ts` 与运行时模型导出。D7~D12 的接口与验收见下文。任务和版本的发布前提、接口用法及验收见 [D1/D2 说明](./tasks-and-datasets.md)。

后端 DTO、VO、BO 统一在 `hub-core` 的 `dto`、`vo`、`bo` 包中定义。接口校验入口、对象转换、权限判断和业务实现留在对应服务；加工和评测服务通过受保护的控制面内部接口验证原始会话及项目权限，不共享控制面数据库。

## F2.1 已实现接口与边界

| 接口 | 说明 |
| --- | --- |
| `GET /auth/me`、`POST /auth/login`、`POST /auth/logout` | 真实账号认证、会话与 CSRF 初始化和轮换 |
| `GET /auth/registration`、`POST /auth/register` | 查询自助注册开关；用同源 CSRF 和邮箱绑定邀请码创建或确认普通账号，成功返回 201 |
| `POST /users/registration-invitations` | 组织管理员签发邮箱绑定、24 小时有效的一次性邀请码，明文仅在签发响应返回 |
| `POST /users` | 仅组织账号管理员创建普通账号，不授予组织管理权或项目访问权 |
| `GET/POST /projects`、`GET/PUT/DELETE /projects/{projectId}` | 授权项目列表、创建、读取、更新及归档 |
| `GET/POST /projects/{projectId}/members` | 已有真实账号的成员列表及添加 |
| `PUT/DELETE /projects/{projectId}/members/{subjectId}` | 调整角色及移除，保护最后有效管理员 |
| `GET/PUT /projects/{projectId}/quota` | 配额、用量和上限配置 |
| `GET /projects/{projectId}/audit-events` | 项目管理员读取不可改写审计，归档后仍保留 |
| `GET /projects/{projectId}/overview` | 项目概览聚合（R5），字段口径见下文 |
| `GET /health` | 已认证用户读取真实服务探活，未配置客户端返回 UNKNOWN |

角色统一为 `PROJECT_ADMIN / DEVELOPER / EVALUATOR / VIEWER`。管理员拥有项目管理及全部项目权限；开发者拥有数据、加工、SUT 和评测写权限；评测员拥有评测写权限和人工评审权限；只读成员只能读取。组织级 `PROJECT_CREATE / USER_MANAGE` 不从项目角色推导，组织管理员也必须通过成员关系才能访问项目。

V2 将旧 `ADMIN` 迁移为 `PROJECT_ADMIN`、`EDITOR` 迁移为 `DEVELOPER`，保留 `VIEWER`。项目删除为归档，存在未结算预占时返回 409；成员有未结算预占时也不能移除。添加成员仅绑定已有账号，不发送邮件或伪造邀请成功。

控制面 `POST /internal/v1/authorize` 与项目配额预占、结算接口不经网关暴露，也不进入公开 SpringDoc。调用必须同时提供 `X-Hub-Service`、受控 `X-Hub-Service-Token` 和原始用户会话，写操作还须提供原会话 CSRF。加工及评测服务对直连入口独立验证，控制面不可用时失败关闭，不信任外部用户或角色头；按调用方的密钥与范围见下文“内部服务身份与调用审计”。

任务所属服务应在真实提交前调用 `ControlPlaneClient.reserveQuota`；超限 429 时禁止提交。申请按项目、主体、请求键幂等，同键不同预算或权限返回 409。完成、失败或取消后调用 `settleQuota`，实际用量不得突破预占上界，相同结算可重放，不同结算返回 409。未使用预算随结算释放。F2.1 不提供模拟加工或评测成功接口，实际任务提交接入由 F2.3/F4/F5 完成。

存储账本累计经接口结算的新增字节，不扫描历史对象；月度 Token 按实际结算时的 UTC 自然月入账，跨月未结算预占继续占用容量。长任务应按执行批次及时结算。零上限表示禁止新增消耗，上限不能调低到已用与预占之和以下。

### 项目概览

`GET /projects/{projectId}/overview` 需要 `PROJECT_READ`。控制面提供任务统计，评测引擎以原会话重新授权并提供父级运行。

| 字段 | 口径 |
| :--- | :--- |
| `datasetCount` | 项目内全部数据集数量 |
| `sampleCount` | 已发布版本 `sample_count` 合计；同一数据集有多个已发布版本时会重复累计 |
| `versionCount` | 版本总数，包含草稿 |
| `runningTaskCount` | `QUEUED`、`PENDING`、`RUNNING`、`PAUSED` 任务数 |
| `completedTaskCount` | `SUCCEEDED` 任务数 |
| `gatePassRate` | 最近 14 个 UTC 自然日内，PASS 判定次数占全部 PASS、WARN、FAIL 判定的比例，包含今天 |
| `recentTasks` | 最近 10 个父级评测运行。每次多 SUT 评测只占一行，其 `id` 可查询评测详情，评测引擎批量读取关联子任务状态 |
| `recentTasksAvailable` | 近期评测能否正常读取。为 `false` 时近期列表暂不可用，为 `true` 且列表为空时表示暂无评测 |
| `activities` | 最近 10 条项目审计，字段 `id`、`title`（审计 action）、`type`、`createdAt`，没有 `status` |
| `trend` | 最近 14 天（含今天，UTC 日期）按任务提交日统计的 `completed` / `failed` 数 |

门禁无判定时通过率为 `null`。评测服务不可用时，`gateStatsAvailable` 为 false，数据资产和审计等独立统计仍可读取。判定计数可通过 `GET /gate-results/summary` 查询。

## F2.2 已实现接口与边界

F2.2 已实现真实插件目录、项目版本登记、离线 Schema 校验和加密凭证托管，接口与验收记录见 [插件注册与凭证托管](./plugin-registry-vault.md)。部署状态以运维记录为准，仓库不记录常驻服务状态；验收使用隔离环境。

项目管理员获得 PLUGIN_MANAGE 和 CREDENTIAL_MANAGE；管理员、开发者和评测员获得 CREDENTIAL_USE，只读成员仅可读取固定掩码元数据。凭证托管默认关闭，主密钥由部署环境提供，公开与内部接口都不返回明文。F2.2 不包含在线 JAR 上传或实际模型推理。

## 内部服务身份与调用审计（R4）

控制面内部接口使用双头：`X-Hub-Service` 声明调用方（只接受 `hub-pipeline`、`hub-eval-engine`），`X-Hub-Service-Token` 携带该调用方的服务密钥。Feign 客户端按 `hub.internal.service-id` 自动注入调用方头，密钥仍由各调用点显式传递。网关会剥离外部伪造的 `X-Hub-Service`、`X-Hub-Service-Token` 与旧的 `X-Internal-Token`。

- 控制面通过 `HUB_INTERNAL_PIPELINE_TOKENS`、`HUB_INTERNAL_EVAL_TOKENS` 接受各服务的有效候选。查询插件目录时按配置顺序使用候选，收到 403 才尝试下一项。连接失败或服务不可用时返回 503。
- 加工与评测使用 `HUB_INTERNAL_PIPELINE_TOKEN`、`HUB_INTERNAL_EVAL_TOKEN` 向控制面出示单密钥。其插件目录可额外通过 `HUB_INTERNAL_PIPELINE_CATALOG_TOKENS`、`HUB_INTERNAL_EVAL_CATALOG_TOKENS` 接受逗号分隔的候选。轮换时先给控制面和目录接收端加入新旧候选，再逐步更新出站密钥，确认所有实例已切换后移除旧值。
- 旧的共享 `HUB_INTERNAL_SERVICE_TOKEN` 已废弃且不再被接受：只配置旧变量时内部接口失败关闭返回 503；未知调用方、缺失或错误凭证、越权范围返回 403。比较使用常量时间实现并对轮换窗口内每个候选都比较。
- 范围最小化：

| 范围 | 允许调用方 |
| :--- | :--- |
| `AUTHORIZATION`、`QUOTA` | `hub-pipeline`、`hub-eval-engine` |
| `TASK_WORKER` | `hub-pipeline` 负责 `PIPELINE`；`hub-eval-engine` 负责 `EVALUATION`（包括固定推理协议）和 `GATE_EVALUATION`。领取和回报均校验任务归属 |
| `PIPELINE_PROTOCOL` | `hub-pipeline` |
| `EVALUATION_REFERENCE`、`EVALUATION_REPORTING`、`INFERENCE`、`REFERENCE` | `hub-eval-engine` |

因此插件/凭证引用校验（`REFERENCE`）只接受评测引擎；加工使用流水线协议内的插件校验入口，不能借用评测侧引用接口。

`InternalCallAuditFilter` 只处理 `/internal/**`，每次调用记录 `caller`、HTTP 方法、不含查询串的路径、`projectId`、状态码、耗时与结果（`ALLOWED` / `DENIED` / `ERROR`）；不记录 token、Cookie、查询串或请求正文，调用方名称只输出已知服务标识或 `unknown`。内部调用写应用日志而非 `project_audit_events`，避免高频 Worker 轮询污染业务审计。

## 全局约定

- 前缀 `/api/v1`，同源会话认证。`HUB_SESSION` 为 HttpOnly/Secure/SameSite=Lax Cookie。GET `/auth/me` 包括 401 响应都初始化 `XSRF-TOKEN`（Path=/，允许前端读取）；登录与所有写请求验证 `X-XSRF-TOKEN`。
- 自助注册由控制面的 `HUB_GOVERNANCE_SELF_REGISTRATION_ENABLED` 启用，默认关闭。管理员核对邮箱并签发邀请码，负责通过可信渠道交给邮箱持有者。注册提交登录名、显示名称、邮箱、密码和邀请码，按直连来源每分钟最多接受十次有效格式的尝试。兑换与入库在同一个事务内。升级前未确认的普通账号可凭原密码和受邀邮箱补充确认，项目成员新增授权只匹配已确认的邮箱。
- 服务层对每个项目读写显式校验 `projectId`、成员权限与资源归属；跨项目仅引用已脱敏、审批通过的共享/公开资产。前端禁用按钮不是安全边界。
- 成功 JSON 无额外包装。分页 `page >= 1`、`1 <= pageSize <= 100`，默认 20，名称搜索 `query`。项目选择器每页 100，其余每页 20；列表与资源选择器可继续分页。
- 列表稳定排序，以 ID 打破时间相同的平局；榜单只在同套件内比较，不能把不同套件结果合并成总名次。
- 时间为带时区 ISO 8601。数值有限、计数非负。未知值依契约显式 `null`，不能伪造 0。
- 错误 `{ code, message, traceId? }`；消息不能含凭证、SQL 或内部堆栈。401 未登录、403 无权限、404 不存在、409 冲突、422 领域校验、429 配额限制。禁止用 HTTP 200 包装失败。
- 前端请求 30 秒超时；导入、加工与评测必须返回异步任务，前端只轮询服务端真实进度。
- `Idempotency-Key` 按项目、主体、接口、键去重，相同提交返回相同结果；同键不同内容返回 409。

## 数据与流水线

D3 接口、固定训练基线、共享撤回与验收记录见 [防泄漏、血缘与受控共享](./leakage-lineage-sharing.md)。D4 的 pipelines、runs、运行详情和 dry-run 已有真实后端，接口、预算和页面步骤见 [流水线 DAG](./pipeline-dag.md)。

新数据集默认 PRIVATE。导入 multipart `file/version/split`，最大 100 MiB，支持 JSONL/CSV/Parquet；后端检查内容格式、样本 schema、展开边界与路径穿越。导入生成草稿，当前由项目管理员人工复核隐私、防泄漏与分区隔离并记录依据后才能发布，内容哈希固定；评测版本还必须完成 D3 自动防泄漏扫描，发布与共享还要求版本绑定 R3 隐私证据（见下）。

### 数据集隐私证据（R3）

`POST /datasets/{datasetId}/versions/{versionId}/review` 的请求体新增必填 `privacyEvidence`（`OPERATOR_REDACTION` / `MANUAL_ATTESTATION`）与可选 `noSensitiveFieldsConfirmed`；`reason` 仍必填且不超过 1000 字。即使 `privacyPassed=false` 也必须显式给出证据种类，避免隐含语义。

- `privacyPassed=true` 且选择 `OPERATOR_REDACTION` 时，版本必须具备真实执行证明，否则返回 422。所有最终产出路径均须由内置脱敏算子收尾。每个分片的证明绑定任务、冻结图、目标版本、当前租约及实际对象字节，控制面核对通过后才汇总标签计数。全部分片通过后，V10 在完成版本时写入最终内容指纹。普通导入会清除系统保留隐私标签。
- `privacyPassed=true` 且选择 `MANUAL_ATTESTATION`：必须 `noSensitiveFieldsConfirmed=true`，且理由非空，否则返回 422；同时记录确认主体与时间作为结构化留痕。
- 复核写入项目审计。版本视图的 `privacyEvidence.contentHash` 为已核验自动证据绑定的最终版本指纹。V11 将无证据的已发布版本及无 V10 核验指纹的旧版自动证据纳入独立人工复核。参阅 [历史版本恢复流程](./leakage-lineage-sharing.md#恢复缺少已核验证据的已发布版本)。
- `publish` 要求隐私与防泄漏状态均为 `PASSED` 且存在证据，缺证据返回 409；共享申请、共享审批与跨项目只读引用同样校验证据，缺证据返回 409。
- V8 迁移新增 8 列与 3 条 `NOT VALID` 约束（`privacy_passed_requires_evidence`、`privacy_operator_evidence_complete`、`privacy_manual_attestation_complete`）：历史行不回溯，新插入或更新行仍由 PostgreSQL 强制校验，不改动 V1~V7。

自动证据只来自 `hub.privacy.redact` 的真实执行产物，前端或审核请求不能自行声明自动检测结果；标签本身也不等于审批通过。

发布后不能修改样本或分片。流水线输入绑定已发布版本，执行保存定义快照；后续编辑不影响历史运行。加工和回流均创建新版本，保留父版本、算子版本与任务血缘。

前端校验空图、重复节点/连接、缺失端点、环和孤立节点；后端另须验证插件授权、配置 Schema、拓扑语义、幂等与项目配额。自定义代码仅在资源受限、无外网的沙箱中运行。

## 被测对象与评测

### D7 项目接口

以下路径均相对于 `/api/v1/projects/{projectId}`。写操作沿用会话和 CSRF。

| 方法与路径 | 用途 |
| --- | --- |
| `GET /suts`、`GET /suts/{id}` | 分页查询和读取已登记版本 |
| `POST /suts` | 以 `SUT_WRITE` 登记 `name`、`version`、`adapterId`、`endpoint`、可选 `credentialRef` 和 `config`。也接受 `sutVersion` 作为 `version` 的别名 |
| `POST /suts/{id}/status?status=ACTIVE` | 以 `SUT_WRITE` 启用或以 `DISABLED` 停用固定版本 |
| `POST /suts/{id}/test` | 测试真实 TCP/TLS 连接，返回 `reachable`、`latencyMs` 和 `message` |
| `POST /evaluations/inference` | 以 `EVAL_WRITE` 和 `Idempotency-Key` 提交固定 SUT 的全量推理或快速预检 |

推理提交需提供 `name`、`targetId`、`datasetId`、`datasetVersionId`。可选 `previewPercent` 取 5～10，省略时执行全量。可选 `concurrency` 取 1～32，默认 8。`tokenBudget` 是必填正整数，按被测版本分别预占。版本须已发布且通过评测数据治理检查，仅允许 EVAL/GOLD。返回 202 和持久化任务，后续通过 `GET /tasks/{id}` 查看执行进度和实际 Token。

预检按分区、模态和首标签分层，选量向上取整。批次包含失败样本时完成其余样本并进入 `PAUSED`，可调用 `POST /tasks/{id}/resume` 补跑未成功样本。已确认用量达到预算后停止分发新样本。刚好用完并完成全部样本时成功，超支或额度耗尽但仍有未完成样本时以 `TOKEN_BUDGET_EXCEEDED` 结束。并发在途请求可能造成超额。控制面 V14 将实际用量全额计入月账，只有绑定推理任务失败或取消后才允许超额结算。任务断点保留 `tokenBudget`、`actualTokens`、`overageTokens`。

### 适配器和部署

| 适配器 | 配置与输入 |
| --- | --- |
| `openai-compatible` | endpoint 指向完整的 chat/completions 接口。配置 `model`，可选 `maxTokens`、`temperature`、`stream`。使用样本的 `prompt` 或 `messages`，记录 TTFT、TPOT 和供应商报告的 Token |
| `http-rest` | POST JSON。可选 `requestPath`、`responsePath` 支持确定性 JSONPath 字段和下标。也可用 `requestTemplate` 逐字段映射，例如 `{"query":"$.prompt"}`。检索结果是对象数组时用 `responseIdField` 只保留标识。引用凭证时可通过 `authorizationMode` 指定 `BEARER`（默认）或 `RAW` |
| `agent-trace` | 同 REST，规范化 `trace`、`tool_calls` 和 `retrieved_contexts` |
| `grpc` | 一元 RPC，`method` 格式为 `package.Service/Method`。可选 `descriptorSet` 为含依赖且按依赖顺序导出的 Base64 `FileDescriptorSet`。省略时请求与响应均使用 Protobuf Struct。支持 REST 同款 JSONPath |

运行 `middleware` profile。评测数据库应用至 V8，控制面数据库应用至 V15（包括回流样本追踪和排行查询索引），Redis 用于跨实例限流和七天缓存，ClickHouse 复用 `eval_sample_results`。缓存键绑定项目、SUT 版本、规范化配置及凭证修订、样本内容。命中时跳过 SUT 调用，SUT 增量计零。点式裁判独立执行，已报告的调用和格式重试 Token 计入任务结算。预测明细 reporting 中的 `judgeTokens`、`unmeteredJudgments`、`sutUsageUnknown` 分别表示已知裁判用量、未报告用量的裁判响应数、被测端用量是否缺失。未报告部分无法自动结算，需和供应商对账。费用估算只使用 SUT 单价。ClickHouse 行使用任务创建月和递增领取代次作为修订，查询逻辑最新结果使用 `FINAL`。

凭证使用 API_KEY 或 BEARER_TOKEN，注册及提交时校验项目归属和 `CREDENTIAL_USE`。部署为控制面和评测服务分别设置同一专用 `HUB_INFERENCE_SIGNING_KEY`（至少 32 字符），评测服务还需设置 `HUB_INFERENCE_CREDENTIAL_SERVICE` 为控制面的直连 HTTPS origin。签名请求绑定项目、任务、租约、时间及一次性值。TLS 加密取密响应，常规 F2.2 接口保留原元数据语义。

`http-rest` 的 `authorizationMode: "RAW"` 将凭证值直接放入 `Authorization`，适用于使用原样 JWT 的接口。默认模式添加 `Bearer ` 前缀。两个模式均从项目凭证引用取值，沿用 HTTPS 和目标 origin 约束。

`http-rest` 可选配置 `usageMapping`。配置后必须同时声明 `inputTokens` 和 `outputTokens`，可另声明 `totalTokens` 和 `usageComplete`。各路径相对于 `responsePath` 选出的对象，省略 `responsePath` 时从根对象读取。只允许不同的单值字段或数组下标路径，最长 512 字符。不配置时保留旧预测格式。变更映射需要登记新 SUT 版本。

- 计数须为非负 JSON 整数，输入与输出之和须在有符号 64 位整数范围内。有两项时合计必须相等，只有一项时合计不得小于已知量。完整性标记须为布尔值。错误类型、负数、溢出和矛盾合计返回不可重试的样本错误 `SUT_INVALID_USAGE`。
- 已配置的字段缺失、值为 null 或完整性为 false 时，预测中 `usageComplete=false`，已知计数仍计入预算。原始输出保持不变，不补算缺失字段，不累加分模型记录。真实全零且完整时保留 0。
- 实调不完整时 `reporting.sutUsageUnknown=true`，对应的报告总量和费用为空。缓存保留预测用量，本次 SUT 增量为 0。断点续跑保留历史计量及未知状态。仅在配置可靠单价且实调用量完整时估价。

星笺 `POST /ai/qa` 接入示例使用 `http-rest`，endpoint 指向星笺 HTTPS 网关。将有 `READER` 权限的 JWT 存入项目凭证库，用 `credentialRef` 引用。为每个 `holdout_v3` 样本保留原始问题 `prompt`，并加入整数 `topK`，例如 `5`。星笺 Java 服务转发时需要这个字段，评判参考字段保留在 Hub。

本地启动、凭证绑定、全量评测与正文引用核验可使用[星笺 SUT 本地回归脚本](./stellar-sut-local.md)。

```json
{
  "authorizationMode": "RAW",
  "requestTemplate": { "question": "$.prompt", "topK": "$.topK" },
  "responsePath": "$.data",
  "usageMapping": {
    "inputTokens": "$.usage.promptTokens",
    "outputTokens": "$.usage.completionTokens",
    "totalTokens": "$.usage.totalTokens",
    "usageComplete": "$.usage.usageComplete"
  }
}
```

通过评测服务配置 `hub.inference.credential-origins` 将每个凭证标识绑定到一个明确的 TLS origin，例如 `https://model.example:443`。内网服务另在 `hub.inference.private-origins` 显式登记精确 scheme、host 和 port。仅管理员可修改这些部署参数。禁止出站重定向，实际连接固定本次核验的解析地址。`HUB_INFERENCE_WORKER_ENABLED=false` 可暂停本实例领取。

任务接口返回真实进度和用量，样本预测明细写入评测分析库。

### D7 验收

- 当时快照（D7 验收）：JDK 21 在仓库根目录运行 `mvn -Pisolated-build,database-it verify`，342 项通过。WireMock 和本机 gRPC 覆盖重试、流式计时、结构化响应和敏感内容处理。隔离 PostgreSQL 验证迁移、项目隔离和断点修订，隔离 Redis 验证第二次全量推理无新增远程调用且本次 Token 为零。当前默认构建为 `mvn -B -Pisolated-build clean verify`（10 个子模块 / 11 个 Maven 工程，含 R7 护栏）：配置中文 PDF 测试字体后 470 项通过，集成用例仍需相应 profile。
- ClickHouse local 使用独立目录验证 `JSONEachRow` 写入、月度分区和修订重放。重复写入第二修订后，`FINAL` 返回唯一最新行。
- `hub-web` 的格式检查、类型检查、OpenAPI 一致性、86 项测试和生产构建均通过。

### D8 套件、指标与沙箱

`POST /suites` 固定项目数据版本、评判器版本与参数，只接收通过发布与数据治理检查的 EVAL/GOLD 样本。标准数据先作为已发布数据集导入，`config.benchmark` 支持 `native`、`mmlu`、`ceval`、`gsm8k`、`humaneval` 和 `retrieval`。检索模板只向被测对象发送题面和请求深度。详见[检索评测、定时回归与业务接入](retrieval-regression.md)。

创建套件与提交评测都会校验版本。控制面返回已知的业务冲突时，评测服务保留错误码并使用本地提示，客户端可按下表处理。

| HTTP 状态 | 错误码 | 处理方式 |
| --- | --- | --- |
| 409 | `EVALUATION_SPLIT_INVALID` | 选择只含 EVAL/GOLD 且至少有一条样本的版本，训练样本单独发布 |
| 409 | `DATASET_VERSION_NOT_READY` | 确认导入完成、隐私审核通过且版本已发布 |
| 409 | `LEAKAGE_SCAN_REQUIRED` | 核对扫描结果、训练基线与策略，必要时在新草稿上重新扫描并发布 |
| 409 | `PRIVACY_EVIDENCE_REQUIRED` | 由管理员补录隐私证据或发布新版本 |
| 503 | `SERVICE_UNAVAILABLE` | 检查控制面服务和连接状态后重试 |

`POST /evaluations` 接收 `Idempotency-Key`，每个 SUT 使用独立的真实推理子任务。可配置 1～32 路并发、按整百分点取样及每个 SUT 的 Token 预算。样本有推理或评分失败时，成功样本的断点仍会保存，可从任务详情恢复。详情的“样本评分”来自 `GET /evaluations/{id}/scores`，分析库同时记录归一化分数、原始分、有无通过和原因。

提交前会校验套件固定的数据版本。隐私证据缺失时返回 HTTP 409 和 `PRIVACY_EVIDENCE_REQUIRED`，项目管理员可按提示补录或安排发布新版本。评测库以两分钟租约跟踪分发，续期发生在每次远程提交前。评测进程重新启动后，后台核对控制面的实际接收记录并补齐已接收任务的关联。若控制面仍缺子任务，父任务显示 `FAILED` 和 `EVALUATION_SUBMISSION_INCOMPLETE`。原提交者可以从评测详情补提缺失任务，也可用相同请求体和幂等键重试。

`GET /suites/{suiteId}` 直接读取同项目的固定套件。`GET /evaluations` 可按 `status`、`suiteId`、`sutId` 在数据库过滤后分页。状态筛选基于后台核对的最近一次父状态，详情直接聚合权威子任务。部分分发失败的父任务会记录各被测版本的真实状态，可在详情取消已接受的任务并阻止继续补提；已存结果保留。搜索范围包括任务名称、运行 ID 和套件 ID。

内置客观指标使用 `hub.metric.` 前缀，包括 `exact-match`、`token-f1`、`bleu`、`rouge-l`、`regex`、`json-schema`、`accuracy`、`precision`、`recall`、`f1`、`mrr-at-k`、`ndcg-at-k` 和 `recall-at-k`。参考字段为 `reference` 或 `label`，预测字段为 `value`、`text` 或完整预测对象。可在 `config.metrics` 中按评判器标识配置 `threshold`、`k`、`pattern` 或 `schema`。JSON Schema 支持受限的本地自包含结构，正则指标单独使用 RE2。

星笺指定来源抽取题可另绑定 `hub.metric.stellar-citation`。它读取评判专用的 `gold` 和完整预测对象，逐段检查编号、来源、原句和证据覆盖，对拒答核对完整模板。配置和数据格式见[星笺双指标回归](stellar-sut-local.md#s4-结构与正文引用双指标)。

代码指标 `hub.sandbox.pass-at-1` 与 `hub.sandbox.pass-at-k` 接收 Python 文本或代码围栏。普通样本提供 `entry_point` 和结构化 `tests[{args,expected}]`，HumanEval 使用官方的 `prompt`、`entry_point` 和 `test`。多候选通过 `candidates` 提交，`pass-at-k` 使用无偏估计。SQL 指标 `hub.sandbox.sql-execution` 以 `sqliteSetup` 建立内存夹具，以 `referenceSql` 生成参考结果，候选只读执行并以多重集合比较，可配置 `ordered: true`。

部署时将 `HUB_EVALUATION_SANDBOX_IMAGE` 设为 Docker 本地已有的 Linux Python 镜像摘要，格式为 `repository@sha256:...`。同服务内限制并发容器数量，容器断网、只读、非 root、256 MiB 内存、0.5 CPU、24 个 PID，单次约五秒。运行时不可用时记录评分失败，任务保留断点。真实容器专项由 `HUB_IT_SANDBOX_IMAGE` 启用。

### D9 裁判与盲测

- `GET/POST /evaluations/rubrics` 查询和发布不可覆盖的量表版本。内置版本 `1` 包含 `context-relevance`、`faithfulness`、`answer-completeness`。
- 套件可登记 `hub.judge.pointwise` 或 `hub.judge.pairwise`。在 `config.metrics` 对应项配置 `rubricId`、`rubricVersion` 和 `judges`（部署别名到权重）。`aggregation: "majority"` 启用同权多数票。`reviewTies: true` 将平局转为待复核。成对裁判每个模型执行两次位置交换，对调后结论冲突时归为平局。
- 裁判可使用部署的 Spring AI `ChatModel` Bean，也可在 `hub.evaluation.judge.models` 按别名配置完整 OpenAI 兼容 `endpoint`、`model` 与可选 `api-key`。带凭证的配置按 D7 的目的地主机策略绑定 `judge-<别名>`。供应商凭证仅由部署环境提供。
- 成功任务可从详情加入人工盲测。也可用 `POST /arena` 选择同一评测的两个版本，`autoJudge: true` 时为最多五个选定样本执行套件绑定的双向裁判。`GET /arena/next` 以 `ARENA_REVIEW` 分发题面与匿名答案，空队列返回 JSON null。`POST /arena/{id}/votes` 对同一评审员的相同提交幂等。
- `GET /arena?evaluationId=...` 返回匿名工作项及仲裁状态。达到要求票数且至少三分之二一致自动封箱，其他分歧进入 `REVIEW`。有分歧或到期的工作项可由具备 `EVAL_WRITE` 的成员调用 `POST /arena/{id}/close?outcome=...` 仲裁。模型登记仅在封箱后的结果中提供。`GET /arena/calibration?evaluationId=...` 对封箱样本计算 Cohen’s Kappa。

### D8 / D9 验收

- 当时快照（D8/D9 验收）：JDK 21 全仓 `mvn -Pisolated-build,database-it verify` 通过，共 354 项通过、1 项跳过。当前默认构建为 `mvn -B -Pisolated-build clean verify`：配置中文 PDF 测试字体后 470 项通过，集成用例需 `database-it`/`middleware-it`/`dataset-it` profile。隔离 PostgreSQL 验证 V3 迁移、幂等发题、独立投票和封箱后读取结果。Mock ChatModel 验证响应修复、位置交换冲突判平和 Kappa。HTTP 测试验证匿名响应结构和密钥信息隔离。
- 当前 Windows 与 WSL 无 Docker 运行时，真实容器专项跳过。沙箱命令隔离参数、未配置时失败关闭和评分算法的自动化测试通过。
- 前端格式、类型、OpenAPI 一致性、86 项测试及生产构建通过。

### D10 评测报告、回归对比与难例回流

- `GET /evaluations/{id}/report` 按样本最新修订聚合。报告包含 TTFT、TPOT、P95、P99、Token 与缓存观测，以及评分均值和近似 95% 置信区间。置信区间至少需要两个有效评分。按 SUT 登记 ID 配置 `hub.reporting.prices.<targetId>.input-per-million`、`output-per-million` 和全局 `hub.reporting.currency` 可为新推理记录计费估算。缺少观测、历史计价或单价时显示未提供。
- `GET /evaluations/{id}/report/export?format=pdf` 直接下载报告，也支持 `md` 和 `xlsx`。PDF 使用可嵌入的中文 TrueType 字体。可在评测引擎配置 `hub.reporting.pdf-font`，默认查找 Windows 的 Noto Sans SC 或 Linux 常见路径下的 `NotoSansSC-Regular.ttf`。
- `GET /evaluations/{id}/report/samples/export` 流式下载已成功完成的逐样本 JSONL，可选 `sutId`。每条记录含完整结构化预测、原始及归一化评分、通过标志与归因；预测中原有的正文和引用结构随记录一并导出。
- `GET /evaluations/{id}/evidence?sutId=…&sampleId=…` 需要 `PROJECT_READ`。按父任务与被测版本查单题断点，通过控制面读取套件冻结样本，返回问答正文、原序片段、预期证据、原始自动分及原因、答案指纹和同指纹复核历史。响应禁止缓存。
- `GET /evaluations/{id}/answer-quality?sutId=…&page=1&pageSize=50` 需要 `PROJECT_READ`，仅支持成功的推理子任务。按题号分页，每页最多 50 条。返回题号、输入指纹、题型、可答标注、作答状态、原始通过标记和本次答案最新复核结论，不含正文或评审身份。响应禁止缓存。详见[问答质量统计与双版本对比](stellar-qa-s8-quality-20261215.md)。
- `POST /evaluations/{id}/evidence/reviews?sutId=…&sampleId=…` 需要 `ARENA_REVIEW` 和 UUID 格式的 `Idempotency-Key`。请求含 `answerFingerprint`、`verdict`（`CORRECT`、`INCORRECT`、`UNSURE`）及 1–1000 字的 `comment`。仅 `doneReason=refused` 时必须提交布尔字段 `containsFacts`，夹带事实的拒答不能标为正确。服务端取当前登录身份，仅追加意见并返回更新后的单题视图。答案变更、重跑冲突、无有效答案或幂等键被用于不同内容时返回 409。详见[问答复核步骤](stellar-sut-local.md#s5-单题证据与语义复核)。
- `GET /evaluations/{id}/comparison?baselineTaskId=...` 仅支持同项目、同一固定套件下两个成功完成的评测子任务。可用 `baselineSutId`、`candidateSutId` 和 `metric` 指定比较对象。逐样本明细按样本 ID 和内容指纹配对，统计未配对或未评分的样本，分页列出评分差异。
- `GET /leaderboard?suiteId=...&samplingPercent=100` 默认全量。指定 1 至 99 的整数查询相应预检榜，例如 `samplingPercent=5`。先按项目、套件、抽样率及可选的名称或版本关键词 `query` 筛选，再按提交时间为每个 SUT 取最近成功运行。单次最多比较 200 个版本，超过时需缩小搜索范围。没有成功推理断点总数、分析明细未写齐或指标未全覆盖的任务不入榜。
- `sampleCount` 为实际样本量，`scoredSamples` 为全部指定指标都有效的样本量。`sampleFingerprint` 是数据版本与样本 ID 集合的顺序无关指纹，适合核对选样范围。`cost` 按本次 SUT 调用估算，不含裁判，缺少费用或币种混合时为空。`cacheHits`、`cacheObservations` 分别为缓存命中数和有缓存记录的样本量。仅所有样本均有缓存记录且无命中、费用为正且币种符合系统设置时，才用综合分除以总费用计算 `efficiency`。
- `GET /evaluations/{id}/badcases` 和 `/badcases/clusters` 根据评分、错误码和评判原因归类。默认低分阈值为 0.6，错误类型包含格式错误、拒答、工具参数、无依据陈述和执行失败。使用 `POST /evaluations/{id}/feedback` 和 `Idempotency-Key` 可将最多 40 个选中样本复制到同项目、同模态的数据集。真实导入生成新草稿，保留原始 EVAL/GOLD 分区，并在血缘记录父版本、评测任务和错误标签。草稿通过常规校验与审核后，发布会推进 `hardcases` 分支。
- 难例行的 `feedback` 返回最新导入任务和目标版本。响应丢失时沿用原幂等键并刷新明细。仅当任务为 `FAILED` 或 `CANCELLED` 时，才可用新键重新回流。导入成功后仍需人工审核发布。历史失败导入若既无样本目录也无旧收据，无法自动恢复归属。
- 发布后使用新版本创建评测套件，分别全量运行基线和候选。`feedback.retests` 选择该版本最近一次成功全量评测使用的套件，在该套件内按 SUT 返回最近成功任务和源样本的最低有效评分。未产生评分时为空。保留原始难例得分和错误归因，跨套件不计算改善幅度。

报告查询集成测试使用 `HUB_IT_CLICKHOUSE_LOCAL` 指定 ClickHouse Local 可执行文件，中文 PDF 测试使用 `HUB_IT_REPORT_PDF_FONT` 指定 TrueType 字体。R7 新增受环境变量门控的 `ReportQueriesBenchmarkIT`（`HUB_IT_CLICKHOUSE_LOCAL` + `HUB_IT_BENCHMARK=1`，默认 100 万行，行数可用 `HUB_IT_BENCHMARK_ROWS` 调整，断言两个聚合查询各自 `< 1s`）。百万行独立复验的评分指标和工程指标 SQL 耗时分别为 922 ms 和 868 ms。物化列部署步骤见 [中间件与数据库接入](../architecture/中间件与数据库接入.md#clickhouse-初始化)。

## 盲测与门禁

盲测分配、随机交换与过期时间由后端控制。仅返回匿名左右内容，禁止返回模型 ID、名称与可反推身份的元数据。客户端剥离额外字段不能代替服务端隐私保护。投票校验评审员、过期时间与唯一提交，空队列返回 JSON null。

#### 发布候选与性能验收

1. 发布系统将待部署服务登记为独立 SUT，`version` 使用实际构建的 40 或 64 位小写 Git 提交 SHA。CI 需保证登记端点指向该构建。平台校验登记与执行回执，不会从远程端点提取二进制摘要。
2. 发起 `POST /evaluations` 时填入正整数 `tokenBudget`。发布候选同时设置 `commitSha` 和 `samplingRate: 1`，所有目标登记版本须相同。普通评测可省略提交号，但不能事后用作发布候选。
3. 性能验收设置 `performanceMode: true`，适用于套件评测和直接推理。默认关闭。开启后绕过预测缓存读写和填充锁，保留成功样本断点。工程门禁的候选和参与工程回归的基线都应使用该模式。延迟、TTFT、TPOT、单次成本分别校验观测，缓存命中或覆盖不足时无有效证据。
4. 控制台、SDK、CLI 和 Webhook 门禁均要求传入当前提交的 `commitSha`。服务核对冻结提交与实际执行回执，复核全量样本、数据内容指纹和当前训练基线。历史审计可查，升级前缺少证据的任务需重新运行。自动发布仅接受本次请求成功且 `PASS` 的判定。

升级先应用控制面 V14，再部署配套的评测服务、控制台和客户端。旧任务应在切换前完成或取消。历史已结算记录不会由迁移自动补记超额。

门禁支持绝对阈值、原始指标单位的 `maxRegression`、比例单位的 `maxRegressionRatio`（0.05 表示 5%）与 `hardBlocker` 安全红线。安全红线逐样本检查，任一失败即阻断，不能用平均分掩盖。回归方向由指标 `higherIsBetter` 决定；基线为 0、指标缺失等不可比较情况必须显式告警或阻断。

### D11 质量门禁

- `GET/POST /gates` 分页列出和创建策略，`GET/PUT /gates/{policyId}` 读取和修改同一套件的配置。`POST /gates/{policyId}/evaluate` 使用 `Idempotency-Key` 执行判定。`GET /gate-results` 及 `/gate-results/{executionId}` 返回不可变审计、逐条结果、代表性红线样本和 `commitSha`、`mrId`、`pipelineUrl`。
- 候选与基线使用同一固定套件。同一个评测有多个被测版本时，请求指定 `sutId`，策略指定 `baselineSutId`。不同取样比例、未完成的基线和同一个推理子任务均按不可比较处理。允许首次接入时暂不配置基线。`ABSOLUTE_ONLY_WITH_WARNING` 会继续检查绝对阈值和红线，同时给出 `WARN`。`BLOCK` 会阻断。比例回归按基线绝对值计算，零基线仅影响比例规则。
- 阈值和绝对回归读取去重后的原始评分。工程指标键支持 `ttft`、`tpot`、`p95`、`p99` 和 `cost_per_prediction`。工程指标默认越低越好。评分规则可显式声明 `higherIsBetter`。红线要求全量 EVAL/GOLD 评测，并逐样本检查评分存在、指标判定通过以及配置阈值全部满足。

#### CI Webhook 与回写

流水线先完成评测，再通过网关向 `/api/v1/projects/{projectId}/gates/{policyId}/webhooks/{provider}/{bindingId}` POST JSON。传入真实的 `taskId` 和本次构建的完整 `commitSha`，按需附带 `sutId`、`mrId`、`pipelineUrl` 和 Jenkins 的 `buildNumber`。每个绑定只接受配置中的项目、策略和提供方。部署在 HTTPS 入口后，使用 CI 的密钥管理功能传入专用密钥。

```yaml
hub:
  gate:
    ci:
      report-base-url: https://hub.example.test
      bindings:
        release-gitlab:
          provider: gitlab
          project-id: <hub-project-id>
          policy-id: <hub-gate-policy-id>
          secret: ${HUB_RELEASE_GITLAB_WEBHOOK_KEY}
          gitlab-url: https://gitlab.example.test
          gitlab-project-id: "314"
          gitlab-token: ${HUB_RELEASE_GITLAB_COMMENT_TOKEN}
        release-jenkins:
          provider: jenkins
          project-id: <hub-project-id>
          policy-id: <hub-gate-policy-id>
          secret: ${HUB_RELEASE_JENKINS_WEBHOOK_KEY}
          jenkins-job-url: https://ci.example.test/job/release
          jenkins-user: hub-bot
          jenkins-token: ${HUB_RELEASE_JENKINS_COMMENT_TOKEN}
```

- GitLab 支持 `whsec_` 签名令牌，按 `webhook-id`、`webhook-timestamp` 和 `webhook-signature` 验证原始正文与五分钟时间窗口。旧版本可使用至少 32 字符的独立 `X-Gitlab-Token`，并发送稳定的 `X-Gitlab-Event-UUID`。配置 GitLab 回写后，需提交该项目的 MR 编号，服务将 Markdown 写到固定仓库。
- Jenkins 发送 `X-Hub-Delivery`、`X-Hub-Timestamp` 和 `X-Hub-Signature`，时间采用 Unix 秒。使用 UTF-8 密钥对 `时间戳 + "\n" + 事件 ID + "\n" + 请求路径 + "\n" + 原始 JSON 字节` 计算 HMAC-SHA256。签名头使用 `sha256=<小写十六进制>`。配置 Jenkins 回写后，服务将摘要追加到固定作业的指定构建描述。
- 数据证据仍有效时，同一事件和同一命令重试会返回同一判定，重复回写由审计标记与独立收据控制。回写失败返回 HTTP 503，判定审计已保存。重试须保持事件 ID 和命令，过期签名可使用当前时间重新签署。未配置写回目标时，响应仍包含 `markdown` 和 `execution.status`，`published` 为 `false`。CI 根据 `PASS/FAIL/WARN` 执行自身发布策略。HTTP 非 2xx 表示请求或基础设施错误。

协议与构建回写参考 [GitLab Webhook](https://docs.gitlab.com/user/project/integrations/webhooks/)、[GitLab Notes API](https://docs.gitlab.com/api/notes/) 和 [Jenkins Remote Access API](https://www.jenkins.io/doc/book/using/remote-access-api/)。

### D12 Java SDK、Starter 和 CLI

`POST /auth/token/session` 在初始化匿名 CSRF 后校验部署授权的 Bearer API Token，并发出有绝对有效期的账号会话。`GET /datasets/{datasetId}/versions/{versionId}` 返回同项目版本元数据，完整样本通过现有分页接口读取。SDK 接入、临时被测端点和 CI 命令见 [SDK 使用说明](../../hub-sdk/README.md)。

## 已知缺口与未验证项

R8–R13 修复后已在隔离 PostgreSQL 上通过 30 项集成测试，覆盖历史版本升级与恢复、共享目录及批量推理状态。当前验收环境中的其他边界如下。

- `dataset-it` 与 `middleware-it` 分别需要专用对象存储与已运行服务。Redis 和 ClickHouse 用例也需要对应的专用测试配置。
- 容器沙箱：本机无 Docker，`DockerSandboxIT` 与 Compose 编排未实机验证。
- 百万行基准：`ReportQueriesBenchmarkIT` 受 `HUB_IT_CLICKHOUSE_LOCAL` + `HUB_IT_BENCHMARK=1` 门控，已在本机通过 100 万行基准。
- 端到端已发现 5 条 Playwright 用例，实跑依赖 `E2E_*` 配置及新版服务。
- 生产交付：`docker/postgres`、`docker/clickhouse`、`docker/minio` 与 `deploy/k8s`、`deploy/observability` 不随仓库交付，已从文档删除虚构引用。

## 联调顺序

1. Java 21 多模块构建、数据库、会话与 CSRF；实现 auth、项目和 health。
2. 数据集、真实上传、版本校验发布、样本分页与血缘。
3. 注册算子/适配器/评判器，接入真实流水线与评测调度。
4. 报告、逐样本对比、难例回流、匿名评审与门禁。
5. 使用真实数据验证跨项目拒绝访问、共享审批、断点幂等、会话失效、失败重试及大文件。

后端契约验证使用仓库根目录 `mvn -B -Pisolated-build clean verify`（配置中文 PDF 测试字体后 470 项通过），要求 `JAVA_HOME` 指向 JDK 21；默认 Java 17 不满足构建要求。核心领域模型是内部契约，后续控制面需通过 DTO 映射对齐本文 OpenAPI。前端检查和核心契约测试均不能替代真实后端联调。

## Spring Cloud 入口

公开前缀与会话/CSRF 约定不变，前端通过 hub-gateway:8080 访问。加工路径归 pipeline，SUT/套件/评测/榜单/盲测/门禁路径归 eval-engine，其他 API 归 control-plane。网关不创建业务服务的管理或内部路由。各业务服务仍须执行身份验证与项目 RBAC。探活和空 OpenAPI 描述不代表本文业务契约已实现，具体见 [微服务架构方案](../architecture/微服务架构方案.md)。
