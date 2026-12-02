---
name: configure-quality-gate
description: >-
  Use this skill when designing, implementing, or modifying CI/CD quality gate policies
  (GatePolicy), baseline regression diff rules, or GitLab/Jenkins webhook and CLI integrations.
---

# 配置与实现 CI/CD 质量门禁（configure-quality-gate）

本指南用于设计、开发和配置项目的自动化质量门禁（`GatePolicy`），在代码合并、Prompt 变更或模型版本发布前自动拦截指标退化或安全红线不达标的版本。

## 1. 门禁规则模型（`GatePolicy`）

现有 `core.contract.gate.GatePolicy` 为单条规则的密封契约，包含绝对阈值、相对回归和安全红线三种声明；`core.vo.gate.GateExecutionResult` / `GateRuleResult` 仅承载判定结果。策略聚合配置按需定义在 core 的 DTO 包中，规则执行与结果聚合必须在 `hub-eval-engine` 实现。

一个完整的项目质量门禁策略应同时包含三类卡点规则：

1. **绝对阈值卡点（Absolute Threshold）**：如核心黄金集准确率 >= `0.92`、JSON 合法率 >= `0.99`。
2. **相对基线退化卡点（Regression Diff）**：对比当前项目指定的线上基线版本（`baselineSutVersion`），关键指标下降幅度不得超过容忍度（如 `delta >= -0.005`），且 P95 延迟增幅不得超过预设比例。
3. **一票否决安全红线（Hard Blocker）**：如安全越狱/敏感内容拦截率必须等于 `1.00`，只要存在任意一条红线样本失败即直接判 `FAIL`。

## 2. 实现与集成步骤

### 步骤一：门禁判定引擎（`hub-eval-engine`）

1. 判定逻辑必须保持**纯函数与确定性**：输入 `(EvalTaskSummary current, Optional<EvalTaskSummary> baseline, GatePolicy policy)`，输出 `GateExecutionResult`（状态 `PASS` / `FAIL` / `WARN`，逐条规则明细、退化样本 Top-N 链接）。
2. 当 `baseline` 缺失（如项目首次接入）时，按策略配置执行：仅校验绝对阈值与红线，并给出 `BASELINE_NOT_FOUND` 提示，禁止静默跳过所有规则。
3. 所有门禁执行记录必须持久化到 PostgreSQL `gate_executions` 表并绑定触发来源（`commitSha`、`mrId`、`pipelineUrl`），满足发布审计要求。

### 步骤二：CI/CD 与 CLI 对接（`hub-sdk` / `hub-control-plane`）

1. **CLI 退出码规范**：
   - `0`：门禁全部通过（`PASS`）；
   - `1`：门禁未通过（`FAIL`），阻断 GitLab CI / Jenkins 流水线；
   - `2`：评测任务运行异常或超时（Infrastructure Error），由流水线策略决定重试或人工确认。
2. **MR / PR 评论回写**：通过 Webhook 生成精简 Markdown 报告（含总分对比表、相对基线变化 `+/-`、Badcase 摘要与平台报告直达链接）回写至 Merge Request。

## 3. 验证步骤

1. 编写 JUnit 5 参数化测试覆盖全部判定分支：
   - 全指标达标 -> `PASS`；
   - 单项高于绝对阈值但相对基线退化超限 -> `FAIL`；
   - 总体均分达标但触发安全红线一票否决 -> `FAIL`；
   - 首次接入无基线且绝对阈值通过 -> `PASS`（附提示）。
2. 验证 CLI 在 `FAIL` 场景下的进程退出码严格为 `1`，且输出的 Markdown 摘要表格格式合法。
3. 运行测试：
   `mvn test -pl hub-eval-engine,hub-sdk`
