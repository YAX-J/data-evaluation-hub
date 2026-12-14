---
name: create-evaluator-plugin
description: 在 hub-eval-engine 开发或修改单点评分、成对比较、Benchmark 样本适配、沙箱评测或 LLM 裁判插件。
---

# 开发评判器

## 选择执行入口

- 单点实现 `PointwiseEvaluator`，由 `SuiteScoring` 执行。返回 `MetricScore`，归一化分数必须为 [0, 1] 内的有限值，原始值可空，显式给出通过标记和非空原因。
- 成对比较实现 `PairwiseEvaluator`，由 `ArenaService` 调用，返回 `PairwiseResult`。两个接口选其一。
- 同时实现 `PluginDescriptorProvider`。对照 [运行时目录](../../../hub-eval-engine/src/main/java/com/hub/eval/service/registry/RuntimePluginCatalog.java) 检查 `EVALUATOR` 描述符的 ID、版本和能力与 `id()`、`version()`、`evalMode()` 一致。沿用 Spring Bean 或 Java SPI 注册，验证套件按冻结 ID 和版本能解析插件。

## 按类型选取参考实现

查看 [evaluator](../../../hub-eval-engine/src/main/java/com/hub/eval/evaluator) 下对应实现和同名测试。

- 客观指标沿用 `ObjectiveMetrics`，本地确定性计算。Benchmark 在 `BenchmarkSamples` 区分评判样本和 SUT 输入，测试参考答案、隐藏用例不会发送给被测对象。
- 模型裁判沿用 `JudgeEvaluators` 的项目模型解析、`rubricVersion`、结构化解析与调用计量。用模拟模型测试无效响应和双向消偏。交换左右后先映射回原候选，正序选左、反序选右表示同一候选胜出。两轮都选左才是位置冲突的一个例子，该裁判记平票。加权结果无过半胜者时为 `TIE`，启用 `reviewTies` 时转 `NEEDS_REVIEW`。
- 代码评测复用 `SandboxEvaluators` 和 `DockerSandbox`，限制网络、时间和资源，确保失败清理。测试超时、非法输出和沙箱不可用，禁止回退到宿主执行。

局部测试用 `mvn -pl hub-eval-engine -am test`，同时关注 `RuntimePluginCatalogTest` 的发现与冲突检查。
