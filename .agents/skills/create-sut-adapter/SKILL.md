---
name: create-sut-adapter
description: 在 hub-eval-engine 新增或修改 SutAdapter，接入 HTTP、gRPC、模型、RAG 或 Agent 推理端点，处理请求映射、凭证与调用错误。
---

# 接入被测对象

先检查 [现有适配器](../../../hub-eval-engine/src/main/java/com/hub/eval/sut)。若 `http-rest` 等已有类型可通过参数完成映射，复用该类型。

## 注册与配置

- 内置实现参照 `HttpRestSutAdapter`，在同包继承 `AbstractSutAdapter` 并注册 Spring Bean。提供唯一的 `type()`、`configProperties()` 和实际调用逻辑。扩展 `validate` 时保留父类参数白名单。
- 独立插件实现 [SutAdapter](../../../hub-core/src/main/java/com/hub/core/spi/sut/SutAdapter.java) 和 `PluginDescriptorProvider`。描述符的 ID 与 `type()` 相同，种类和能力均为 `ADAPTER`。使用 ServiceLoader 时在 `META-INF/services/com.hub.core.spi.sut.SutAdapter` 登记可无参构造的实现。当前 `SutAdapters.validate` 拒绝非内置实现的非空参数或凭证引用。
- 保持 `canonicalConfigHash(SutConfig)` 稳定，内置实现复用 `SutFingerprint`。凭证修订、项目隔离、限流和缓存由调度层处理。

## 调用与验证

- 保留 `SutEndpointPolicy` 出站校验。凭证只存 `credentialRef`，在三参数 `predict` 中按需取密。HTTP 复用 `SutHttpTransport` 的超时、响应限制与凭证保护，使用 `SutCalls.retry` 对 429、503 有界退避。用安全错误码抛出 `SutInvocationException`，日志、结果、轨迹和错误均不得暴露密钥。
- 返回 `PredictionResult`，对齐样本 ID、SUT 版本、输出和耗时。首字延迟、Token 用量与轨迹按实际观测填写。
- 参考 `SutAdaptersTest` 与 `RuntimePluginCatalogTest`，验证发现与登记、配置指纹、正常预测、地址拒绝、敏感信息回显、重试上限和异常响应。局部测试用 `mvn -pl hub-eval-engine -am test`。
