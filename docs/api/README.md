# 工程分析与控制面契约

## 当前状态

当前已有 F1.1 核心契约、F1.2 插件 SPI 和 F1.3 中间件迁移基线。F2.1 增加真实本地账号、JDBC 持久化会话、项目及成员管理、四角色 RBAC、配额账本和只追加审计。D1/D2 已实现持久化任务及数据集真实导入、人工审核、不可变发布、分支标签和 Diff；D3 已实现自动防泄漏、完整血缘、版本范围共享审批及跨项目只读引用；D4 已实现本地 DAG 执行和真实数据版本回写，详见 [流水线 DAG](./pipeline-dag.md)。清洗算子族和评测业务继续按后续功能实现。SPI 详情见 [plugin-spi.md](./plugin-spi.md)。

前端在已有的 `hub-web` 中实现，遵循 React 19 + TypeScript 方案，围绕“数据 → 版本 → 加工 → SUT → 评测 → 报告/门禁 → 难例回流”提供操作界面。通过独立服务层请求真实控制面，不引入 Java 模块间耦合，不模拟业务服务。

[`openapi.json`](./openapi.json) 由 `hub-web/scripts/export-openapi.ts` 与运行时模型导出。auth、users、项目、成员、quota、audit-events、health、F2.2 plugin-catalog/plugins/credentials、D1/D2 tasks/datasets，以及 D3 自动防泄漏、lineage、sharing-requests、shared-datasets、dataset-references 均已有后端实现；其余仍为目标契约。任务和版本的发布前提、接口用法及验收见 [D1/D2 说明](./tasks-and-datasets.md)。

后端 DTO、VO、BO 统一在 `hub-core` 的 `dto`、`vo`、`bo` 包中定义。接口校验入口、对象转换、权限判断和业务实现留在对应服务；加工和评测服务通过受保护的控制面内部接口验证原始会话及项目权限，不共享控制面数据库。

## F2.1 已实现接口与边界

| 接口 | 说明 |
| --- | --- |
| `GET /auth/me`、`POST /auth/login`、`POST /auth/logout` | 真实账号认证、会话与 CSRF 初始化和轮换 |
| `POST /users` | 仅组织账号管理员创建普通账号，不授予组织管理权或项目访问权 |
| `GET/POST /projects`、`GET/PUT/DELETE /projects/{projectId}` | 授权项目列表、创建、读取、更新及归档 |
| `GET/POST /projects/{projectId}/members` | 已有真实账号的成员列表及添加 |
| `PUT/DELETE /projects/{projectId}/members/{subjectId}` | 调整角色及移除，保护最后有效管理员 |
| `GET/PUT /projects/{projectId}/quota` | 配额、用量和上限配置 |
| `GET /projects/{projectId}/audit-events` | 项目管理员读取不可改写审计，归档后仍保留 |
| `GET /health` | 已认证用户读取真实服务探活，未配置客户端返回 UNKNOWN |

角色统一为 `PROJECT_ADMIN / DEVELOPER / EVALUATOR / VIEWER`。管理员拥有项目管理及全部项目权限；开发者拥有数据、加工、SUT 和评测写权限；评测员拥有评测写权限和人工评审权限；只读成员只能读取。组织级 `PROJECT_CREATE / USER_MANAGE` 不从项目角色推导，组织管理员也必须通过成员关系才能访问项目。

V2 将旧 `ADMIN` 迁移为 `PROJECT_ADMIN`、`EDITOR` 迁移为 `DEVELOPER`，保留 `VIEWER`。项目删除为归档，存在未结算预占时返回 409；成员有未结算预占时也不能移除。添加成员仅绑定已有账号，不发送邮件或伪造邀请成功。

控制面 `POST /internal/v1/authorize` 与项目配额预占、结算接口不经网关暴露，也不进入公开 SpringDoc。调用必须同时提供受控 `X-Hub-Service-Token`、原始用户会话，写操作还须提供原会话 CSRF。加工及评测服务对直连入口独立验证，控制面不可用时失败关闭，不信任外部用户或角色头。

任务所属服务应在真实提交前调用 `ControlPlaneClient.reserveQuota`；超限 429 时禁止提交。申请按项目、主体、请求键幂等，同键不同预算或权限返回 409。完成、失败或取消后调用 `settleQuota`，实际用量不得突破预占上界，相同结算可重放，不同结算返回 409。未使用预算随结算释放。F2.1 不提供模拟加工或评测成功接口，实际任务提交接入由 F2.3/F4/F5 完成。

存储账本累计经接口结算的新增字节，不扫描历史对象；月度 Token 按实际结算时的 UTC 自然月入账，跨月未结算预占继续占用容量。长任务应按执行批次及时结算。零上限表示禁止新增消耗，上限不能调低到已用与预占之和以下。

## F2.2 已实现接口与边界

F2.2 已实现真实插件目录、项目版本登记、离线 Schema 校验和加密凭证托管，接口、部署与验收记录见 [插件注册与凭证托管](./plugin-registry-vault.md)。文档先于代码更新，验收使用隔离环境，尚未升级现有常驻服务。

项目管理员获得 PLUGIN_MANAGE 和 CREDENTIAL_MANAGE；管理员、开发者和评测员获得 CREDENTIAL_USE，只读成员仅可读取固定掩码元数据。凭证托管默认关闭，主密钥由部署环境提供，公开与内部接口都不返回明文。F2.2 不包含在线 JAR 上传或实际模型推理。

## 全局约定

