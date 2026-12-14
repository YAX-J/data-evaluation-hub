---
name: configure-quality-gate
description: 配置或修改评测发布门禁、基线回归与安全红线，处理 gate check 退出码、审计或门禁 Webhook 集成。
---

# 发布门禁与 CI 集成

## 定位规则与证据

- `hub-core` 的 `GateRuleConfig` 描述配置，`GatePolicy` 表示单条判定规则。[GateService](../../../hub-eval-engine/src/main/java/com/hub/eval/gate/GateService.java) 负责校验、取证和拆分规则。每项有绝对阈值，按配置追加红线、绝对退化量或比例退化规则。
- 候选须为成功的全量发布评测，提交 SHA 与冻结请求一致。基线对齐项目、套件和采样率，工程指标要求性能模式。保留幂等回放时的候选复验和 `GateStore` 的不可变审计。
- [GateDecision](../../../hub-eval-engine/src/main/java/com/hub/eval/gate/GateDecision.java) 只根据按规则 ID 组织的 `GateEvidence` 判定。总状态优先级为 `FAIL > WARN > PASS`，保留逐条原因。

## 测试判定与下游行为

- 参考 `GateDecisionTest`。绝对阈值缺当前值、红线缺证据或有违规均为 `FAIL`。回归按指标优劣方向计算退化，等于容忍度仍通过。比例容忍量按基线绝对值换算。
- **仅对启用的回归规则**，缺当前值、缺基线、缺基线指标或比例计算的基线为零时，`BLOCK` 判 `FAIL`，`ABSOLUTE_ONLY_WITH_WARNING` 判 `WARN`。其余规则继续判定。
- [HubCli](../../../hub-sdk/hub-cli/src/main/java/com/hub/sdk/cli/HubCli.java) 的 `gate check` 读取远端审计，`PASS` 退出 0，`FAIL` 退出 1，`WARN` 和请求或执行异常退出 2。修改 CLI 时用 `HubCliTest` 验证退出码和输出。修改 Webhook 时用 `GateWebhookVerifierTest`、`GateWebhookHttpTest` 和 `GateCommentsTest` 验证鉴权与回写。
- 根目录局部测试用 `mvn -pl hub-eval-engine -am test`，涉及 CLI 时用 `mvn -pl "hub-eval-engine,hub-sdk/hub-cli" -am test`。
