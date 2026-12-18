# 开源 Agent 沙箱本地运行与接入说明

面向自用环境评测从 GitHub 下载的开源 Agent 仓库，配套工具位于 `scripts/agent-sandbox/`，核心评测指标与配置生成器位于 `hub-eval-engine`。

## 1. 安全隔离架构

- **禁止宿主机回退**：[Invoke-AgentSandboxEval.ps1](../../scripts/agent-sandbox/Invoke-AgentSandboxEval.ps1) 在启动前强制检查 Docker Engine，不可用时立即以 `SANDBOX_UNAVAILABLE` 退出。
- **固定版本构建**：清单 `commitSha` 必须为 40 位小写十六进制 Git SHA，检出后核对 `git rev-parse --verify HEAD`，杜绝浮动分支污染双版本回归。
- **双网段与零密钥进容器**：
  - Agent 容器仅接入 `docker network --internal` 内部断外网网段，使用 `--read-only`、`--user=65534:65534`、`--cap-drop=ALL`、`--security-opt=no-new-privileges`、CPU/内存/PIDs 配额及有界 `tmpfs /tmp`；当宿主机安装 gVisor 时可在清单设置 `runtime.ociRuntime: runsc` 切换至用户态强隔离内核。
  - [llm_proxy.py](../../scripts/agent-sandbox/llm_proxy.py) 持有真实上游模型凭证，向 Agent 容器分发每题独立路径 `/s/<run_id>/v1` 与一次性短期令牌，自动统计多轮 `inputTokens`/`outputTokens`、捕获 `tool_calls` 轨迹并在超出 `maxCallsPerSample` 或 `maxTokensPerSample` 时返回 `429` 熔断死循环。
  - [agent_bridge.py](../../scripts/agent-sandbox/agent_bridge.py) 为每道样本建立独立临时目录并在单题结束后立即清理，统一输出 `agent-trace` 兼容 JSON。

## 2. 启动评测引擎并放行本机沙箱原点

假设本机沙箱桥接端口为 `18090`，启动 `hub-eval-engine` 时显式放行该回环原点：

```powershell
pwsh -NoProfile -File scripts/Start-LocalServices.ps1 -Profiles 'local,middleware' `
  -EvaluationArguments @('--hub.inference.private-origins[0]=http://127.0.0.1:18090')
```

也可在控制台「被测对象 → 开源 Agent 沙箱向导」输入 GitHub 仓库与 40 位 Commit SHA，由 `POST /api/v1/projects/{projectId}/suts/agent-sandbox/plan` 校验并生成 `hub-agent-sandbox.yaml`、沙箱启动命令与预填了 `usageMapping` 的 `agent-trace` 被测对象。

## 3. 执行本地预检或提交 Hub 正式评测

```powershell
# 1) 校验清单并查看对应的 Hub SUT 注册载荷
python scripts/agent-sandbox/manifest.py --manifest scripts/agent-sandbox/examples/mock-agent/hub-agent-sandbox.yaml --host-port 18090 --emit-sut-request

# 2) 本地样本集沙箱演练（需本机 Docker Engine 就绪）
pwsh -NoProfile -File scripts/agent-sandbox/Invoke-AgentSandboxEval.ps1 `
  -ManifestPath scripts/agent-sandbox/examples/mock-agent/hub-agent-sandbox.yaml `
  -HostPort 18090 `
  -DryRunLocal `
  -SamplesPath scripts/agent-sandbox/examples/mock-agent/samples.jsonl

# 3) 一键拉起沙箱并自动向 Hub 登记 SUT、运行套件评测与销毁容器
pwsh -NoProfile -File scripts/agent-sandbox/Invoke-AgentSandboxEval.ps1 `
  -ManifestPath path/to/hub-agent-sandbox.yaml `
  -HostPort 18090 `
  -SubmitToHub `
  -HubEndpoint 'http://127.0.0.1:8080' `
  -ProjectId '<projectId>' `
  -SuiteId '<suiteId>'
```

## 4. 配套内置 Agent 评判器与稳定性配置

创建 `EvalSuite` 时可组合以下内置指标：
- `hub.metric.agent-tool-accuracy`：核对 `expected_tools`（支持 `set_f1`、`subsequence`、`exact_sequence` 与 `validateArgs` 离线参数 Schema 校验）；
- `hub.metric.agent-step-efficiency`：检查 `maxSteps` 步数预算、`maxConsecutiveRepeats` 连续重复死循环与错误步骤惩罚；
- `hub.judge.pointwise`（搭配内置 `rubricId = "agent-task-completion"`）：结合脱敏工具轨迹摘要判断任务真实完成度；
- 发起评测时可设置 `repeatN`（`1..10`）执行同题多轮独立采样，评估非确定性 Agent 的得分均值、波动标准差与连续全通率（`pass^N`）。
