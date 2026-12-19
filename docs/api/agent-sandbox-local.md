# 开源 Agent 沙箱本地运行与接入说明

面向自用环境评测从 GitHub 下载的开源 Agent 仓库，配套工具位于 `scripts/agent-sandbox/`，核心评测指标与配置生成器位于 `hub-eval-engine`。

## 1. 安全隔离架构

- **禁止宿主机回退**：[Invoke-AgentSandboxEval.ps1](../../scripts/agent-sandbox/Invoke-AgentSandboxEval.ps1) 在启动前强制检查 Docker Engine，不可用时立即以 `SANDBOX_UNAVAILABLE` 退出。
- **固定版本构建**：清单 `commitSha` 必须为 40 位小写十六进制 Git SHA，检出后核对 `git rev-parse --verify HEAD`，杜绝浮动分支污染双版本回归。
- **双网段与零密钥进容器**：
  - Agent 容器仅接入 `docker network --internal` 内部断外网网段，使用 `--read-only`、`--user=65534:65534`、`--cap-drop=ALL`、`--security-opt=no-new-privileges`、CPU/内存/PIDs 配额及有界 `tmpfs /tmp`；当宿主机安装 gVisor 时可在清单设置 `runtime.ociRuntime: runsc` 切换至用户态强隔离内核。
  - [llm_proxy.py](../../scripts/agent-sandbox/llm_proxy.py) 持有上游模型凭证，向宿主机提供 `/health` 和 `/predict`，通过内部网段访问 Agent。桥接层为每题生成独立路径 `/s/<run_id>/v1`，同一沙箱会话共用代理令牌。代理统计多轮用量、捕获工具调用，并在同一路径达到调用或 Token 上限后对下一次调用返回 `429`。该计量依赖客户端沿用分配的路径。
  - [agent_bridge.py](../../scripts/agent-sandbox/agent_bridge.py) 为每道样本建立独立临时目录并在单题结束后立即清理，统一输出 `agent-trace` 兼容 JSON。

## 2. 启动评测引擎并放行本机沙箱原点

假设本机沙箱桥接端口为 `18090`，启动 `hub-eval-engine` 时显式放行该回环原点：

```powershell
pwsh -NoProfile -File scripts/Start-LocalServices.ps1 -Profiles 'local,middleware' `
  -EvaluationArguments @('--hub.inference.private-origins[0]=http://127.0.0.1:18090')
```

也可在控制台「被测对象 → 开源 Agent 沙箱向导」输入 GitHub 仓库与 40 位 Commit SHA，由 `POST /api/v1/projects/{projectId}/suts/agent-sandbox/plan` 校验并生成 `hub-agent-sandbox.yaml`、沙箱启动命令与预填了 `usageMapping` 的 `agent-trace` 被测对象。

如果评测引擎运行在另一个容器，`127.0.0.1` 指向该容器自身。京东云验收使用引擎已配置的 `HUB_INFERENCE_PRIVATE_ORIGINS=http://host.docker.internal:18090`，将该主机名解析到应用网桥网关，并仅在网桥网关和回环地址临时映射代理端口。SUT 地址为 `http://host.docker.internal:18090/predict`。不要把代理发布到公网。只发送问题时可配置 `requestTemplate: {"prompt":"$.prompt"}`，将参考答案和预期工具留在评判端。

## 3. 执行本地预检或提交 Hub 正式评测

