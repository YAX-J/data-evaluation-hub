# hub-gateway

独立 Spring Cloud Gateway WebFlux 应用，默认端口 8080，不依赖业务实现，不引入 Servlet Web Starter。

保留 `/api/v1/projects/{projectId}/...` 路径：加工请求转发至 pipeline，SUT/套件/评测/报告/盲测/榜单/门禁请求转发至 eval-engine，其余公开 API 转发至 control-plane。方法、查询、请求体、Cookie、CSRF 与幂等头正常透传，业务响应不额外包装。

网关生成 `X-Request-Id` 并清理可伪造的内部身份头，不代替业务服务鉴权。默认连接超时 3 秒、响应超时 30 秒；不配置内部接口公开路由，不启用 Nacos 自动路由。

默认 `local` 直连调试，`nacos` 模式显式导入配置后按 `lb://服务名` 寻址。完整说明见 [微服务架构方案](../docs/architecture/微服务架构方案.md)。
