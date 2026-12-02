# hub-web

React 19 + TypeScript + Vite + Ant Design + TanStack Query + React Flow + ECharts。

后端现有 Java 契约、业务规则和四个独立 Spring Cloud 应用，业务认证、数据库和页面所需 API 尚未实现。此前端直接请求真实 API，不包含业务模拟数据、假进度、随机指标、演示账号或本地伪持久化。后端不可达时显示连接失败，空列表显示空态，未获取的统计显示 `—`。

## 启动

要求 Node.js >= 22.12，建议 Node.js 24 LTS。从仓库根目录进入前端目录执行：

```powershell
cd hub-web
npm ci
Copy-Item .env.example .env.local
npm run dev
```

访问 `http://127.0.0.1:5173`。默认将 `/api` 代理至 Spring Cloud Gateway `http://127.0.0.1:8080`，通过 `.env.local` 的 `HUB_API_PROXY_TARGET` 更改。默认 API 前缀 `/api/v1`；`VITE_API_BASE_URL` 在构建时生效。前端环境变量不能存储密钥。

## 页面与交互

| 页面 | 已实现能力 |
| --- | --- |
| 项目空间与概览 | 登录/退出、项目搜索与分页切换、创建空间、真实统计、趋势、动态与最近任务 |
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
| 空间设置 | 真实健康检查、项目边界、成员分页列表与角色邀请 |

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
