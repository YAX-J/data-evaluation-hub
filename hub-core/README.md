# hub-core

本模块只定义**领域模型、数据契约和接口规范**，不包含业务逻辑、Spring 业务 Bean 或自动配置，不依赖其他业务模块。

DTO、VO、BO 等数据对象（包括接口专用对象）统一在本模块定义；其他 Java 模块通过 Maven 依赖直接复用。对象转换、业务处理、ORM 映射与持久化操作放在各业务模块。

## 已实现：F1.1 核心契约与 F1.2 插件 SPI

按类型组织源码包：

| 包 | 类型 | 文件 |
| :--- | :--- | :--- |
| `com.hub.core.model` | 领域模型 | `DataSample`、`DatasetVersion`、`LineageEdge` |
| `com.hub.core.dto` | 请求与传输对象 | `sut.SutConfig` |
| `com.hub.core.vo` | 结果与视图对象 | `sut.PredictionResult`、`pipeline.OperatorMetrics`、`eval.MetricScore` / `PairwiseResult`、`gate.GateRuleResult` / `GateExecutionResult` |
| `com.hub.core.bo` | 业务过程的数据载体 | `pipeline.PipelineContext`、`eval.EvaluationContext` |
| `com.hub.core.contract` | 共享数据契约 | `DataContract`、`FieldMapping`、`gate.GatePolicy` 及三种规则声明 |
| `com.hub.core.enums` | 枚举 | 数据分区、模态、评测模式、Pairwise 结果、门禁状态、比较运算及回归单位 |
| `com.hub.core.spi` | 接口规范 | `DataSampleFactory`、`DataContractMapper`，以及 `sut`、`pipeline`、`eval` 子包中的插件接口 |
| `com.hub.core.exception` | 异常 | `HubException` |
| `com.hub.core.util` | 模型辅助工具 | `ContractChecks`、`PayloadSnapshot` |

`DataSampleFactory` 定义样本规范化、指纹生成和验证的接口；`DataContractMapper` 定义声明式字段映射的执行接口。领域模型承载共享概念，DTO、VO、BO 按用途区分数据结构，均不承载业务执行逻辑。

`hub-control-plane`、`hub-pipeline`、`hub-eval-engine`、`hub-sdk` 已直接声明以下依赖，版本由父 POM 管理：

```xml
<dependency>
    <groupId>com.hub</groupId>
    <artifactId>hub-core</artifactId>
</dependency>
```

## 插件契约

- `spi.sut.SutAdapter`：插件类型、预测调用与规范化配置哈希接口；`SutConfig` 保存项目、服务版本、可选 endpoint、凭证引用和参数，`PredictionResult` 保存输出、轨迹、耗时及 Token 观测。
- `spi.pipeline.DataOperator`：算子 ID、版本；`RowOperator` 支持逐条转换/过滤/扩展，`BatchOperator` 支持批量处理。输出为空列表表示无输出，不能返回 null。编排器按项目、输入版本及分区绑定 `PipelineContext`，并采集 `OperatorMetrics`。
- `spi.eval.Evaluator`：指标 ID、版本和评测模式；`PointwiseEvaluator` 输出归一化 `MetricScore`，`PairwiseEvaluator` 输出包含明确胜负/平局/待复核状态的 `PairwiseResult`。
- `contract.gate.GatePolicy`：密封规则声明，包含 `AbsoluteThresholdPolicy`、`RelativeRegressionPolicy`、`HardBlockerPolicy`。结果使用 `GateExecutionResult` 与 `GateRuleResult`；core 不比较指标、不聚合门禁结论。

完整字段、注册路径、调用方义务与示例见 [插件 SPI 契约说明](../docs/api/plugin-spi.md)。F1.2 已通过测试资源注册 5 个测试桩验证 ServiceLoader；生产插件及注册中心按 F2.2、F4、F5、F6 后续功能实现，core 中没有生产插件实现或 Spring 业务 Bean。

## 模型写法

