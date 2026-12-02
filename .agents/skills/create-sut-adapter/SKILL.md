---
name: create-sut-adapter
description: >-
  Use this skill when adding a new System Under Test (SUT) adapter or onboarding a new
  model/RAG/Agent/HTTP/gRPC endpoint via the SutAdapter Java SPI contract.
---

# 新增被测对象适配器（create-sut-adapter）

本指南用于为“数据·评测中心”接入新的被测对象（System Under Test，简称 SUT），例如：OpenAI 兼容大模型接口、RAG 检索问答服务、多步 Agent 工作流、gRPC 推理服务或传统业务算法 HTTP 接口。

## 1. 设计约束

- **统一契约**：所有被测对象必须实现 `hub-core` 中的 `com.hub.core.spi.sut.SutAdapter` 接口，配置使用 `core.dto.sut.SutConfig`，结果使用 `core.vo.sut.PredictionResult`，禁止在评测引擎主流程中写 `if (sutType == ...)` 分支调用具体客户端。
- **指标观测内建**：每次调用必须记录端到端耗时（`latencyMs`）、首字延迟（`ttftMs`，流式场景）、输入/输出 Token 数以及中间调用轨迹（`trace`，供 Agent/RAG 评测使用）。
- **幂等缓存友好**：适配器必须提供 `canonicalConfigHash()`，保证评测引擎可基于 `(sutVersion, configHash, sampleHash)` 命中 Redis 推理缓存。

## 2. 实现步骤

### 步骤一：定义配置模型与适配器实现

1. 在 `hub-eval-engine`（或独立的业务插件 JAR）中创建适配器类，实现 `SutAdapter`，按根目录 `AGENTS.md` 使用 Spring `@Component` / `@Service` 和构造函数注入：
   - `String type()`：返回全局唯一标识（如 `openai-compatible`、`rag-http`、`agent-trace`、`grpc-ml`）。
   - `PredictionResult predict(DataSample sample, SutConfig config)`：将 `DataSample.getPayload()` 映射为目标服务请求体，并返回标准化 `PredictionResult`。
2. **网络与并发规范**：
   - 使用 Java 21 Virtual Threads 友好的 HTTP 客户端（如 Spring `RestClient` / `WebClient` 或 `java.net.http.HttpClient`）或 `Spring AI` `ChatClient`。
   - 必须设置连接超时、读取超时以及针对 HTTP `429 / 503` 的指数退避重试，同时尊重项目级的并发限流令牌（Redisson RateLimiter）。
   - 严禁在代码中硬编码 API Key；所有密钥必须通过 `SutConfig` 中的 `credentialRef` 从控制面加密凭据库动态解密注入。

### 步骤二：注册 Java SPI

在模块的 `src/main/resources/META-INF/services/com.hub.core.spi.sut.SutAdapter` 文件中追加实现类的全限定类名，确保平台通过 `ServiceLoader` 或插件目录自动发现。普通 ServiceLoader 不执行校验注解，调用方需使用 Spring `@Validated` 或显式方法校验；构造器注入的 Spring 插件应由业务模块配置注册。

### 步骤三：脱敏与异常映射

- 将下游网络异常、超时、格式解析失败统一包装为 `SutInvocationException(errorCode, retryable, message)`，严禁将敏感鉴权 Header 打印到日志或写入 `EvalSampleResult`。

## 3. 验证步骤

1. 使用 **WireMock**（或 MockWebServer）编写 JUnit 5 契约测试，覆盖以下场景：
   - 正常单轮/多轮样本推理与 `latencyMs` / Token 统计准确性；
   - 下游返回 `429 Too Many Requests` 时的重试与退避行为；
   - 下游超时或返回非法 JSON 时正确抛出可观测的非致命样本级错误（不拖垮整批评测任务）。
2. 运行模块测试确认全部通过：
   `mvn test -pl hub-eval-engine`
