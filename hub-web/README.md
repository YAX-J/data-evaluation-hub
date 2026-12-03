# hub-web

React 19 + TypeScript + Vite + Ant Design + TanStack Query + React Flow + ECharts。

后端 F2.1 已实现本地账号登录、会话、项目和成员、四角色 RBAC、配额账本与审计。空间设置可创建组织账号、编辑项目、管理成员角色、调整配额和查看审计。数据集、加工和评测页面仍等待对应后端功能；前端直接请求真实 API，不包含演示账号或业务模拟数据。首次管理员及本机 HTTP Cookie 配置见 [控制面说明](../hub-control-plane/README.md)。

## 启动

要求 Node.js >= 22.12，建议 Node.js 24 LTS。从仓库根目录进入前端目录执行：

```powershell
cd hub-web
npm ci
Copy-Item .env.example .env.local
npm run dev
```

访问 `http://127.0.0.1:5173`。默认将 `/api` 代理至 Spring Cloud Gateway `http://127.0.0.1:8080`，通过 `.env.local` 的 `HUB_API_PROXY_TARGET` 更改。默认 API 前缀 `/api/v1`；`VITE_API_BASE_URL` 在构建时生效。前端环境变量不能存储密钥。

本机当前网关使用 8090，因此此次联调在私有 `.env.local` 中设置 `HUB_API_PROXY_TARGET=http://127.0.0.1:8090`。修改代理后重启前端开发服务。

## F2.1 真实浏览器联调（2026-12-03）

已通过独立管理员与普通成员浏览器会话验证：登录/退出即时更新，刷新后会话保留；项目创建、编辑及项目切换；配额上限保存；组织账号创建、成员添加和角色调整；最后管理员降级返回 409；只读成员的项目、配额、加工、评测及审计越权请求返回 403；未加入项目不可见且访问返回 403；成员移除后旧会话立即失去项目访问；归档项目返回 404，审计仍保留。

修复了登录清空活动查询观察者导致必须刷新才显示已登录，以及编辑弹窗再次打开仍保留旧值的问题。项目概览统计尚未实现时显示暂未开放提示，并停止持续轮询 403/404；不以演示统计替代真实接口。实际加工、评测与报告仍待后续功能联调。

验证入口为 `npm run check`：类型检查、OpenAPI 一致性、24 项测试及生产构建通过；本轮同时在仓库根目录执行后端 244 项测试通过。

## 页面与交互

| 页面 | 前端交互（实际后端可用范围见上文） |
| --- | --- |
| 项目空间与概览 | 登录/退出、项目搜索与分页切换、创建空间；统计暂未开放时显示明确提示 |
| 数据资产 | 搜索分页、多模态注册、真实文件上传、异步导入进度、版本发布、样本分页、真实血缘图 |
| 加工流水线 | DAG 画布、授权算子选择、拖拽连线、参数编辑、环与孤立节点校验、保存、绑定版本执行、执行记录 |
| 被测对象 | 适配器选择、服务版本注册、凭证引用、服务端连接测试、配置详情 |
| 评测套件 | 绑定已发布的 Eval/Gold 版本、授权评判器选择、参数配置、不可变套件详情 |
| 评测任务 | 多对象评测、抽样与并发、真实进度轮询、取消、断点续评 |
| 报告 | 指标比较、置信区间、Token/费用、JSON 导出、难例预览与回流、逐样本基线对比 |
| 效果榜单 | 同套件综合分、费用与版本，搜索分页 |
| 人工盲测 | 匿名 A/B、平局/双差选择、维度评分、原因、过期保护、幂等提交 |
| 质量门禁 | 绝对阈值、绝对/相对回归容忍度、安全红线、基线缺失策略、服务端执行与审计记录 |
| 插件中心 | 授权算子、评判器、适配器列表与配置 JSON Schema |
| 空间设置 | 真实健康检查、项目编辑及归档、已有账号成员管理、配额配置、审计、组织账号创建 |

支持移动端导航、键盘焦点、跳至主要内容、减弱动画偏好、页面错误边界。业务页面按路由分包，图表和画布按需加载。

## 数据、认证与权限

- 请求层为 `src/services/api.ts`，运行时模型与输入校验为 `src/services/contracts.ts`；成功响应经过 Zod 校验，格式错误不转换为空数组。
- 项目接口使用 `/projects/{projectId}/...`，业务缓存键包含项目 ID。切换项目取消旧请求并清理旧缓存，页面状态重新挂载。
- 仅将当前项目 ID 作为 UI 偏好写入 localStorage，它只能匹配服务端授权项目，不构成访问权限。
- 同源 HttpOnly Cookie 会话，浏览器不保存密码、Token 或模型 API Key。写请求携带 `X-XSRF-TOKEN`，来自同源 `XSRF-TOKEN` Cookie。
- `GET /auth/me` 即使返回 401 也要初始化 CSRF Cookie；登录同样校验 CSRF。会话过期清除业务缓存。
- 后端必须在每次读写校验项目归属、RBAC、资源所有权与共享审批，不能依赖前端禁用按钮。
- 新数据集默认私有；版本发布须通过脱敏与防泄漏。已发布版本/套件不可变，流水线和难例回流创建新版本并保留血缘。
- 评分、进度、榜单排名、盲测随机化与门禁判定全部由后端提供。

## 接口与后端交接

目标契约在 [`../docs/api/openapi.json`](../docs/api/openapi.json)，46 个接口操作，由运行时模型生成。**这是前端先行的目标契约，不代表后端已实现。** 实现约束与工程分析见 [`../docs/api/README.md`](../docs/api/README.md)。

以下命令均在 `hub-web` 目录执行：

```powershell
# 修改模型后重新导出并审查契约
npm run api:export
npm run api:check
```

成功响应直接返回 JSON，不套 `data` 包装。分页 `{ items, total, page, pageSize }`，页码从 1 开始。时间为带时区 ISO 8601。可空字段返回显式 `null`；盲测空队列返回 JSON `null`；退出/投票返回 204。

后端实现后，仍须用真实账号和真实项目验证上传、发布、执行、报告、多租户隔离与权限。目前不能声明端到端联调通过。

## 验证与部署

在 `hub-web` 目录执行：

```powershell
# 类型 + 契约同步 + 单测 + 生产构建
npm run check
# 或单独运行
npm test
npm run build
```

单元测试使用的 Fetch 替身仅存在于测试，不进入应用运行时。Windows 受限环境若系统临时目录出现 rename 权限错误，可为当前命令改用工作区临时目录：

```powershell
$hubTestTemp = New-Item -ItemType Directory -Force -Path .qa/tmp
$env:TEMP = $hubTestTemp.FullName
$env:TMP = $hubTestTemp.FullName
npm run check
```

生产产物为 `hub-web/dist/`。需配置 SPA history fallback，`/api` 必须反向代理到控制面，不能回退为 HTML。提供 `nginx.conf` 与前端 `Dockerfile`：

```powershell
docker build -t data-evaluation-hub-web .
```

镜像监听 8080，上游默认为 `hub-control-plane:8080`，按实际 DNS 调整。TLS/安全 Cookie 由入口网关和后端配置。Dockerfile 是部署准备，尚未在本环境构建验证；仓库尚无可启动的 Java 后端。

生产 Nginx 已统一代理 `/api/` 到 `hub-gateway:8080`，通过网关保持原 API 路径和会话约定。微服务启动见 [架构方案](../docs/architecture/微服务架构方案.md)。
