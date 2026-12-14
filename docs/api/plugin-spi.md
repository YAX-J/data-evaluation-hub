# F1.2 插件 SPI 契约

本功能统一插件接口、配置、上下文、结果与门禁规则声明。全部共享对象位于 `hub-core`，使用 Lombok `@Data`、final 字段、Jackson 和 Jakarta Validation 注解；构造入口仅检查字段约束并防御性复制集合。

core 不包含插件执行、配置哈希算法、推理缓存、去重、模型调用、评分、裁判消偏、门禁比较或 Spring 注册中心。上述逻辑由各业务模块或插件包实现。

## 1. 类型与包路径

| 能力 | 接口/声明 | 输入与输出 |
| :--- | :--- | :--- |
| 被测对象 | `core.spi.sut.SutAdapter` | `core.dto.sut.SutConfig`、`core.model.DataSample` → `core.vo.sut.PredictionResult` |
| 数据算子 | `core.spi.pipeline.DataOperator`、`RowOperator`、`BatchOperator` | `core.bo.pipeline.PipelineContext`、样本 → 样本列表；观测使用 `core.vo.pipeline.OperatorMetrics` |
| 自动评测 | `core.spi.eval.Evaluator`、`PointwiseEvaluator`、`PairwiseEvaluator` | `core.bo.eval.EvaluationContext`、样本、预测 → `core.vo.eval.MetricScore` / `PairwiseResult` |
| 门禁规则 | `core.contract.gate.GatePolicy` 及三个密封子类型 | 规则声明；判定输出为 `core.vo.gate.GateRuleResult` / `GateExecutionResult` |

表中 `core` 的完整前缀为 `com.hub.core`。枚举位于 `com.hub.core.enums`，实现类不得放入 core。

## 2. SUT 接入

```java
public interface SutAdapter {
    String type();
    PredictionResult predict(DataSample sample, SutConfig config);
    String canonicalConfigHash(SutConfig config);
}
```

接口对参数、结果、类型和哈希声明了校验注解。配置哈希必须为 SHA-256 小写十六进制；其确定性算法由适配器实现。F1.2 的测试桩返回固定测试值，仅用于契约验证；生产适配器在 D7 落地，见 [接口与契约说明](./README.md)。

`SutConfig` 字段：

- `projectId`、`sutVersion`：必填项目和服务版本绑定。
- `endpoint`：可空，本地或无需显式地址的适配器可不设置；网络地址许可、SSRF 边界等由业务服务校验。
- `credentialRef`：可空；非空时为非空白凭证引用，禁止传入明文 API Key。
- `parameters`：必填 JSON Map，无参数时显式传空 Map。core 只保护结构和不可变性，语义配置、凭证授权由业务模块校验。

`PredictionResult` 包含 `sampleId`、`sutVersion`、JSON `output`、`trace` 对象列表，以及可空的 `latencyMs`、`ttftMs`、`tpotMs`、`inputTokens`、`outputTokens`。未知观测保留 null，已观测为零时使用 0，禁止负数。输出和轨迹深层复制且不可修改。配置的 endpoint、凭证引用、参数以及预测正文和轨迹不出现在 Lombok 生成的 toString 中。

可选的 `usageComplete` 标明 Token 用量完整性。true 要求输入和输出计数均已提供。false 表示只知道部分用量或完全缺失，已知部分进入预算，报告不据此估算完整总量或收费。未声明的适配器沿用旧行为，序列化时省略该字段。REST 映射示例见 [SUT 接入说明](README.md)。

评测编排器负责确认样本已通过 `DataSampleFactory.verify`、预测的样本/服务版本与调用绑定一致，并校验项目权限。推理缓存仍采用 `(sutVersion, configHash, sampleHash)`，在项目命名空间内隔离。

## 3. 数据算子

`DataOperator` 声明非空的 `id()`、`version()`，逐条和批量实现均可通过此基础类型发现。

```text
List<DataSample> RowOperator.apply(DataSample sample, PipelineContext context);
List<DataSample> BatchOperator.apply(List<DataSample> samples, PipelineContext context);
```

列表及元素不得为 null。逐条算子返回空列表表示过滤；返回一个或多个样本表示转换或扩展。批量接口允许空输入和空输出。结果列表的实现不得修改原始样本；生产算子应返回独立的不可修改结果集合。

`PipelineContext` 绑定 `projectId`、`runId`、`inputVersionId`、`split` 和 JSON `parameters`。运行器负责验证输入/输出归属、分区隔离、处理结果指纹和新 DatasetVersion 血缘；SPI 本身不会自动检查这些业务关系。

`OperatorMetrics` 包含非负的 `inputCount`、`outputCount`、`filteredCount`、`errorCount`、`durationMs`，由运行器采集。合成/扩展允许输出多于输入，core 不强制输入输出计数等式。

## 4. 评测插件

`Evaluator` 声明 `id()`、`version()` 和 `evalMode()`。`PointwiseEvaluator` 使用 `POINTWISE`，`PairwiseEvaluator` 使用 `PAIRWISE`，后续注册中心须检查声明与接口类型一致。

```text
MetricScore PointwiseEvaluator.evaluate(DataSample sample, PredictionResult prediction,
                                       EvaluationContext context);
PairwiseResult PairwiseEvaluator.evaluate(DataSample sample, PredictionResult left,
                                          PredictionResult right, EvaluationContext context);
```

`EvaluationContext` 绑定项目、评测任务、套件版本与参数，全部由调用方授权并固定。指标接口不直接依赖特定厂商或业务 HTTP 协议。

