# hub-core

本模块只定义**领域模型、数据契约和接口规范**，不包含业务逻辑、Spring 业务 Bean 或自动配置，不依赖其他业务模块。

DTO、VO、BO 等数据对象（包括接口专用对象）统一在本模块定义；其他 Java 模块通过 Maven 依赖直接复用。对象转换、业务处理、ORM 映射与持久化操作放在各业务模块。

## 已实现：F1.1 核心契约

按类型组织源码包：

| 包 | 类型 | 文件 |
| :--- | :--- | :--- |
| `com.hub.core.model` | 领域模型 | `DataSample`、`DatasetVersion`、`LineageEdge` |
| `com.hub.core.dto` | 请求与传输对象 | `package-info.java`，对象类随接口需求补充 |
| `com.hub.core.vo` | 响应视图对象 | `package-info.java`，对象类随接口需求补充 |
| `com.hub.core.bo` | 业务过程的数据载体 | `package-info.java`，对象类随业务需求补充 |
| `com.hub.core.contract` | 共享数据契约 | `DataContract`、`FieldMapping` |
| `com.hub.core.enums` | 枚举 | `DataSplit`、`Modality`、`ErrorCode` |
| `com.hub.core.spi` | 接口规范 | `DataSampleFactory`、`DataContractMapper` |
| `com.hub.core.exception` | 异常 | `HubException` |
| `com.hub.core.util` | 模型辅助工具 | `ContractChecks`、`PayloadSnapshot` |

`DataSampleFactory` 定义样本规范化、指纹生成和验证的接口；`DataContractMapper` 定义声明式字段映射的执行接口。领域模型承载共享概念，DTO、VO、BO 按用途区分数据结构，均不承载业务执行逻辑。相关包可按 dataset、project、eval 等能力细分，目前没有需要迁移或新增的具体 DTO、VO、BO 类。

`hub-control-plane`、`hub-pipeline`、`hub-eval-engine`、`hub-sdk` 已直接声明以下依赖，版本由父 POM 管理：

```xml
<dependency>
    <groupId>com.hub</groupId>
    <artifactId>hub-core</artifactId>
</dependency>
```

其余 SUT、算子、评测器与门禁 SPI 按 F1.2 继续开发。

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

core 的生产依赖为 Jackson 注解、Jakarta Validation API 和 Lombok，不引入 Spring Boot Starter、Spring Context 或 Jackson Databind。Databind 和 JUnit 5 仅用于测试。

JSON 边界应启用 Jackson `USE_BIG_DECIMAL_FOR_FLOATS`，避免十进制精度损失；JSON 整数恢复后的 Java 数值类型可能与输入不同。`DataSampleFactory.create` 统一数值表示，`verify` 按内容检查指纹。core 自身不注册 `ObjectMapper`。

在仓库根目录使用 Java 21 执行 `mvn clean test`。core 测试验证字段约束、JSON 往返和深层不可变性；业务规则及 Spring 容器测试位于各业务模块。
