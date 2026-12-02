---
name: develop-data-operator
description: >-
  Use this skill when developing or modifying a data processing operator (deduplication,
  PII redaction, quality filtering, synthetic data generation, or format normalization)
  in hub-pipeline following the DataContract and immutable versioning rules.
---

# 开发数据加工与合成算子（develop-data-operator）

本指南用于在 `hub-pipeline`（或外部 SPI 插件包）中开发标准化的数据清洗、脱敏、去重、过滤或合成数据算子。

## 1. 核心约束

1. **不可变输出与血缘保留**：算子严禁原地修改输入数据集分片；必须读取输入 `DatasetVersion` 的样本流，输出全新样本流供平台固化为新 `DatasetVersion`，并保留每条样本的 `sourceLineage`。
2. **契约兼容（`DataContract`）**：算子只读取标准字段或通过参数传入的 `fieldMapping`（例如 `textField`、`messagesField`），禁止硬编码特定业务项目的 JSON 字段名。
3. **跨分区防泄漏**：任何跨样本全局算子（如去重、聚类、合成扩增）必须在 `TRAIN` 与 `EVAL/GOLD` 分区之间保持隔离边界；默认不得将 `GOLD` 评测样本混入训练数据或用于训练增强。
4. **可序列化与无状态**：算子实现类必须支持分布式调度序列化（如 Spark `MapPartitions` / Flink 算子），避免在算子实例字段中持有不可序列化的连接对象（数据库连接/HTTP 客户端应在 `open()` / `init()` 生命周期中初始化）。

## 2. 开发步骤

### 步骤一：定义算子参数 Schema 与 SPI 实现

1. 在 `hub-core` 的 `dto.pipeline` 子包创建普通 Java 算子配置类，统一采用 Lombok、Jackson 与 Jakarta Validation 注解（如 `@NotBlank`、`@Min`、`@Max`）定义前端表单可渲染的参数契约；按根目录 `AGENTS.md` 使用 JavaBean getter，不使用 `record`。算子业务实现在 `hub-pipeline`，使用 Spring 组件注解注册。
2. 实现 `hub-core` 定义的算子 SPI（例如 `RowOperator` 用于逐条清洗/脱敏/过滤，或 `BatchOperator` 用于 MinHash 去重/文档切片生成 QA）。
3. **合规算子特别要求（PII 脱敏）**：
   - 必须覆盖手机号、身份证号、邮箱、银行卡、内网 IP 与常见 API Key / Secret 模式；
   - 脱敏结果需附带 `redactedFields` 审计标记，供“跨项目共享准入检查”自动核验。
4. **合成数据算子特别要求（Synthetic Data）**：
   - 必须为每条合成样本打上 `synthetic=true`、`generatorModel` 与 `seedSampleId` 标签，防止后续合成数据被误用为真实黄金评测集。

### 步骤二：注册与指标埋点

- 在 `META-INF/services/com.hub.core.spi.pipeline.DataOperator` 注册算子，实现 `spi.pipeline.RowOperator` 或 `BatchOperator`；
- 通过统一统计上下文输出处理计数：`inputCount`、`outputCount`、`filteredCount`、`errorCount` 与处理耗时，用于写入 `PipelineRun` 运行报告。

## 3. 验证步骤

1. 编写 JUnit 5 单元测试，准备覆盖边界样本（空字符串、超长文本、嵌套 JSON、含 PII 样本、重复样本）的测试数据集夹具（Fixtures）。
2. 验证幂等性与防泄漏：同一批样本重复执行两次清洗算子，输出内容与顺序/哈希应完全一致；确认 `GOLD` 样本未被篡改或越界混入 `TRAIN`。
3. 运行模块测试：
   `mvn test -pl hub-pipeline`
