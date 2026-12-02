---
name: create-evaluator-plugin
description: >-
  Use this skill when implementing a new evaluation metric, benchmark suite, sandboxed
  code evaluator, or LLM-as-a-Judge rubric/debiasing evaluator in hub-eval-engine.
---

# 开发评测指标与智能裁判插件（create-evaluator-plugin）

本指南用于在 `hub-eval-engine`（或外部 SPI 插件包）中新增评测指标或裁判插件，支持确定性规则、沙箱执行、LLM-as-a-Judge 及 Pairwise 比较模式。

## 1. 评判器分类与选型

| 类型 | 适用场景 | 执行要求 |
| :--- | :--- | :--- |
| **Deterministic（确定性指标）** | EM、F1、JSON Schema 校验、正则、分类 AUC/准确率 | 纯 JVM 本地计算，零外部调用，100% 可复现 |
| **Sandboxed（沙箱执行）** | Java / Python / SQL 代码编译运行与单元测试 `pass@k` | 必须通过隔离 Docker / GraalVM 沙箱执行，严禁宿主机直跑 |
| **LLM-as-a-Judge（单点/成对裁判）** | 开放问答、摘要、RAG 忠实度/相关性、Agent 轨迹评估 | 必须通过 Spring AI `ChatClient` 调用，支持版本化 Prompt 模板 |

## 2. 开发步骤

### 步骤一：实现 `Evaluator` SPI

1. 实现 `hub-core` 的 `spi.eval.PointwiseEvaluator` 或 `PairwiseEvaluator` 接口，明确声明 `id()`、`version()`、`evalMode()`（`POINTWISE` / `PAIRWISE`）及所需输入字段契约（如 `reference`、`context_chunks`、`prediction`）。输入上下文在 `core.bo.eval`，单点和成对结果在 `core.vo.eval`；业务实现留在评测引擎。
2. 输出标准 `MetricScore`：包含归一化分数（建议统一映射到 `[0.0, 1.0]` 便于多维雷达图与门禁对比）、原始分值、是否通过布尔标记及可解释的 `reason`（裁判理由 / 失败定位）。

### 步骤二：LLM-as-a-Judge 强制消偏与稳定性规范

若开发基于大模型的裁判插件，必须遵守以下三条规则：

1. **模板版本化**：裁判 Prompt 与评分量表（Rubric）必须绑定 `promptVersion` 并支持结构化 JSON 输出（Spring AI `BeanOutputConverter`），禁止自由文本正则硬猜分数。
2. **Pairwise 位置交换消偏**：成对比较（A vs B）默认执行双向评估（`(A, B)` 与 `(B, A)` 各评一次）；若两次结果冲突则自动判为 `TIE`（平局）或标记待人工复核，消除位置偏见。
3. **多裁判校准支持**：支持配置多裁判模型投票，并在单元测试中提供针对人工标注黄金子集的 Spearman / Cohen's Kappa 一致性校验钩子。

### 步骤三：沙箱代码评测安全规范

若开发代码/SQL 执行类评测器：
- 必须设置严格超时（如单样本 <= 5s）、内存上限（如 <= 256MB）与 `networkMode=none`（断网隔离），并在执行结束后自动销毁临时容器/工作目录。

### 步骤四：注册与 ClickHouse 写入兼容

- 在 `META-INF/services/com.hub.core.spi.eval.Evaluator` 注册插件；
- 确保输出指标键值对兼容 `eval_sample_results` 表的 `scores Map(String, Float64)` 与 `reasons Map(String, String)` 结构，避免修改表结构。

## 3. 验证步骤

1. 使用固定测试夹具验证边界情况：空输出、超长输出、模型拒答、JSON 格式损坏、沙箱死循环超时。
2. 对于 LLM-as-a-Judge 插件，使用 Mock `ChatModel` 验证位置交换消偏逻辑（正序胜 + 反序负 -> 自动归为 `TIE`）及结构化解析容错。
3. 运行测试：
   `mvn test -pl hub-eval-engine`
