# hub-clients

内部 OpenFeign 客户端库，依赖 core、OpenFeign、LoadBalancer 和 JSON 编解码，不依赖服务实现，不生成可执行应用。

设置 `hub.clients.enabled=true` 后装配 `ControlPlaneClient`、`PipelineClient`、`EvaluationClient`。目前只提供真实 `/actuator/health` 调用，返回 `ServiceHealthVO`；业务接口随功能逐步添加。

`hub.services.control-plane-url`、`pipeline-url`、`eval-engine-url` 非空时直连，留空时根据服务名发现实例。调用失败传播异常，不配置自动重试。调用方负责超时、可信身份以及未来项目级请求的授权上下文。

完整启动与配置见 [微服务架构方案](../docs/architecture/微服务架构方案.md)。外部 SDK 不要求接入平台内部注册中心。
