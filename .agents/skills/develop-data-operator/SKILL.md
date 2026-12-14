---
name: develop-data-operator
description: 在 hub-pipeline 开发或修改逐条及批量算子，包括清洗、过滤、去重、PII 脱敏、合成与 AI 标注。
---

# 开发数据算子

## 实现与执行

- 参照 [内置算子](../../../hub-pipeline/src/main/java/com/hub/pipeline/operator) 继承 `BuiltinOperator`，选择 `RowOperator` 或 `BatchOperator`。用 `describe` 声明封闭的参数 Schema，能力分别为 `ROW`、`BATCH`。字段名通过标准契约或配置读取。
- 注册为 Spring Bean 或按 [已有 SPI 清单](../../../hub-pipeline/src/main/resources/META-INF/services/com.hub.core.spi.pipeline.DataOperator) 登记无参实现。`RuntimePluginCatalog` 要求 `PluginDescriptorProvider`。[PipelineOperatorRunner](../../../hub-pipeline/src/main/java/com/hub/pipeline/engine/PipelineOperatorRunner.java) 会比对冻结描述符，包括名称、描述和 Schema。变更时考虑已发布版本的可重放性。
- `apply` 返回新样本列表，过滤用空列表，禁止 null 列表和元素。每批输入、总输出各至多 1000 条，保留模态、分区和已有血缘。执行器追加输入版本并规范化样本。跨批次去重等状态使用 `StatefulOperator` 和节点级 `OperatorState`，避免共享实例污染其他任务。

## 专项检查

- 脱敏沿用 `PrivacyRules` 和 `PrivacyRedactionOperator`，覆盖嵌套值、标签、证件、联系方式、银行卡、内网 IP 和凭证。审计记录字段与类型，禁止泄露原值。仅有 `piiChecked` 标签不足以证明脱敏，检查 `providesPrivacyCoverage` 对所有输出节点的要求。
- 合成沿用 `SyntheticOperator` 的项目模型绑定和调用计量，拒绝 GOLD 和非文本输入。新增合成样本标记 `synthetic=true`、`generatorModel`、`seedSampleId`，区分原样本标注，清除失效脱敏标记。
- 参考 `BuiltinOperatorsTest`、`SyntheticOperatorTest`、`PipelineSnapshotRecoveryTest`，按改动验证边界值、跨分区拒绝、确定性重放或断点恢复。局部测试用 `mvn -pl hub-pipeline -am test`。