父 POM 统一引入 Lombok。模型使用 `@Data`、private final 字段、final 类及 `@Builder`，自动生成 getter、equals/hashCode/toString，不生成 setter。Jackson 使用 `@JsonCreator` / `@JsonProperty`，Jakarta Validation 描述字段约束。

构造入口仅保留字段合法性检查与集合防御性复制。`util` 下的 `ContractChecks`、`PayloadSnapshot` 专用于这些模型约束，不计算指纹、不执行字段提取或版本业务规则；其公开静态方法供 model、contract 包跨包调用。payload 接受 JSON 标量、字符串键 Map 和 List；深层复制保留 null、数值类型和对象字段顺序，拒绝循环结构和超过 128 层的嵌套。

```java
var draft = DataSample.builder()
        .sampleId("sample-1").modality(Modality.TEXT).split(DataSplit.EVAL)
        .sourceLineage(List.of()).tags(List.of("qa"))
        .payload(Map.of("question", "什么是数据血缘？"))
        .build();
// draft.getContentHash() == null：构造模型不会执行哈希计算。
```

`DataSample.contentHash` 可以为 null，表示待处理输入；非 null 时须为 64 位小写 SHA-256 十六进制。构造和 JSON 恢复只校验格式，不验证内容与哈希是否匹配。进入后续处理、评测或推理缓存前，必须调用 `DataSampleFactory.create(draft)` 或 `verify(sample)`。

## 业务实现的归属

| 能力 | 接口/模型 | 实现模块 |
| :--- | :--- | :--- |
| 样本数值规范化、指纹生成与验证 | `DataSampleFactory` / `DataSample` | `hub-pipeline` 的 `DataSampleService` |
| JSON Pointer 字段提取、重复目标和必填规则 | `DataContractMapper` / `DataContract` / `FieldMapping` | `hub-pipeline` 的 `DataContractService` |
| 版本父引用、血缘自环及存储地址规则 | `DatasetVersion` / `LineageEdge` | `hub-control-plane` 的 `DatasetVersionService` |
| Spring 注册、方法校验与 JSON 精度配置 | 业务模块配置 | 各业务模块 |

消费者依赖 core 接口，由应用装配提供相应实现；`hub-pipeline` 与 `hub-eval-engine` 不直接依赖彼此。

核心模型可以保存待校验的重复映射目标、父版本引用或自环边；业务模块在使用前显式校验。模型中的 `projectId` 仅标明租户，项目归属、RBAC、完整 DAG 无环及发布审批由后续资源服务校验。

## JSON 与验证

F2.2 新增不可变 PluginDescriptor、补充 SPI PluginDescriptorProvider，以及 registry/credential 请求、响应和密文内部载体；Permission 增加插件管理、凭证管理和凭证使用权限名称。core 不实现发现、Schema 校验、权限判断或加密，业务由执行服务与控制面承担。接入方式见 [插件注册与凭证托管](../docs/api/plugin-registry-vault.md)。

新增 `vo.system.ServiceHealthVO` 只描述 Actuator 探活状态，供内部客户端使用，不代替前端平台健康聚合接口。Feign 注解及自动配置放在 hub-clients，core 不包含远程调用实现。

core 的生产依赖为 Jackson 注解、Jakarta Validation API 和 Lombok，不引入 Spring Boot Starter、Spring Context 或 Jackson Databind。Databind、JUnit 5 和 Hibernate Validator 仅用于测试。普通 Java 调用及 ServiceLoader 不会自动执行 Jakarta 方法校验；业务模块应使用 `@Validated` 或显式的 `ExecutableValidator`。

JSON 边界应启用 Jackson `USE_BIG_DECIMAL_FOR_FLOATS`，避免十进制精度损失；JSON 整数恢复后的 Java 数值类型可能与输入不同。`DataSampleFactory.create` 统一数值表示，`verify` 按内容检查指纹。core 自身不注册 `ObjectMapper`。

在仓库根目录使用 Java 21 执行 `mvn clean test`。core 测试验证字段约束、JSON 往返和深层不可变性；业务规则及 Spring 容器测试位于各业务模块。
