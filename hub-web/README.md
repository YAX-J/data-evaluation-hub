# hub-web

React 19 + TypeScript + Vite + Ant Design + TanStack Query + React Flow + ECharts。

后端 F2.1 已实现本地账号登录、会话、项目和成员、四角色 RBAC、配额账本与审计。空间设置可创建组织账号、编辑项目、管理成员角色、调整配额和查看审计。D1~D12 与 E1~E6/Agent 沙箱的数据集、加工、SUT、评测、任务模板、重评、趋势、报告、盲测、门禁、插件与凭证接口均已实现，OpenAPI 的 108 条路径 / 132 个操作全部有后端实现（R5 已补齐 `/projects/{projectId}/overview`），页面直接请求真实 API，不包含演示账号或业务模拟数据；概览页在旧后端返回 404 时保留降级提示。R6 已补齐动态参数表单、雷达图、盲测面板、独立报告页与 Playwright 用例。首次管理员及本机 HTTP Cookie 配置见 [控制面说明](../hub-control-plane/README.md)。

## 启动

要求 Node.js >= 22.12，建议 Node.js 24 LTS。从仓库根目录进入前端目录执行：

```powershell
cd hub-web
npm ci
Copy-Item .env.example .env.local
npm run dev
```

访问 `http://127.0.0.1:5173`。默认将 `/api` 代理至 Spring Cloud Gateway `http://127.0.0.1:8080`，通过 `.env.local` 的 `HUB_API_PROXY_TARGET` 更改。默认 API 前缀 `/api/v1`；`VITE_API_BASE_URL` 在构建时生效。前端环境变量不能存储密钥。

若本机网关改用其他端口（例如 Nacos 控制台占用 8080 时使用 8090），在私有 `.env.local` 中设置 `HUB_API_PROXY_TARGET=http://127.0.0.1:8090`。修改代理后重启前端开发服务。

## F2.1 真实浏览器联调（2026-12-03）

已通过独立管理员与普通成员浏览器会话验证：登录/退出即时更新，刷新后会话保留；项目创建、编辑及项目切换；配额上限保存；组织账号创建、成员添加和角色调整；最后管理员降级返回 409；只读成员的项目、配额、加工、评测及审计越权请求返回 403；未加入项目不可见且访问返回 403；成员移除后旧会话立即失去项目访问；归档项目返回 404，审计仍保留。

修复了登录清空活动查询观察者导致必须刷新才显示已登录，以及编辑弹窗再次打开仍保留旧值的问题。项目概览统计尚未实现时显示暂未开放提示，并停止持续轮询 403/404；不以演示统计替代真实接口。该轮只覆盖 F2.1，加工、评测与报告在后续 D4/D7~D12 完成，见下文各段。

验证入口为 `npm run check`：当时快照（2026-12-03）类型检查、OpenAPI 一致性、24 项测试及生产构建通过；同轮后端 244 项测试通过。

## F2.2 真实浏览器联调（2026-12-03）

已在专用 PostgreSQL Schema、独立控制面和真实执行服务完成验收：未安装生产插件时显示真实空目录；显式加载仅 test 源码的 SPI provider 后，目录发现、项目登记、Schema 数值表单、JSON 配置校验及停用生效。非法参数返回字段路径和关键字，未执行插件加工逻辑。

凭证创建后只显示稳定引用和固定掩码；替换表单原秘密为空，替换、停用、启用和重包依次增加修订号。切换另一项目后，插件和凭证列表为空，新建表单名称及秘密为空。首次打开默认类型丢失的问题已在真实浏览器中修复并复验。所有秘密输入不写入查询缓存、URL 或浏览器存储。

前端 npm run check 当时快照（2026-12-03）通过类型、OpenAPI 同步、26 项测试和生产构建；后端根目录完整构建含 276 项测试，其中 19 项为真实数据库/HTTP 集成测试。HTTP 治理测试的下游目录替身、独立 Feign 传输测试与实际 SPI 浏览器验收分别记录，不能将替身当作生产目录。验收环境、随机测试账号和密钥已清理；验收时点的常驻服务仍为 F2.1，后续升级情况以运维记录为准。托管默认关闭，需由维护者配置部署主密钥。

## D1/D2 真实浏览器联调（2026-12-04）