仓库内 `mock-agent` 的仓库路径和 SHA 是清单校验示例。实际构建需要可克隆的仓库、真实提交及可用上游。直接复测 GitHub 项目可用下文的 [Swarm 验收](#5-github-swarm-天气工具验收)。

```powershell
# 1) 校验清单并查看对应的 Hub SUT 注册载荷
python scripts/agent-sandbox/manifest.py --manifest scripts/agent-sandbox/examples/mock-agent/hub-agent-sandbox.yaml --host-port 18090 --emit-sut-request

# 2) 本地样本集沙箱演练（需本机 Docker Engine 就绪）
pwsh -NoProfile -File scripts/agent-sandbox/Invoke-AgentSandboxEval.ps1 `
  -ManifestPath path/to/hub-agent-sandbox.yaml `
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

## 5. GitHub Swarm 天气工具验收

在仓库根目录执行以下命令。需要 Linux、Bash、Docker、Git、Python 3、OpenSSL、curl、tar，构建阶段需要访问 GitHub、Python 镜像和 PyPI。可用 `SWARM_PYPI_INDEX` 指定可信的包索引。

```bash
bash scripts/agent-sandbox/examples/swarm-weather/smoke.sh
```

[复测脚本](../../scripts/agent-sandbox/examples/swarm-weather/smoke.sh) 核对 [OpenAI Swarm 固定提交](https://github.com/openai/swarm/commit/6af0b4caf37dca4526dfd98e9fbd8ce36e7eeb22)，只提取框架、天气示例和许可证。[入口](../../scripts/agent-sandbox/examples/swarm-weather/weather_entry.py) 仅启用示例自带的 `get_weather`，从工具执行结果生成轨迹。[模拟上游](../../scripts/agent-sandbox/examples/swarm-weather/fixture.py) 要求第二轮带回相符的城市、时间和示例固定温度。脚本使用一次性测试凭证和随机回环端口，不写入 Hub。每次运行执行三道题各一次，并验证鉴权、限流、目录清理和桥接停止后的探活。

### 2026-12-18 京东云 Hub 验收记录

使用 Linux Docker 和 Hub API 编排。三条合成天气题经防泄漏扫描和用户确认后发布为私有 EVAL 版本。登记 `agent-trace`，设置 `performanceMode=true`、`repeatN=3`、并发 2，分别检查工具顺序与参数 Schema、单步执行预算。云端服务使用验收时已有版本，脚本单独复测不重复创建这些资产。

| 项目 | 实测结果 |
| --- | --- |
| Hub 任务 | `6674e267-c27e-443e-be39-0150eee32bb6`，`SUCCEEDED`，3/3 |
| 私有版本 | `0a0f5b11-2a4c-4740-ac36-484becea9b74` |
| 评测套件 | `80975416-4bb5-4aa8-8354-b8366575a07f` |
| 被测对象 | `62ecbc6e-1a99-49e8-ae17-2c9250374ca5`，临时沙箱退出后端点离线 |
| 工具执行 | 北京、巴黎、东京各 3 次，共 9 次工具执行、18 次模型协议调用 |
| 两项指标 | 各题均值 1.0、标准差 0、`pass^3=1` |
| 模拟用量 | 输入 270、输出 180、合计 450，缓存命中率 0 |
| 隔离与清理 | 非 root、只读、单一内部网络、无默认路由、无上游密钥。缺令牌 401，超次 429，Agent 停止后探活 503。临时容器与网络剩余 0 |

本次验证覆盖真实 Swarm 工具执行与 Hub 计量、评分、报告。天气工具本身返回固定值，模型响应及 Token 数由测试服务给定，不能据此评价真实模型、实时天气准确性或实际费用。

## 6. 2026-12-18 京东云真实模型复测

评测引擎已更新，容器健康检查与网关清单生成通过，容器内 JAR 和云端构建产物的 SHA-256 均为 `8f33b8ee3315a856f72081eab4c88ed741d4a4ac549522887b18fb30a6c104e4`。其余应用沿用原容器。上节的独立脚本继续使用模拟上游。

本次复用第 5 节的 Swarm 提交、私有数据版本与套件。临时部署 [Qwen2.5-1.5B-Instruct Q4_K_M](https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF) 和 [llama.cpp b13435](https://github.com/ggml-org/llama.cpp/releases/tag/b13435)。权重来自魔搭 Qwen 仓库，SHA-256 为 `6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e`。模型容器限制 3 核、4 GiB、96 个进程，使用内部网络，无宿主机端口映射。模型服务启用鉴权、Jinja 模板和计量，设置上下文 4096、温度 0.15、单次生成上限 128。代理限制每题 3 次请求、4096 Token。

| 项目 | 独立复测结果 |
| --- | --- |
| 被测对象 | `30ed0140-d66f-4767-b1de-c1b28f97db97` |
| 评测任务 | `ccbfc413-9552-4e64-b260-463a1954e2bf`，`SUCCEEDED`，耗时约 36.5 秒 |
| 执行规模 | 并发 1，`repeatN=3`，3 题共 9 次独立执行，18 次模型推理 |
| 工具准确率、步骤效率 | 各题两项均值均为 1.0，标准差 0，`pass^3=1` |
| Hub 用量 | 输入 3690、输出 300、合计 3990 Token，任务与报告一致，Hub 预测缓存命中率 0 |
| 时延 | 报告 P95 和 P99 均为 3974 ms。统计对象是 3 条聚合记录，不能外推容量 |
| 模型侧核对 | [推理服务计数器](https://github.com/ggml-org/llama.cpp/blob/master/tools/server/README.md) 新增 300 个生成 Token，与报告输出一致。处理的提示 Token 增量为 366，和接口逐轮返回的完整输入长度分属不同口径 |

首次任务 `4046d9c9-71bd-447b-9a65-3814f50ba150` 因原生样本附带 `id` 而暂停。修复天气入口后用原任务恢复，3/3 完成。入口接受 `prompt` 及可选的 `id`、`sampleId`，只向模型发送问题。回归验证拒绝 `expected_tools`、`expectedTools` 和 `reference`。失败代次没有完整计量，按 [ReportPricing](../../hub-eval-engine/src/main/java/com/hub/eval/report/ReportPricing.java) 的规则，恢复任务的累计输入、输出保持未知。上表使用独立复测，未混入预检和恢复任务的用量。

真实模型决定工具调用并生成答复。示例天气工具仍返回固定温度，本次只验证工具调用、轨迹评分、计量和任务恢复，未验证实时天气质量。临时模型与沙箱退出后，报告保留，SUT 端点离线。

## 7. 2026-12-19 京东云真实天气端到端验收

沿用第 5 节的私有版本、套件和 Swarm 提交，第 6 节的 Qwen2.5-1.5B-Instruct Q4_K_M 和 llama.cpp。Hub 任务 `30c0df12-e505-48a4-896c-3f3b9b376025` 已成功完成，SUT 为 `2c153e11-4acd-44a1-8532-af5641227b98`。本次并发 1，`repeatN=3`，用时约 62 秒。

模型首轮根据问题选择工具和城市。断网 Agent 只能通过内部服务查询天气，独立的天气网关向 [Open-Meteo](https://open-meteo.com/en/docs) 请求指定城市坐标的当前气温和天气代码。每次查询都发送新的 HTTPS 请求。网关核对网格、摄氏度、时区和时效，将 WMO 代码映射为英文天气描述，并保留 API 响应。天气数据按 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) 署名使用。这里衡量模型答复与当次 API 数据的一致性，无法据此判断气象模型与地面实况的误差。

首次[仅提示词预检](evidence/swarm-weather-prompt-20261218.jsonl)的三次工具调用均正确，三条英文答复均未满足 JSON 格式。人工核对北京和巴黎的事实无误，东京漏掉了具体时间。随后在工具返回后使用 [JSON Schema](../../scripts/agent-sandbox/examples/swarm-weather/live_entry.py) 约束最终答复的字段和类型，未指定字段值，也未改写输出。[结构化预检](evidence/swarm-weather-structured-20261219.jsonl) 通过 3/3 后，另行提交了正式任务。

### 正式结果

[九次执行记录](evidence/swarm-weather-hub-20261219.jsonl)含工具轨迹、API 响应、模型原文和逐字段结论。请求时间为 05:25:54–05:26:49 UTC，数据均对应 2026-12-19 05:15 UTC。同一城市的三次请求落在同一气象时段，只覆盖三种天气输入。

| 城市参数 | 气温 | 天气代码及模型描述 | 工具正确 | 完整回答正确 |
| --- | ---: | --- | ---: | ---: |
| Beijing | −1.2 °C | 0 · clear | 3/3 | 3/3 |
| Paris | 8.9 °C | 61 · slight rain | 3/3 | 3/3 |
| Tokyo | 12.2 °C | 1 · mainly clear | 3/3 | 3/3 |

- Hub 的工具准确率、步骤效率均为 1.0。各题两项标准差均为 0，`pass^3=1`。报告 P95 和 P99 均为 6975 ms，仅有三条聚合记录。
- 独立核验要求每题恰好一次真实查询，轨迹为 `get_weather(location=目标城市)` 且成功。最终 JSON 仅允许 `city`、`temp_c`、`weather`、`utc`，36/36 个字段与对应的 API 响应一致。该结论由脚本复算，不属于上述两项 Hub 指标。
- 9 次天气响应、18 次模型推理，输入 2961、输出 693，共 3654 Token。逐次用量之和与 Hub 一致，模型生成计数增量为 693，Hub 预测缓存命中率为 0。预检用量单独计算。

### 复测

在仓库根目录使用 Python 3.10+ 离线重放。将文件换为预检记录时使用 `--repeat 1`，仅提示词组预期返回非零退出码。

```bash
python3 scripts/agent-sandbox/examples/swarm-weather/verify_evidence.py docs/api/evidence/swarm-weather-hub-20261219.jsonl --repeat 3
```

在线复测需使用 Linux Docker。先在内部网络部署支持工具调用和 JSON Schema 的模型，服务别名为 `qwen`，地址为 `http://qwen:8080/v1`，模型名为 `qwen2.5-1.5b-instruct`。设置 `SWARM_MODEL_NETWORK` 为该网络名，通过进程环境安全注入 `HUB_LLM_UPSTREAM_API_KEY`。模型容器不开放宿主机端口。

```bash
bash scripts/agent-sandbox/examples/swarm-weather/smoke.sh --live
```

默认 `--mock` 保留原模拟模式。`--live` 每城执行一次并在退出时输出记录。需要 Hub 发起评测时改用 `--serve-live`，约 600 秒后自动退出，也可提前终止。默认只发布到回环地址的 18090 端口。容器化 Hub 如需额外绑定私网网桥，设置 `SWARM_HUB_NETWORK=hub-net`，确认引擎已允许对应的私网来源。SUT 采用 `agent-trace`、`/predict` 和请求映射 `{"prompt":"$.prompt"}`。只接受第 5 节的三个问题。为每次任务单独保留网关输出中的 JSON 行，避免混入预检。退出后回收独立部署的临时模型及网络，Hub 报告保留，临时 SUT 端点随之离线。