- 前缀 `/api/v1`，同源会话认证。`HUB_SESSION` 为 HttpOnly/Secure/SameSite=Lax Cookie。GET `/auth/me` 包括 401 响应都初始化 `XSRF-TOKEN`（Path=/，允许前端读取）；登录与所有写请求验证 `X-XSRF-TOKEN`。
- 服务层对每个项目读写显式校验 `projectId`、成员权限与资源归属；跨项目仅引用已脱敏、审批通过的共享/公开资产。前端禁用按钮不是安全边界。
- 成功 JSON 无额外包装。分页 `page >= 1`、`1 <= pageSize <= 100`，默认 20，名称搜索 `query`。项目选择器每页 100，其余每页 20；列表与资源选择器可继续分页。
- 列表稳定排序，以 ID 打破时间相同的平局；榜单只在同套件内比较，不能把不同套件结果合并成总名次。
- 时间为带时区 ISO 8601。数值有限、计数非负。未知值依契约显式 `null`，不能伪造 0。
- 错误 `{ code, message, traceId? }`；消息不能含凭证、SQL 或内部堆栈。401 未登录、403 无权限、404 不存在、409 冲突、422 领域校验、429 配额限制。禁止用 HTTP 200 包装失败。
- 前端请求 30 秒超时；导入、加工与评测必须返回异步任务，前端只轮询服务端真实进度。
- `Idempotency-Key` 按项目、主体、接口、键去重，相同提交返回相同结果；同键不同内容返回 409。

## 数据与流水线

D3 接口、固定训练基线、共享撤回与验收记录见 [防泄漏、血缘与受控共享](./leakage-lineage-sharing.md)。D4 的 pipelines、runs、运行详情和 dry-run 已有真实后端，接口、预算和页面步骤见 [流水线 DAG](./pipeline-dag.md)。

新数据集默认 PRIVATE。导入 multipart `file/version/split`，最大 100 MiB，支持 JSONL/CSV/Parquet；后端检查内容格式、样本 schema、展开边界与路径穿越。导入生成草稿，当前由项目管理员人工复核隐私、防泄漏与分区隔离并记录依据后才能发布，内容哈希固定；评测版本还必须完成 D3 自动防泄漏扫描；自动 PII 算子仍属于 F4.4。

发布后不能修改样本或分片。流水线输入绑定已发布版本，执行保存定义快照；后续编辑不影响历史运行。加工和回流均创建新版本，保留父版本、算子版本与任务血缘。

前端校验空图、重复节点/连接、缺失端点、环和孤立节点；后端另须验证插件授权、配置 Schema、拓扑语义、幂等与项目配额。自定义代码仅在资源受限、无外网的沙箱中运行。

## 被测对象与评测

SUT 通过授权适配器接入，只保存服务版本与凭证引用；后端校验 endpoint、SSRF 网络边界、凭证归属和适配器参数。

套件创建后不可变，只绑定已发布且含 Eval/Gold 的版本，训练分区禁止参与评测。任务固定套件、SUT 版本、配置和样本；缓存键为 `(sutVersion, configHash, sampleHash)`。取消与续评幂等，执行受项目配额约束。

指标、置信区间、费用与 Token 来自后端。无置信区间返回 `ciLow/ciHigh: null`。样本对比需同套件和指标口径，响应必须完整；超限返回明确错误，禁止静默截断。海量明细后续需把 comparison.items 演进为服务端分页。

## 盲测与门禁

盲测分配、随机交换与过期时间由后端控制。仅返回匿名左右内容，禁止返回模型 ID、名称与可反推身份的元数据。客户端剥离额外字段不能代替服务端隐私保护。投票校验评审员、过期时间与唯一提交，空队列返回 JSON null。

门禁支持绝对阈值、原始指标单位的 `maxRegression`、比例单位的 `maxRegressionRatio`（0.05 表示 5%）与 `hardBlocker` 安全红线。安全红线逐样本检查，任一失败即阻断，不能用平均分掩盖。回归方向由指标 `higherIsBetter` 决定；基线为 0、指标缺失等不可比较情况必须显式告警或阻断。

基线缺失：`ABSOLUTE_ONLY_WITH_WARNING` 继续检查绝对阈值与红线并告警，`BLOCK` 阻断。存在回归规则时前端要求选择基线。后端确定性判定，返回 `PASS/FAIL/WARN`、完整原因和审计来源 `commitSha/mrId/pipelineUrl`（可空）。CLI 退出码、Webhook 鉴权和 CI/CD 评论回写需后端/SDK 实现，未包含在此次前端中。

## 联调顺序

1. Java 21 多模块构建、数据库、会话与 CSRF；实现 auth、项目和 health。
2. 数据集、真实上传、版本校验发布、样本分页与血缘。
3. 注册算子/适配器/评判器，接入真实流水线与评测调度。
4. 报告、逐样本对比、难例回流、匿名评审与门禁。
5. 使用真实数据验证跨项目拒绝访问、共享审批、断点幂等、会话失效、失败重试及大文件。

后端契约验证使用仓库根目录 `mvn clean test`，要求 `JAVA_HOME` 指向 JDK 21；默认 Java 17 不满足构建要求。核心领域模型是内部契约，后续控制面需通过 DTO 映射对齐本文 OpenAPI。前端检查和核心契约测试均不能替代真实后端联调。

## Spring Cloud 入口

公开前缀与会话/CSRF 约定不变，前端通过 hub-gateway:8080 访问。加工路径归 pipeline，SUT/套件/评测/榜单/盲测/门禁路径归 eval-engine，其他 API 归 control-plane。网关不创建业务服务的管理或内部路由。各业务服务仍须执行身份验证与项目 RBAC。探活和空 OpenAPI 描述不代表本文业务契约已实现，具体见 [微服务架构方案](../architecture/微服务架构方案.md)。