数据集页面已打通私有资产创建、JSONL/CSV/Parquet 文件上传、真实任务轮询/取消、父版本与可选字段映射、样本预览、项目管理员人工复核、不可变发布、分支标签及完整 Diff。导入接口显式复用同一文件和选项的幂等键；刷新后可从版本的 importTaskId 继续查看进度。自动 PII/泄漏扫描及完整血缘图接口已在 D3（2026-12-06）补齐，见 [D3 验收](../docs/api/leakage-lineage-sharing.md)。

真实浏览器验证已覆盖创建、上传、样本正文读取、审核失败时禁止发布、通过后发布、刷新持久化、dev 分支及同版本 Diff。未 mock 业务接口；测试使用独立 Schema 和版本桶。当时快照（2026-12-04）：前端 28 项测试、类型检查、契约同步、格式和构建通过。详见 [D1/D2 验收](../docs/api/tasks-and-datasets.md)。

## R6 控制台收口（2026-12-08）

- 流水线节点参数改为按插件 `configSchema` 渲染动态表单（`PluginConfigForm`），保留高级 JSON 输入；评测详情启用多模型、多维度 ECharts 雷达图，缺维度时显式提示。
- 盲测页新增待仲裁队列、手动结项、封箱结果与 Cohen's Kappa 校准面板（`ArenaPanels.tsx`）；门禁页展示只读 CI Webhook 配置与来源追踪。
- `feedback` 与门禁评估显式设置 `Idempotency-Key`，响应丢失重试时复用同一键（10 分钟窗口）；429 解析 `Retry-After` 秒数或 HTTP 日期；任务、流水线与导入到达终态后立即停止轮询；登出清理项目偏好；项目超过 100 个时按已保存 ID 保留当前项目。
- `/reports` 改为独立报告看板；Vite 分包优化后生产构建无大于 500 KB 的 chunk 警告。
- 新增 Playwright 配置与 `e2e/main-flow.spec.ts` 5 条用例，默认不进入 `npm run check`，需要 `E2E_BASE_URL`、`E2E_USERNAME`、`E2E_PASSWORD`、`E2E_SUT_ENDPOINT`；本机未提供浏览器与可用新后端，未执行。

## 页面与交互

| 页面 | 前端交互（实际后端可用范围见上文） |
| --- | --- |
| 登录 | 独立登录页（未登录时整页替代工作台）：组织账号登录、连接异常就地提示与重试、账号输入自动聚焦、密码不落盘（同源 HttpOnly Cookie）；会话过期自动回到登录页 |
| 项目空间与概览 | 退出登录、项目搜索与分页切换、创建空间、真实概览统计与趋势（旧后端 404 时降级提示） |
| 数据资产 | 搜索分页、多模态注册、真实文件上传、异步导入进度、版本发布、样本分页、真实血缘图 |
| 加工流水线 | DAG 画布、授权算子选择、拖拽连线、配置 Schema 动态表单/高级 JSON、环与孤立节点校验、保存、绑定版本执行、执行记录 |
| 被测对象 | 适配器选择、服务版本注册、凭证引用、服务端连接测试、配置详情 |
| 被测对象详情 | 基本信息与状态、连通测试（本机会话保留最近一次）、关联评测任务、配置与高级 JSON（路由 `/suts/:sutId`） |
| 评测套件 | 绑定已发布的 Eval/Gold 版本、授权评判器选择、参数配置、不可变套件详情 |
| 评测套件详情 | 数据集与版本、评判器名称、参数、不可变提示、引用该套件的评测任务（路由 `/suites/:suiteId`；单条查询接口未提供时按列表前 100 条查找） |
| 评测任务 | 多对象评测、抽样与并发、真实进度轮询、取消、断点续评，终态后停止轮询 |
| 报告汇总 | 汇总项目内已完成评测任务，提供报告、难例入口；无数据展示空态 |
| 报告 | 指标比较、多模型能力雷达、置信区间、Token/费用、JSON 导出、难例预览与回流、逐样本基线对比 |
| 效果榜单 | 同套件综合分、费用与版本，搜索分页 |
| 人工盲测 | 匿名 A/B、平局/双差选择、维度评分、原因、过期保护、幂等提交、待仲裁队列、手动结项、封箱结果与 Kappa 校准 |
| 质量门禁 | 绝对阈值、绝对/相对回归容忍度、安全红线、基线缺失策略、服务端执行与审计记录、CI Webhook 只读配置说明 |
| 插件中心 | 真实服务目录、项目版本登记、启停、Schema 动态表单与配置校验 |
| 凭证托管 | 固定掩码列表、稳定引用、秘密创建/替换、启停和主密钥重包 |
| 空间设置 | 真实健康检查、项目编辑及归档、已有账号成员管理、配额配置、审计、组织账号创建 |