`MetricScore` 包含：

- `metric`：指标键。
- `score`：必填、有限的 `[0, 1]` 归一化分值。
- `rawScore`：可空、有限的原始指标值，保留准确率、耗时等各自单位。
- `passed`：业务评判器提供的通过标记，core 不根据 score 推导。
- `reason`：非空白解释。

`PairwiseResult` 包含左右 `MetricScore`、解释和 `LEFT_WIN` / `RIGHT_WIN` / `TIE` / `NEEDS_REVIEW`。core 不根据两侧得分推算胜负；位置交换、冲突处理和多裁判投票由评测引擎执行。

## 5. 门禁规则声明

`GatePolicy` 是密封接口，其 JSON 类型判别字段为 `kind`：

| kind | 类型 | 字段与语义 |
| :--- | :--- | :--- |
| `ABSOLUTE` | `AbsoluteThresholdPolicy` | `ruleId`、`metric`、`operator`（GTE/LTE/EQ）、有限 `threshold`；阈值使用原始指标单位 |
| `REGRESSION` | `RelativeRegressionPolicy` | `ruleId`、`metric`、`unit`（ABSOLUTE/RATIO）、非负有限 `tolerance`、必填 `higherIsBetter` |
| `HARD_BLOCKER` | `HardBlockerPolicy` | `ruleId`、`metric`；要求该安全指标的所有样本通过，不能用平均分替代 |

RATIO 的 0.05 表示 5%，ABSOLUTE 的 0.005 表示原始指标单位的 0.005。构造这些对象不会执行阈值判断、回归计算或安全审查。未知 JSON kind 会被拒绝，不能通过类型字段实例化任意类。

这里的 GatePolicy 是单条规则声明。项目级策略组合、基线缺失行为、逐样本安全输入、审计与 CI/CD 关联模型按 F6.3 进一步定义，并通过业务引擎执行。

`GateRuleResult` 保存规则、指标、PASS/FAIL/WARN、解释及可空的当前值/基线值。`GateExecutionResult` 绑定 `projectId`、`evalTaskId`、总状态和非空规则结果列表；总状态由业务引擎提供，core 不聚合规则结果。门禁执行器必须检查同套件/版本/指标口径，缺失值不能伪造为零。

这些是内部 Java 契约；现有前端 OpenAPI 的策略聚合结构后续通过 core DTO/VO 与控制面映射对齐，本次不增加 HTTP 接口。

## 6. 插件发现与校验

ServiceLoader 注册文件位于实现模块或插件 JAR 的 `META-INF/services/`：

```text
com.hub.core.spi.sut.SutAdapter
com.hub.core.spi.pipeline.DataOperator
com.hub.core.spi.eval.Evaluator
```

每个文件逐行写实现类的完整名称。ServiceLoader 方式需要公共、可实例化的 provider；构造器依赖注入的 Spring 插件应由业务模块组件扫描或自动配置注册，不能假设 ServiceLoader 会自动注入 Spring 依赖。

```java
List<SutAdapter> adapters = ServiceLoader.load(SutAdapter.class).stream()
        .map(ServiceLoader.Provider::get).toList();
```

接口约束位于方法参数、返回值及列表元素上。普通 Java 调用和 ServiceLoader **不会自动执行方法校验**：Spring 业务实现需使用 `@Validated`，非 Spring 调用方需在调用前后使用 Jakarta `ExecutableValidator`。输入输出的字段约束不代替项目授权、样本归属、分区隔离、版本一致性或沙箱执行要求。

F1.2 将 Echo SUT、逐条过滤、批量透传、单点评分和成对平局五个 provider 放在 core 的测试源码和测试注册文件中。它们不进入生产 JAR。F2.2 已在执行服务实现真实 SPI/Spring 发现，并在控制面实现项目登记；可登记实现还须实现 PluginDescriptorProvider 提供版本化元信息和配置 Schema，详见 [注册中心约定](./plugin-registry-vault.md)。实际业务适配器、算子、评测器与门禁判定已在 D5~D12 落地：SUT 适配器位于 `hub-eval-engine` → `com.hub.eval.sut`，客观指标、裁判与沙箱位于 `com.hub.eval.evaluator.*`，清洗、去重、脱敏与合成算子在 `hub-pipeline` → `com.hub.pipeline.operator.*`，门禁判定在 `com.hub.eval.gate`。其中 `SemanticDeduplicationOperator`（F4.3 语义去重）与 `LeakageSimilarityProvider`（F3.3 向量相似度）属于外部可插拔 SPI，仓库内无内置实现。

## 7. 验证

仓库根目录使用 Java 21 执行 `mvn dependency:tree -Dverbose` 与 `mvn -B -Pisolated-build clean verify`。测试覆盖 ServiceLoader 发现及调用、方法参数/返回值/列表元素校验、共享对象 JSON 往返、三种门禁规则多态、未知类型拒绝、深层不可变、未知观测、分值边界及异常字段。

当时快照（2026-12-02）：全仓库 157 项测试通过，其中 F1.2 新增 85 项；core 91 项、控制面 15 项、流水线 51 项。当前默认构建口径为 `mvn -B -Pisolated-build clean verify`，464 项通过、1 项跳过，见 [仓库 README](../../README.md)。

core 的运行时依赖仍只有 Jackson 注解和 Jakarta Validation API，Lombok 为 provided；新增 Hibernate Validator 仅用于测试，不引入 Spring 或业务实现。