支持移动端导航、键盘焦点、跳至主要内容、减弱动画偏好、页面错误边界。业务页面按路由分包，图表和画布按需加载。

## 数据、认证与权限

- 请求层为 `src/services/api.ts`，运行时模型与输入校验为 `src/services/contracts.ts`；成功响应经过 Zod 校验，格式错误不转换为空数组。
- 项目接口使用 `/projects/{projectId}/...`，业务缓存键包含项目 ID。切换项目取消旧请求并清理旧缓存，页面状态重新挂载。
- 仅将当前项目 ID 作为 UI 偏好写入 localStorage，它只能匹配服务端授权项目，不构成访问权限。退出登录或会话失效时删除该偏好；项目超过 100 个时按已保存 ID 单独查询并保留当前项目，不静默切回第一项。
- 同源 HttpOnly Cookie 会话，浏览器不保存密码、Token 或模型 API Key。写请求携带 `X-XSRF-TOKEN`，来自同源 `XSRF-TOKEN` Cookie。429 响应解析 `Retry-After` 秒数或 HTTP 日期并提示退避时间，无法解析时使用通用重试提示。
- 任务、流水线与导入轮询在 `SUCCEEDED` / `FAILED` / `CANCELLED` 终态后立即停止；403/404 能力缺失同样停止轮询。
- `GET /auth/me` 即使返回 401 也要初始化 CSRF Cookie；登录同样校验 CSRF。会话过期清除业务缓存。
- 后端必须在每次读写校验项目归属、RBAC、资源所有权与共享审批，不能依赖前端禁用按钮。
- 新数据集默认私有；版本发布须通过脱敏与防泄漏。已发布版本/套件不可变，流水线和难例回流创建新版本并保留血缘。
- 评分、进度、榜单排名、盲测随机化与门禁判定全部由后端提供。

## 接口与后端交接

统一契约在 [`../docs/api/openapi.json`](../docs/api/openapi.json)，由运行时模型生成（108 条路径 / 132 个操作）。治理、插件、持久化任务、数据集与血缘、加工、SUT/评测、任务模板、报告与趋势、盲测、门禁、概览及 SDK 接口均已有后端实现。实现范围与逐段验收见 [`../docs/api/README.md`](../docs/api/README.md)。

以下命令均在 `hub-web` 目录执行：

```powershell
# 修改模型后重新导出并审查契约
npm run api:export
npm run api:check
```

成功响应直接返回 JSON，不套 `data` 包装。分页 `{ items, total, page, pageSize }`，页码从 1 开始。时间为带时区 ISO 8601。可空字段返回显式 `null`；盲测空队列返回 JSON `null`；退出/投票返回 204。

F2.1/F2.2 与 D1/D2 的真实联调范围见上文；加工、评测执行与报告已有真实后端与页面调用。控制台提供独立的 Playwright 主流程用例，但默认不在 `npm run check` 中运行，避免本机没有后端时阻断日常检查，启动方式见下文。

## 端到端测试（Playwright）

星笺 S6 的[独立开发集难例回流演练](../docs/api/stellar-sut-local.md#s6-独立开发集难例回流)使用 `e2e/stellar-feedback.spec.ts`，由 `E2E_STELLAR_PORT` 单独启用。该测试运行两个受控问答端点，调用真实 Hub 服务，覆盖选题、幂等回流、审核发布与双版本复测。

`e2e/main-flow.spec.ts` 覆盖登录、建项目、数据集导入/审核/发布、清洗流水线运行、SUT/套件/评测发起，以及报告/数据集 Diff/门禁 CI 信息与审计入口。用例只操作真实页面，不 mock 业务接口。缺少环境变量时全部 `test.skip` 并输出中文原因；不会伪造数据让测试通过。

```powershell
npm run test:e2e:list   # 仅列用例，不需要后端
$env:E2E_BASE_URL = 'http://127.0.0.1:5173'
$env:E2E_USERNAME = '<管理员账号>'
$env:E2E_PASSWORD = '<管理员密码>'
$env:E2E_SUT_ENDPOINT = 'https://<可访问的被测服务>'
npm run test:e2e
```

环境要求：

- 在 `E2E_BASE_URL` 提供与当前源码一致的前端、后端及插件。可先启动完整服务，再在 `hub-web` 运行 `npm run dev`。
- 管理员账号具备建项目、写数据集/流水线/评测/门禁权限；账号不要复用生产管理员。
- 已部署至少一个清洗算子、一个 HTTP 适配器和一个评判器，且 `E2E_SUT_ENDPOINT` 指向可真实调用的服务。
- 测试会创建真实项目、数据集、流水线、SUT、套件、评测与门禁记录，应使用专用测试环境并在结束后自行清理。

默认使用 Playwright 安装的 Chromium。可设置 `E2E_BROWSER_CHANNEL=chrome` 使用本机 Chrome，该模式保留 trace 和失败截图。配置缺失时可使用 `npm run test:e2e:list` 检查用例清单。E2E 单独运行。

## 验证与部署

写请求统一携带 `Idempotency-Key`，存在 CSRF Cookie 时同时传递 `X-XSRF-TOKEN`。仅业务调用显式声明的幂等操作缓存重试键；认证及凭证正文不进入该缓存。请求头本身不代表尚未开发的后端接口已经支持幂等执行。凭证秘密在发起提交、取消和切换项目时清空，失败后重新输入；不写入 localStorage/sessionStorage。

当时快照（2026-12-04）收口回归：格式、类型、接口导出一致性、27 项 Vitest 测试及生产构建通过。在独立 PostgreSQL 随机 Schema、真实控制面和执行服务上完成浏览器验证：创建凭证成功仅显示 `********`；同名提交触发真实 409 后秘密为空而名称保留；输入秘密后取消，再次打开为空；切换第二个项目后表单为空；localStorage/sessionStorage 无秘密。测试未模拟 API 成功，结束后已清理测试进程、Schema 和浏览器认证条目。常驻部署的凭证托管仍保持默认关闭。当前 `npm run test` 为 86 项，默认构建口径以仓库根实测为准。

在 `hub-web` 目录执行：

```powershell
# 类型 + 契约同步 + 单测 + 生产构建
npm run check
# 或单独运行
npm test
npm run build
```

`npm run check` 中的 `api:check` 对 `docs/api/openapi.json` 做逐字节比对。Windows 检出若把该文件转成 CRLF，检查会失败但契约语义无差异；仓库根 `.gitattributes` 已固定 `*.json` 为 LF，重新检出或规范化换行后即可通过。

单元测试使用的 Fetch 替身仅存在于测试，不进入应用运行时。Windows 受限环境若系统临时目录出现 rename 权限错误，可为当前命令改用工作区临时目录：

```powershell
$hubTestTemp = New-Item -ItemType Directory -Force -Path .qa/tmp
$env:TEMP = $hubTestTemp.FullName
$env:TMP = $hubTestTemp.FullName
npm run check
```

生产构建使用 `tsconfig.app.json` 检查应用源码和 Vite 配置，Docker 上下文只需 `hub-web/`。开发与 CI 在完整仓库中运行 `npm run check`，其中 `npm run typecheck` 仍会检查脚本、Playwright 用例及其引用的仓库文件。

生产产物为 `hub-web/dist/`。需配置 SPA history fallback，`/api` 必须反向代理到网关，不能回退为 HTML。使用 `nginx.conf` 与前端 `Dockerfile` 构建镜像。

```powershell
docker build -t data-evaluation-hub-web .
```

镜像监听 8080；当前 nginx.conf 将 /api 代理至 hub-gateway:8080，按实际 DNS 调整。TLS/安全 Cookie 由入口网关和后端配置。Dockerfile 尚未在本环境构建验证；`docker/docker-compose.yml` 已加入 `hub-web` 服务（`127.0.0.1:8085`），与四个后端一起编排。

生产 Nginx 已统一代理 `/api/` 到 `hub-gateway:8080`，通过网关保持原 API 路径和会话约定。微服务启动见 [架构方案](../docs/architecture/微服务架构方案.md)。
