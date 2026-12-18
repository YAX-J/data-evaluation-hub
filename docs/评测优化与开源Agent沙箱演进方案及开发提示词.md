# 评测系统优化与开源 Agent 沙箱演进方案及开发提示词

> 制定时间：2026-12-18  
> 代码基线：`main @ d9af41b`（已完成线上实测 F1～F6 修复与双项目检索/定时回归验证）  
> 关联文档：[AGENTS.md](../AGENTS.md)、[code-style.md](./code-style.md)、[下一阶段演进与实施路线图.md](./下一阶段演进与实施路线图.md)、[开发与修改提示词.md](./开发与修改提示词.md)

---

## 0. 全局演进总览与推荐执行节奏

本文档整合两条并行演进主线：
- **主线 E（评测底座优化）**：针对当前 `hub-eval-engine` 源码审计暴露的执行瓶颈、统计口径偏浅与平台扩展耦合作出三阶段优化；
- **主线 A（开源 Agent 沙箱评测）**：面向「本机自用优先 → 按需产品化」，支持将 GitHub 下载的开源 Agent 源码固定 Commit 在隔离容器 + 受控 LLM 代理中运行并接入现有评测、报告与门禁体系。

### 总体实施路线矩阵

| 阶段 | 编号 | 核心工作项 | 预期收益 |
| --- | --- | --- | --- |
| **近期（提效降本 + Agent 后端先行）** | **E1** | `InferenceWorker` 滑动窗口 + 多裁判并行 + 裁判缓存 + 成对裁判计费 | 消除分页长尾队头阻塞，大幅缩短评测与裁判耗时、节省裁判 Token |
| **近期** | **E2** | 修复 `leaderboard` N+1 + `ObjectiveMetrics` 正则/Schema 缓存 + ClickHouse 物化列扩展 + 指标失败码细化 | 降低高并发分析查询与评分开销，排障原因更清晰 |
| **近期** | **E3** | 报告补充 **Bootstrap 95% CI** + 配对显著性检验 + 按 `tags` 分片统计 + Arena Bradley–Terry | 让小样本回归结论统计可信，杜绝全局均分掩盖子场景退化 |
| **近期（Agent Step 1）** | **A1** | `AgentTraceSutAdapter` 透传 Token 用量 + 新增 Agent 轨迹评判器（工具/参数/步数/死循环）+ 内置任务完成度 Rubric | 补齐“有轨迹无评判器、无用量”的短板，使 Hub 原生具备深度评测 Agent 能力 |
| **近中期（Agent Step 2）** | **A2** | 落地本机自用开源 Agent 沙箱 MVP（`llm-proxy` + `agent-bridge` + 固定 Commit 构建与隔离启停脚本） | 从 GitHub 拉取开源 Agent 源码即可一键隔离运行、测轨迹、计真实 Token 并双版本回归 |
| **中期（平台通用化）** | **E4** | 落地版本化 `TaskTemplate` 冻结快照 + 泛化 `hub.metric.grounded-citation` | 接入第 3～10 个新项目实现零 Java 内核改动 |
| **中期** | **E5** | `SutCapability` 能力协商 + **Re-evaluate（仅重评分不重推理）** | 建套件前置拦截口径不匹配，调指标无需重跑昂贵推理 |
| **中期** | **E6** | 多期趋势 API/看板 + 门禁动态基线（`LAST_PASSED_RELEASE`）与抗噪判定 | 定时回归产品化，免去每次发版手工修改基线任务 ID |
| **按需（业务驱动 / Agent Step 3）** | **A3 / E7** | Agent 沙箱产品化（独立 Runner + 控制台向导）+ 推理模型 `reasoning_content` / `repeatN`（`pass@k`/`pass^k`）+ OTel 轨迹摄入 / 外部 Python Worker / 多语言沙箱 | 支撑复杂 Reasoning 模型、线上轨迹沉淀与开源学术基准生态 |

> **推荐落地顺序**：`A1 → E1 → E2 → A2`（最快跑通自用开源 Agent 沙箱并获得明显提速降本）→ `E3 → E4 → E5 → E6`（补齐统计可信度与平台通用化）→ 按需启动 `A3 / E7`。

---

## 一、主线 E：评测系统三阶段优化详细方案

### 1.1 近期（先提效、低风险、高收益）

#### E1：推理滑动窗口、多裁判并行与裁判缓存
- **当前源码问题**：
  - [InferenceWorker.java](../hub-eval-engine/src/main/java/com/hub/eval/scheduler/InferenceWorker.java) 按 `PAGE_SIZE = 128` 同步分页，每页须等最慢的最后 1 条样本结束才能读取下一页，长尾慢样本会造成严重并发空转；
  - [JudgeEvaluators.java](../hub-eval-engine/src/main/java/com/hub/eval/evaluator/judge/JudgeEvaluators.java) 中多裁判投票与成对正反位置交换均为串行循环执行；且 `Pairwise.evaluate` 传 `billing = null` 未记录 Token 账单；
  - 推理有 [InferenceCache.java](../hub-eval-engine/src/main/java/com/hub/eval/scheduler/InferenceCache.java)，但昂贵的 LLM 裁判结果没有独立缓存；
  - [ArenaService.java](../hub-eval-engine/src/main/java/com/hub/eval/service/eval/ArenaService.java) 限制 `autoJudge` 单次最多 5 条且在 HTTP 请求内同步阻塞调用。
- **优化目标**：
  - `InferenceWorker` 改造为有界并发滑动窗口（预取下一页、保持活跃虚拟线程数接近 `concurrency` 上限、保持断点与心跳语义不变）；
  - `JudgeEvaluators` 使用虚拟线程并行调用多裁判与双向位置交换，补齐成对裁判 Token 计量；
  - 新增裁判结果内容寻址缓存（按 `projectId + rubricId + rubricVersion + judgeAlias + sampleHash + predictionHash` 隔离，受 TTL 与可开关策略控制）。

#### E2：查询 N+1、指标热点缓存与失败码细化
- **当前源码问题**：
  - [ReportService.java](../hub-eval-engine/src/main/java/com/hub/eval/report/ReportService.java) 的 `leaderboard` 在循环内逐条调用 `suts.find(project, id)`，存在 N+1 查询；
  - [ReportQueries.java](../hub-eval-engine/src/main/java/com/hub/eval/analytics/ReportQueries.java) 的 `BADCASES` 与 `RANKS` 仍在查询时解析大字段 `prediction_json`；
  - [ObjectiveMetrics.java](../hub-eval-engine/src/main/java/com/hub/eval/evaluator/deterministic/ObjectiveMetrics.java) 逐样本重复编译正则与 JSON Schema，且 `tokens()` 硬上限 2048 易使长文本直接失败；
  - [SuiteScoring.java](../hub-eval-engine/src/main/java/com/hub/eval/evaluator/SuiteScoring.java) 将所有评判器异常一律折叠为 `"EVALUATOR_FAILED"`，排障信息不足；
  - [InferenceRateLimiter.java](../hub-eval-engine/src/main/java/com/hub/eval/scheduler/InferenceRateLimiter.java) 仅按 `project` 全局限流且每次调用都执行 `trySetRate`，不同 SUT 相互挤占配额。
- **优化目标**：
  - `leaderboard` 改为批量查询 SUT 元数据；
  - `ObjectiveMetrics` 为正则和校验后的 JSON Schema 增加有界 LRU 缓存，支持参数化长度上限，并细化安全失败码（如 `METRIC_INPUT_TOO_LONG`、`METRIC_SCHEMA_INVALID`、`METRIC_RUNTIME_ERROR`，严禁回显原始输入）；
  - 扩展 ClickHouse 物化列覆盖排行与难例高频字段；
  - 限流器升级为 `project + target` 双层限流并避免每请求重复 `trySetRate`。

#### E3：小样本可信统计、配对显著性检验与分片分析
- **当前源码问题**：
  - [ReportService.java](../hub-eval-engine/src/main/java/com/hub/eval/report/ReportService.java) 置信区间仅采用正态近似 `1.96 * deviation / sqrt(count)` 并硬截断至 `[0, 1]`，对 12～50 题小样本或接近 0/1 的得分严重失真；
  - `compare()` 仅输出涨跌题数，无配对显著性检验；
  - 报告只出全局均分，缺少按样本 `tags`（领域/难度/语言/可答与拒答）的分片拆解；`BADCASE_THRESHOLD = 0.6` 写死。
- **优化目标**：
  - 对 `count <= 5000` 默认启用固定种子的 **Percentile Bootstrap（1,000 次重采样）95% CI**，大样本保留正态近似；
  - `RegressionDiffVO` 增加 `pValue`、`statisticallySignificant`、`testMethod`（二值指标采用 McNemar 检验，连续指标采用配对 Bootstrap 差值检验）；
  - Arena 排行榜增加 Bradley–Terry 评分与 Bootstrap CI；
  - 报告与难例接口支持按样本 `tags` 的分片指标汇总（Slice Breakdown）与可配置 `badcaseThreshold`。

---

### 1.2 中期（平台通用化、增量重评与智能门禁）

#### E4：版本化 `TaskTemplate` 与泛化 `grounded-citation`
- **当前源码问题**：[BenchmarkSamples.java](../hub-eval-engine/src/main/java/com/hub/eval/evaluator/benchmark/BenchmarkSamples.java) 硬编码 6 套模板与私有字段集合；[StellarCitationEvaluator.java](../hub-eval-engine/src/main/java/com/hub/eval/evaluator/deterministic/StellarCitationEvaluator.java) 硬编码星笺字段 `postId`、`kind="post"`、`doneReason="refused"`。
- **优化目标**：
  - 在 `hub-core` / `hub-control-plane` / `hub-eval-engine` 建立不可变版本化 `TaskTemplate`（受控变量占位符、RE2J/JsonPath/CodeFence 提取器、私有字段剥离、依赖能力声明），`createSuite` 冻结完整快照；
  - 保留 6 套内置只读模板兼容老套件；
  - 将 `stellar-citation` 泛化为参数化的 `hub.metric.grounded-citation`，老 ID 保持兼容别名。

#### E5：`SutCapability` 能力协商与 `Re-evaluate`（仅重评分）
- **当前源码问题**：`SutAdapter` 未声明支持的能力集合，不兼容组合到执行阶段才暴露；调整或新增评判器时无法复用既有预测快照直接重评。
- **优化目标**：
  - 在 `hub-core` 定义 `SutCapability`（`GENERATE`、`STREAM`、`LOGPROB`、`TOOL_CALL`、`STRUCTURED`、`MULTIMODAL`），并在 `PluginDescriptor` 中声明，建套件与提交评测前强校验 `requiredCapabilities ⊆ adapterCapabilities`；
  - 缓存键纳入能力模式；
  - 新增 `Re-evaluate` 能力：基于同一不可变数据版本上已成功完成的预测产物，仅执行新绑定的评判器并落盘独立评测记录，不再触发昂贵 SUT 推理。

#### E6：多期趋势产品化与门禁动态基线
- **当前源码问题**：定时回归与趋势汇总目前停留在外围 `scripts/regression/` 脚本；[GateService.java](../hub-eval-engine/src/main/java/com/hub/eval/gate/GateService.java) 只能绑定静态 `baselineTaskId`，每次发布后需要人工改策略。
- **优化目标**：
  - 新增 `GET /api/v1/projects/{projectId}/suites/{suiteId}/trends`（ClickHouse 聚合质量、延迟、成本、缓存命中率走势）与 `hub-web` ECharts 趋势折线图；
  - 门禁策略支持动态基线解析模式（如 `STATIC_TASK` / `LAST_PASSED_RELEASE`）以及可选的统计显著性抗噪选项（退化超阈值且 `pValue < alpha` 才硬阻断，否则输出 `WARN`）和按 `tags` 分片红线。

---

### 1.3 按需（业务驱动的高阶能力）

#### E7：推理模型扩展、多采样稳定性与外部生态
- **推理模型与稳定性**：扩展 [OpenAiCompatibleSutAdapter.java](../hub-eval-engine/src/main/java/com/hub/eval/sut/OpenAiCompatibleSutAdapter.java) 解析 `tool_calls`、`reasoning_content`（区分思考 Token 与输出 Token）与 `response_format`；评测运行支持样本级 `repeatN` 采样以输出均值、方差、`pass@k` 与 `pass^k`（连续多次全对率）。
- **生态互联**：按需提供 OTel GenAI / OpenInference 轨迹摄入接口（线上坏轨迹 → 脱敏 → 离线回归集）、受控外部 Python Worker 桥接协议（复用 `lm-eval`/`Ragas` 且不破坏 Java 安全边界）与多语言沙箱池。

---

## 二、主线 A：开源 Agent 沙箱评测方案（自用优先 → 按需产品化）

### 2.1 架构定位与安全红线

- **与现有 [DockerSandbox.java](../hub-eval-engine/src/main/java/com/hub/eval/evaluator/sandbox/DockerSandbox.java) 的边界**：
  - 现有 `DockerSandbox` 负责**单样本 5 秒内代码/SQL 片段评测**；
  - 新增的 **Agent 沙箱**负责**任务级长生命周期运行从 GitHub 拉取的开源 Agent 仓库**，探活就绪后接入 `hub-eval-engine` 跑完整套件，任务终态或 TTL 到期强制销毁。
- **自用环境核心架构（三件套）**：
  1. **隔离运行网段（`docker network --internal`）**：开源 Agent 容器无外网权限、无法访问宿主机其他端口与 Hub 数据库；容器采用非 root、只读源码挂载、`--cap-drop=ALL`、`no-new-privileges`、CPU/内存/PIDs/单题超时与总 TTL 限制；每题使用独立临时 `/tmp/sample-<id>` 工作目录并在返回后清空；Docker 不可用时**严禁回退宿主机直接执行开源代码**。
  2. **受控 LLM 代理（`llm-proxy`）**：挂接在隔离网段边缘，Agent 容器仅拿到 `OPENAI_BASE_URL=http://llm-proxy:18080/v1` 和一次性伪造 Key（真实 API Key 绝不进 Agent 容器）；Proxy 仅转发白名单模型端点（如本机 Ollama 或指定 OpenAI 兼容端点），并按 `X-Hub-Sample-Id` 精确统计该题总轮次、Input/Output Token、记录 `tool_calls` 轨迹、实施单题最大调用轮次与 Token 熔断（防 Agent 死循环烧钱）。
  3. **双形态入口桥接（`agent-bridge`）**：
     - 自带 HTTP/OpenAI API 的开源 Agent：直接通过健康检查与字段映射对接；
     - 纯 Python 函数 / CLI 型开源 Agent：容器内注入轻量 HTTP Bridge（`GET /health`、`POST /predict`），按声明式清单调用入口，输出统一 JSON（`text`、`trace`、`tool_calls`、`retrieved_contexts`、`usage`），无缝对接 `AgentTraceSutAdapter`。

### 2.2 声明式接入清单约定（`hub-agent-sandbox.yaml`）

```yaml
repo: https://github.com/owner/open-agent.git
commitSha: "0123456789abcdef0123456789abcdef01234567" # 必填：固定 40 位小写 SHA
runtime:
  dockerfile: Dockerfile          # 可选；缺省时使用受控模板 python-3.12 / node-22
  installCmd: "pip install --no-cache-dir -r requirements.txt"
  entryType: python-callable      # http | python-callable | cli
  entry: "app.agent:solve"        # http 模式填启动命令，cli 模式填命令模板
  port: 8000
  healthPath: "/health"
  sampleTimeoutSeconds: 120
resources:
  cpus: "2.0"
  memory: "2g"
  pidsLimit: 128
  ttlMinutes: 30
llmProxy:
  upstreamUrl: "http://host.docker.internal:11434/v1"
  model: "qwen3:8b"
  maxCallsPerSample: 15
  maxTokensPerSample: 32000
```

### 2.3 三步落地拆分（Step 1 ～ Step 3）

| 步骤 | 名称 | 核心交付物 | 落点位置 |
| --- | --- | --- | --- |
| **Step 1（A1）** | **补齐 `hub-eval-engine` Agent 评测能力** | ① `AgentTraceSutAdapter` 接入 `RestUsageMapping` 支持透传 Token 用量与完整度；<br>② 新增内置轨迹评判器：`hub.metric.agent-tool-accuracy`（工具选择/顺序/参数 Schema 校验）、`hub.metric.agent-step-efficiency`（步数预算与重复死循环检测）；<br>③ `RubricCatalog` 新增内置量表 `agent-task-completion`；<br>④ 补齐 JUnit 5 完整单测 | `hub-eval-engine` |
| **Step 2（A2）** | **落地本机自用开源 Agent 沙箱 MVP** | ① 轻量 `llm-proxy`（白名单转发 + 按题汇总 Token/轮次/轨迹 + 死循环熔断）；<br>② `agent-bridge`（支持 `http` / `python-callable` / `cli` + 每题独立 `/tmp` 清理）；<br>③ 一键编排脚本 `Invoke-AgentSandboxEval.ps1`（拉取固定 Commit → 构建不可变镜像 → 启动隔离网段容器与代理 → 登记临时 `agent-trace` SUT → 跑 Hub 套件并导出报告 → 无论成败自动清理容器与网络）；<br>④ 附 1 个最小示例 Agent（模拟工具调用 + 多轮模型调用）用于离线/本机端到端验收 | `scripts/agent-sandbox/` |
| **Step 3（A3）** | **产品化与多形态扩展（按需）** | ① 将 Step 2 编排层抽为独立隔离服务 `hub-sandbox-runner`（不在 `hub-eval-engine` 挂 `docker.sock`）；<br>② 控制台新增「GitHub 源码沙箱评测」向导、构建/运行日志流与双 Commit 对比入口；<br>③ 按需引入 gVisor (`runsc`) / Kata 运行时、Tool Mock 桩与样本级快照重置（面向 SWE-bench 类代码仓库 Agent） | 独立 Runner + `hub-control-plane` / `hub-eval-engine` / `hub-web` |

---

## 三、可直接复用的开发提示词手册

> **使用方式**：每次执行下方任意一条提示词前，请将其与「0. 全局通用前缀」一并发送给 Coding Agent。每条提示词均按独立可验证闭环设计，建议**一条一个迭代、跑通验证后再进入下一条**。

### 0. 全局通用前缀（每次执行必带）

```markdown
请严格遵循仓库根目录 `AGENTS.md` 与 `docs/code-style.md` 规范执行本次开发：
1. **架构边界**：`hub-core` 只放模型、DTO、VO、BO、枚举、SPI 与异常，不写业务逻辑或 Spring Bean；业务服务之间禁止互相添加 Maven 实现依赖，跨服务同步调用走 `hub-clients`。所有项目 API 保持 `/api/v1/projects/{projectId}/...` 并执行身份、归属与 RBAC 校验。
2. **数据库迁移红线**：严禁修改已存在的 Flyway 迁移脚本（`hub-control-plane` 已有 `V1`～`V16`，新迁移从 `V17__*.sql` 起；`hub-eval-engine` 已有 `V1`～`V9`，新迁移从 `V10__*.sql` 起）。
3. **代码与文档规范**：DTO/事件用普通类 + Lombok `@Data`，快照模型用 `final` 类 + `private final` 字段 + `@Builder`；严格遵守中文 Javadoc、`@param`/`@return`、无通配符导包、安全错误码不回显原始输入或凭据。
4. **Git 纪律**：先检查当前分支与工作区状态；**未经明确指令，严禁执行 `git commit` 或任何产生提交的合并**。
5. **验证门禁**：后端改动在仓库根目录使用 JDK 21 运行 `mvn -B -Pisolated-build verify`（确保 Spotless、Checkstyle 与全部 JUnit 5 用例通过）；涉及前端或 OpenAPI 契约改动须同步更新 `docs/api/openapi.json` 并在 `hub-web` 运行 `npm run format:check` 和 `npm run check`。
```

---

### Prompt A1（Agent Step 1）：补齐 `hub-eval-engine` 开源 Agent 轨迹评判与 Token 用量映射

> **推荐优先级**：最高（轻量、零破坏、为开源 Agent 沙箱打好内核底座）  
> **涉及模块**：`hub-eval-engine`（先阅读 `.agents/skills/create-sut-adapter/SKILL.md` 与 `.agents/skills/create-evaluator-plugin/SKILL.md`）

```markdown
请在当前开发分支完成「开源 Agent 沙箱评测 Step 1：补齐后端 Agent 轨迹评判与 Token 用量透传」：

### 任务清单
1. **扩展 `AgentTraceSutAdapter` 支持 Token 用量映射**：
   - 检查 `hub-eval-engine/src/main/java/com/hub/eval/sut/AgentTraceSutAdapter.java` 与 `HttpRestSutAdapter.java`、`RestUsageMapping.java`。
   - 为 `AgentTraceSutAdapter` 的 `configProperties()` 和 `validate()` 接入 `usageMapping`（复用 `RestUsageMapping.SCHEMA` 与 `RestUsageMapping.validate`），保留既有 `LimitedJsonPath.MAPPING_SCHEMA` 配置兼容。
   - 在 `predict()` 中若配置了 `usageMapping`，调用 `RestUsageMapping.apply(...)` 将 Agent 内部多轮聚合的 `inputTokens`、`outputTokens`、`usageComplete` 写入 `PredictionResult`，支持从顶层响应对象或 `responsePath` 选定对象读取（与 `HttpRestSutAdapter` 语义保持一致且不破坏现有测试）。

2. **新增确定性 Agent 轨迹评判器（注册为 Spring SPI Bean + `PluginDescriptorProvider`）**：
   - 在 `hub-eval-engine/src/main/java/com/hub/eval/evaluator/deterministic/` 新增 `AgentMetrics.java`（配置类注册以下两个独立 `PointwiseEvaluator` Bean，版本 `1.0.0`）：
     a) `hub.metric.agent-tool-accuracy`：
        - 从 `prediction.getTrace()` 读取工具调用序列（兼容 `name`/`tool`/`tool_name` 与 `arguments`/`args`/`input` 字段）；
        - 从样本 `payload` 读取预期工具定义（如 `expected_tools` 列表或含 `name` + 可选 `schema` 的对象列表）；
        - 支持运行参数 `matchMode`（`set_f1` 默认、`subsequence`、`exact_sequence`）与 `validateArgs`（布尔值，默认 `false`；开启时复用离线受限 JSON Schema 规则校验每次工具调用参数合法性，禁止 `$ref`/`pattern` 等受限关键字）；
        - 输出 `[0, 1]` 归一化分值与清晰安全中文原因（严禁回显样本或参数原文）。
     b) `hub.metric.agent-step-efficiency`：
        - 统计 `prediction.getTrace()` 总步数、失败步数（如 `status == "error"` 或含非空 `error` 字段）与连续重复调用（相邻两步工具名与规范化参数完全一致视为潜在死循环）；
        - 支持参数：`maxSteps`（正整数，默认 `15`）、`maxConsecutiveRepeats`（正整数，默认 `2`）、`errorPenalty`（`[0, 1]`，默认 `0.15`）；
        - 超出 `maxSteps` 或触发死循环阈值时按规则扣分并置 `passed = false`，输出结构化安全原因。

3. **补充 Agent 内置裁判量表**：
   - 在 `hub-eval-engine/src/main/java/com/hub/eval/evaluator/judge/RubricCatalog.java` 的 `BUILT_INS` 新增内置量表 `agent-task-completion`（版本 `1`），说明如何结合问题、参考预期、最终回复与轨迹判断 Agent 是否真实完成任务而非编造工具结果。
   - 检查 `JudgeEvaluators#input`：在安全裁剪（有界长度）前提下，将脱敏/受控的 `trace` 摘要投影进裁判输入（仅保留工具名、状态与有界结果摘要，绝不包含凭证或模型版本元数据）。

4. **单元测试与验证**：
   - 补齐 `SutAdaptersTest`（覆盖 `agent-trace` 配置 `usageMapping` 正常、缺省、非法合计报错与不破坏既有配置）；
   - 新增 `AgentMetricsTest`（覆盖空轨迹、三种 `matchMode`、参数 Schema 合法/非法/受限关键字、步数超限、连续重复死循环、正常达标与非法参数校验）；
   - 检查并更新 `RuntimePluginCatalogTest` / `RubricCatalogTest` 确保新插件与内置量表可被正确发现与校验；
   - 执行 `mvn -B -Pisolated-build verify`，汇报改动文件与测试结果。
```

---

### Prompt A2（Agent Step 2）：落地本机自用开源 Agent 沙箱运行器 MVP

> **推荐优先级**：紧随 A1 之后  
> **涉及位置**：`scripts/agent-sandbox/` 与 `docs/api/agent-sandbox-local.md`（独立运行器，不污染后端核心依赖）

```markdown
请在当前开发分支实现「开源 Agent 沙箱评测 Step 2：本机自用 MVP 运行器与端到端自测示例」（全部代码位于 `scripts/agent-sandbox/`，不修改后端业务服务核心代码）：

### 核心设计要求
1. **声明式清单规范（`scripts/agent-sandbox/schema.md` 与示例 `examples/mock-agent/hub-agent-sandbox.yaml`）**：
   - 必填字段：`repo`（Git URL 或本地只读演示路径）、`commitSha`（固定 40 位小写十六进制，禁止浮动分支）、`runtime`（`dockerfile` 或受控基础模板、`entryType`: `http` / `python-callable` / `cli`、`entry`、`port`、`healthPath`、`sampleTimeoutSeconds`）、`resources`（`cpus`、`memory`、`pidsLimit`、`ttlMinutes`）、`llmProxy`（`upstreamUrl`、`model`、`maxCallsPerSample`、`maxTokensPerSample`）。

2. **受控 LLM 代理（`scripts/agent-sandbox/llm-proxy/`，Python 标准库或轻量 ASGI，附专用 `Dockerfile`）**：
   - 仅转发 OpenAI 兼容 `/v1/chat/completions` 至白名单 `UPSTREAM_URL`；真实上游 API Key 仅由代理进程环境变量持有，严禁透传给 Agent 容器；
   - 校验 Agent 容器请求携带的 `Authorization: Bearer <ephemeral-token>` 与可选 `X-Hub-Sample-Id`；
   - 按 `sample_id` 在内存中累计该题的调用次数、`prompt_tokens`、`completion_tokens`、延迟与 `tool_calls` 摘要，超 `maxCallsPerSample` 或 `maxTokensPerSample` 时返回 HTTP 429 熔断防止死循环；
   - 仅向宿主/桥接侧提供内部统计拉取端点 `GET /internal/usage/{sample_id}`（独立内部令牌鉴权），不向 Agent 容器暴露。

3. **双形态 Agent 容器桥接层（`scripts/agent-sandbox/agent-bridge/bridge.py`）**：
   - 提供 `GET /health` 与 `POST /predict`；
   - 支持 `python-callable` 与 `cli` 两种无 HTTP 入口模式：每道题创建独立 `/tmp/sample-<uuid>` 工作目录并在调用结束或超时后强制清理；向 Agent 子进程注入 `OPENAI_BASE_URL`（指向同隔离网段 `llm-proxy`）与一次性伪造 Key；
   - 调用结束后从 `llm-proxy` 合并该题真实聚合 `usage`（`inputTokens`、`outputTokens`、`usageComplete`）与代理捕获的 LLM 调用轨迹，统一输出 `agent-trace` 兼容 JSON：`{ "text": "...", "trace": [...], "tool_calls": [...], "retrieved_contexts": [...], "usage": { "inputTokens": ..., "outputTokens": ..., "usageComplete": true } }`。

4. **一键编排脚本（`scripts/agent-sandbox/Invoke-AgentSandboxEval.ps1`，PowerShell 7.4+）**：
   - 校验本机 Docker 可用（不可用直接报错退出，**禁止回退宿主机直接运行源码**）；
   - 按清单在临时工作目录检出固定 `commitSha`（验证 `git rev-parse HEAD` 与声明一致）并构建本地不可变镜像；
   - 创建 `docker network create --internal` 隔离网段，启动 `llm-proxy`（桥接隔离网段与上游模型）和 Agent 容器（非 root、`--cap-drop=ALL`、`--security-opt=no-new-privileges`、显式 `--cpus`/`--memory`/`--pids-limit`、只读根文件系统 + 有界 `/tmp` tmpfs、仅映射 `127.0.0.1:<port>`）；
   - 等待 `/health` 就绪；支持 `-DryRunLocal`（不连 Hub，直接用本地 JSONL 样本验证代理、桥接、Token 汇总与熔断）和 `-SubmitToHub`（按 Hub API 登记 `agent-trace` SUT，version 绑定 40 位 `commitSha`，触发套件评测并等待结果）；
   - 使用 `try / finally` 保证无论成功、失败或超时都强制 `docker rm -f` 销毁容器与隔离网络，不留孤儿资源。

5. **内置最小示例开源 Agent 与自动化测试**：
   - 在 `scripts/agent-sandbox/examples/mock-agent/` 提供一个最小可运行的 Python 工具调用 Agent（模拟 1～2 轮工具调用 + LLM 请求）与样例 `samples.jsonl`；
   - 编写 Python 单元测试覆盖 `llm-proxy` 鉴权、Token 聚合、轮次/Token 熔断以及 `agent-bridge` 的每题临时目录隔离与响应格式，确保无需真实外部大模型 API 也能离线跑通单测；
   - 编写使用说明 `docs/api/agent-sandbox-local.md`（含本地启动 `hub-eval-engine` 添加 `--hub.inference.private-origins` 的精确示例）。
```

---

### Prompt E1（近期 ①）：`InferenceWorker` 滑动窗口 + 多裁判并行 + 裁判缓存与成对计费

> **涉及模块**：`hub-eval-engine`

```markdown
请在当前开发分支实施评测引擎近期性能优化 E1（`hub-eval-engine`）：

### 任务清单
1. **`InferenceWorker` 解除分页同步栅栏（滑动窗口执行）**：
   - 检查 `hub-eval-engine/src/main/java/com/hub/eval/scheduler/InferenceWorker.java` 的 `runSamples`。
   - 消除“必须等当前 128 条整页全部完成才翻下一页”的队头阻塞：改为有界并发滑动窗口（保持同时在途虚拟线程数 ≤ `run.concurrency`，且预取缓冲有界不超过 `2 * PAGE_SIZE` 防止大内存占用）；
   - 保持现有全部正确性契约不变：严格遵守 `run.budget` 预检、断点去重（`checkpoints.completed`）、定期心跳与取消感知（`run.heartbeat()`、`pool.shutdownNow()`）、周期性 `results.flush(run.lease)` 与任务终态结算逻辑。

2. **`JudgeEvaluators` 多裁判并行与成对裁判计费**：
   - 检查 `hub-eval-engine/src/main/java/com/hub/eval/evaluator/judge/JudgeEvaluators.java`。
   - `Pointwise.evaluateMetered` 与 `Pairwise.evaluate` 中，当存在多个裁判或成对正反双向调用时，改为使用 `Executors.newVirtualThreadPerTaskExecutor()` 并行发起调用并按确定顺序汇总分值与原因（避免非确定性顺序漂移）；
   - 为 `PairwiseEvaluator` 或内部成对执行补齐可选 `InferenceSampleOutcome` 计量通道，确保成对裁判产生的 Token（含重试）和 `unmeteredJudgments` 正确累加且线程安全（并发累加使用同步/原子保护）。

3. **新增 LLM 裁判内容寻址缓存**：
   - 参考 `InferenceCache.java` 的设计，在 `hub-eval-engine/src/main/java/com/hub/eval/evaluator/judge/` 新增 `JudgeCache.java`（可按配置开关启用，Redis 不可用时安全降级为直接调用而非失败）。
   - 缓存键严格按项目隔离，包含：`projectId`、模式（`pointwise`/`pairwise`）、`rubricId`、`rubricVersion`、`judgeAlias`、裁判模型/参数指纹、`sampleHash`、`predictionHash`（成对含双侧）。
   - 命中缓存时计零裁判 Token，不泄露跨项目数据。

4. **测试与验证**：
   - 补充 `InferenceWorkerTest`（构造含慢样本的跨页测试，验证无需等待整页最慢样本即可调度下一页并发，且断点、取消、预算控制全部正确）；
   - 补充 `JudgeEvaluatorsTest` 与 `JudgeCacheTest`（验证多裁判并行加速、并发计费线程安全、缓存命中/跨项目隔离/Redis 异常降级）；
   - 执行 `mvn -B -Pisolated-build verify` 并汇报结果。
```

---

### Prompt E2（近期 ②）：消除 `leaderboard` N+1、指标热点缓存、物化列与失败码细化

> **涉及模块**：`hub-eval-engine`

```markdown
请在当前开发分支实施评测引擎近期性能优化 E2（`hub-eval-engine`）：

### 任务清单
1. **消除 `ReportService#leaderboard` N+1 查询**：
   - 检查 `hub-eval-engine/src/main/java/com/hub/eval/report/ReportService.java`（约 300–310 行）和 `SutRegistryMapper.java`。
   - 在 `SutRegistryMapper` 新增按项目与 ID 集合批量查询方法（如 `findAll(String project, Collection<String> ids)`，注意空集合短路与参数化 IN 查询），替换 `leaderboard` 循环内逐条 `suts.find(project, id)`。

2. **`ObjectiveMetrics` 正则/Schema 缓存与失败码细化**：
   - 检查 `hub-eval-engine/src/main/java/com/hub/eval/evaluator/deterministic/ObjectiveMetrics.java` 与 `SuiteScoring.java`。
   - 为 `regex` 编译后的 RE2J `Pattern` 和 `json-schema` 校验通过后的 `JsonSchema` 增加有界并发缓存（固定容量上限如 512，防止恶意无限参数撑爆内存）；
   - `tokens()` 支持通过指标参数可选配置 `maxTokens`（默认保留 `2048`，允许受控上调至如 `8192`）；
   - 在 `SuiteScoring#score` 中细化指标异常的安全分类码（如区分 `METRIC_INPUT_TOO_LONG`、`METRIC_SCHEMA_INVALID`、`METRIC_CONFIG_INVALID` 与兜底 `EVALUATOR_FAILED`），保持绝不回显原始输入文本的安全红线，同步检查 `ReportQueries` 中 `evaluation_failed` 判定兼容新错误码前缀（如 `METRIC_` 或 `EVALUATOR_FAILED`）。

3. **限流器优化与 ClickHouse 物化列对齐**：
   - 检查 `InferenceRateLimiter.java`：升级为支持 `project + target` 粒度限流（保留项目总上限），避免每次请求重复调用 `trySetRate`（本地缓存已初始化键）；
   - 检查 `ReportQueries.java` 与 `scripts/database/bootstrap-clickhouse.sql`：在保持向后兼容未迁移库的前提下，让 `RANKS` 与 `BADCASES` 优先复用 `report_observation` 物化列减少运行时 `JSONExtract` 开销。

4. **测试与验证**：
   - 补齐 `ReportServiceTest`、`ObjectiveMetricsTest`、`SuiteScoringTest`、`InferenceRateLimiterTest` 的边界与异常单测；
   - 执行 `mvn -B -Pisolated-build verify` 并汇报结果。
```

---

### Prompt E3（近期 ③）：Bootstrap 95% CI、配对显著性检验、按 `tags` 分片统计与 Bradley–Terry

> **涉及模块**：`hub-core`、`hub-eval-engine`、`hub-web`、`docs/api/openapi.json`

```markdown
请在当前开发分支实施评测可信统计升级 E3（`hub-core`、`hub-eval-engine`、`hub-web`）：

### 任务清单
1. **升级 `ReportService` 置信区间为小样本 Percentile Bootstrap**：
   - 检查 `hub-eval-engine/src/main/java/com/hub/eval/report/ReportService.java` 与 `ReportQueries.java`。
   - 在 `hub-eval-engine` 新增无状态确定性统计工具（如 `StatisticalTests`）：
     - 样本量 `2 <= n <= 5000` 时采用固定种子（如按 `taskId + metric` 派生确定性种子）的 1,000 次重采样 Percentile Bootstrap 计算 95% CI（严格落在观测区间内，消除正态近似截断失真）；
     - `n > 5000` 保留既有正态近似；`n < 2` 返回空区间。

2. **在 `RegressionDiffVO` 增加配对显著性检验**：
   - 在 `hub-core` 的 `RegressionDiffVO` 补充向后兼容的可选统计字段：`pValue`（`Double`）、`statisticallySignificant`（`Boolean`）、`testMethod`（`String`，如 `MCNEMAR` / `PAIRED_BOOTSTRAP` / `INSUFFICIENT_SAMPLES`）。
   - 在 `ReportService#compare` 对配对样本计算显著性：二值指标（所有观测为 `0` 或 `1`）采用 McNemar 精确/连续性校正检验，连续指标采用固定种子配对 Bootstrap 差值双侧检验（1,000 次重采样，默认显著性水平 `alpha = 0.05`）。

3. **按样本 `tags` 分片统计（Slice Breakdown）与可配置难例阈值**：
   - 扩展报告查询支持可选按样本 `tags` 返回分片聚合指标（每个 tag 维度的样本数、各指标均分与 95% CI），并在 `badcases` / `clusters` 接口支持可选参数 `threshold`（`(0, 1]`，默认保持 `0.6`）。
   - 在 `ArenaService` 补充基于已封箱配对投票的 Bradley–Terry 评分与 Bootstrap 95% CI 排行投影。

4. **契约、前端展示与验证**：
   - 同步更新 `docs/api/openapi.json` 与 `hub-web` 报告/对比/盲测页面展示（展示 Bootstrap 区间、显著性徽章 `pValue` 与按 `tags` 分片表格）；
   - 编写确定性统计单测（固定种子验证 Bootstrap CI、已知差异集验证 `pValue < 0.05`、无差异集验证不误报显著、分片汇总准确）；
   - 分别执行 `mvn -B -Pisolated-build verify` 与 `hub-web` 的 `npm run format:check`、`npm run check`。
```

---

### Prompt E4（中期 ④）：版本化 `TaskTemplate` 冻结快照与泛化 `grounded-citation`

> **涉及模块**：`hub-core`、`hub-clients`、`hub-control-plane`、`hub-eval-engine`、`hub-web`、`docs/api/openapi.json`

```markdown
请在当前开发分支实施平台通用化核心能力 E4（替代硬编码 Benchmark 与单一业务评判器）：

### 任务清单
1. **`hub-core` 契约定义**：
   - 新增不可变 `TaskTemplateSnapshot` 与请求/视图模型 `TaskTemplateRequest`、`TaskTemplateVO` 及提取器枚举（`REGEX`、`JSON_PATH`、`CODE_FENCE`、`LIST_ID`、`PASSTHROUGH`）。
   - 强制安全约束：模板渲染仅允许白名单变量占位符（禁止 SpEL/任意表达式），`REGEX` 仅用 RE2J 线性正则且限制模式与文本长度；声明 `privateFields`（推理投影前必须剥离）及 `source`/`license`/`checksum` 元数据。

2. **`hub-control-plane` 版本库与 API**：
   - 新增 Flyway 迁移脚本 `V17__task_templates.sql` 建表 `task_templates`（按 `project_id + template_id + version` 唯一，发布后不可修改）；
   - 新增 `/api/v1/projects/{projectId}/task-templates` 列表、创建、发布与只读查询接口（含 `ProjectAccessService` RBAC 校验与审计日志），并在 `hub-clients` 暴露受控内部只读快照查询接口。

3. **`hub-eval-engine` 模板执行与评判器泛化**：
   - 改造 `BenchmarkSamples.java` 与 `SuiteScoring.java`：将现有 `native`、`mmlu`、`ceval`、`gsm8k`、`humaneval`、`retrieval` 迁移为内置只读 `TaskTemplate`（版本 `1.0.0`），100% 兼容存量 `config.benchmark`；
   - 扩展 `EvalSuiteRequest` 支持可选 `taskTemplateId` + `taskTemplateVersion`，在 `EvaluationService#createSuite` 读取并冻结完整模板快照（`hub-eval-engine` 新增 Flyway 迁移 `V10__suite_task_template_snapshot.sql`）；
   - 将 `StellarCitationEvaluator.java` 核心核验逻辑抽离为通用参数化评判器 `hub.metric.grounded-citation`（来源类型、来源 ID 字段名、引用编号正则、片段字段名、拒答状态字段与模板列表全部 JSON Schema 配置化）；为 `hub.metric.stellar-citation` 保留向后兼容的薄包装别名。

4. **前端与验证**：
   - 在 `hub-web` 套件创建页支持选择内置/项目自定义 `TaskTemplate` 并预览单条样本渲染与私有字段剥离效果；
   - 同步 `docs/api/openapi.json`；补齐 JUnit 5（非法正则、私有字段防泄漏、两套不同字段结构的 `grounded-citation` 跨项目复用、老套件向后兼容）与前端单测；
   - 运行 `mvn -B -Pisolated-build verify` 与 `hub-web` 的 `npm run format:check && npm run check`。
```

---

### Prompt E5（中期 ⑤）：`SutCapability` 能力协商与 `Re-evaluate`（仅重评分）

> **涉及模块**：`hub-core`、`hub-eval-engine`、`hub-web`、`docs/api/openapi.json`

```markdown
请在当前开发分支实施能力协商与增量重评 E5：

### 任务清单
1. **SUT 能力契约与前置拦截**：
   - 在 `hub-core` 定义 `SutCapability` 枚举（`GENERATE`、`STREAM`、`LOGPROB`、`TOOL_CALL`、`STRUCTURED`、`MULTIMODAL`），并在 `PluginDescriptor` 中补充可选能力集合字段（保持旧反序列化兼容）。
   - 为 5 个内置 `SutAdapter` 补全准确的能力声明（如 `openai-compatible` 声明 `GENERATE`/`STREAM`，`agent-trace` 声明 `GENERATE`/`TOOL_CALL`）；
   - 在 `EvaluationService#createSuite` 与 `submit` 前置校验模板/指标所需能力 ⊆ SUT 声明能力，不满足时返回明确领域错误码，禁止静默降级；将请求能力模式纳入 `InferenceCache` 缓存键指纹。

2. **实现 `Re-evaluate`（基于历史预测仅重跑指标）**：
   - 在 `hub-eval-engine` 新增项目接口 `POST /api/v1/projects/{projectId}/evaluations/{evalId}/re-evaluate`（需 `EVAL_WRITE` 权限与 `Idempotency-Key`）：
     - 输入：新的评判器绑定列表（及各自参数）或目标新套件（须绑定相同不可变 `datasetVersionId`）；
     - 校验原评测目标子任务已完成且预测快照可读；
     - 仅加载原持久化预测结果与冻结样本，用虚拟线程并行执行新绑定的 `PointwiseEvaluator` 并将结果以独立新评测任务 ID 写入分析表（`cacheHit = true` / 推理 Token 计 `0`，仅计量新裁判 Token），不重新发起任何 SUT 网络请求；
     - 保留原评测结果不可变，新重评任务可正常查看报告、基线对比与过门禁（注意性能模式工程指标门禁仍只认原始真实调用观测）。

3. **契约、前端与验证**：
   - 同步 `docs/api/openapi.json` 并在 `hub-web` 评测详情页提供「基于当前预测重评指标」入口；
   - 补齐 JUnit 5 用例（能力不匹配拒单、缓存键隔离、Re-evaluate 零 SUT 调用验证、跨项目权限隔离、裁判重新计费）；
   - 运行 `mvn -B -Pisolated-build verify` 与 `hub-web` 的 `npm run format:check && npm run check`。
```

---

### Prompt E6（中期 ⑥）：多期趋势 API/看板与门禁动态基线、抗噪判定

> **涉及模块**：`hub-core`、`hub-eval-engine`、`hub-sdk`、`hub-web`、`docs/api/openapi.json`

```markdown
请在当前开发分支实施持续回归趋势与门禁智能化 E6：

### 任务清单
1. **套件多期趋势聚合 API**：
   - 在 `hub-eval-engine` 新增只读端点 `GET /api/v1/projects/{projectId}/suites/{suiteId}/trends`（`PROJECT_READ` 权限），支持按 `sutId`（可选）、`windowDays`（`1..365`，默认 `30`）、`performanceOnly`、`samplingPercent` 过滤；
   - 从 ClickHouse 聚合同一套件历次已完成评测的核心指标均值/95% CI、P95 延迟、每样本成本与关联门禁判定结果，按时间升序返回。

2. **门禁动态基线与统计抗噪判定**：
   - 扩展 `GateConfigurationRequest` / `GateConfigurationVO` 支持 `baselineMode`（`STATIC_TASK` 默认兼容老策略、`LAST_PASSED_RELEASE` 自动解析同一套件最近一次状态为 `PASS` 的全量发布评测）以及规则级可选 `requireStatisticalSignificance`（布尔值，默认 `false`）与 `sliceTag`（可选分片红线标签）；
   - 在 `GateService#baseline` 与 `GateDecision` 实现动态基线解析与抗噪判定：当规则开启显著性校验且发生数值退化但 `pValue >= 0.05` 时降级为 `WARN` 而非直接 `FAIL`，审计记录完整冻结当时解析出的实际 `baselineTaskId` 与 `pValue`，保证审计不可篡改且可复盘。
   - 在 `hub-sdk/hub-cli` 补充标准命令 `eval trends` 与 `eval watch` 包装，逐步替代逐项目复制 `scripts/regression/*`。

3. **前端与验证**：
   - 同步 `docs/api/openapi.json`，在 `hub-web` 套件详情与报告页增加 ECharts 多期趋势折线图（标出门禁阻断点）及门禁策略页的动态基线/抗噪开关；
   - 补齐 JUnit 5（静态/动态基线解析、无历史放行基线时的缺失策略、抗噪 `WARN` vs `FAIL` 边界、趋势聚合查询）与前端检查；
   - 运行 `mvn -B -Pisolated-build verify` 与 `hub-web` 的 `npm run format:check && npm run check`。
```

---

### Prompt A3 / E7（按需高阶）：推理模型扩展、`repeatN` 稳定性采样与沙箱产品化

> **触发条件**：当完成自用 MVP 并需要评测 Reasoning 模型、`temperature > 0` 稳定性，或将开源 Agent 沙箱升级为多人控制台能力时再执行。

```markdown
请在当前开发分支按需实施高阶评测能力 A3 / E7（可按子项拆分单独执行）：

### 子项 1：推理模型协议扩展与 `repeatN` 稳定性采样（`hub-core` + `hub-eval-engine`）
1. 扩展 `OpenAiCompatibleSutAdapter`：
   - 解析流式与非流式响应中的 `tool_calls` 与推理模型 `reasoning_content`（受控长度截断，写入结构化输出/轨迹并区分统计思考 Token 与回复 Token）；
   - 支持白名单参数 `responseFormat`（如 `json_object` / `json_schema`）。
2. 在 `EvalRunRequest` 新增可选 `repeatN`（整数 `1..10`，默认 `1`）：
   - `repeatN > 1` 时为每个样本执行 `N` 次独立采样（独立缓存分槽），汇总每题均值、方差、`pass@k` 与 `pass^k`（连续全对率），用于评测非确定性 Agent 与模型的生产稳定性。

### 子项 2：开源 Agent 沙箱服务化（独立模块 `hub-sandbox-runner`，严禁在 `hub-eval-engine` 挂 `docker.sock`）
1. 将 `scripts/agent-sandbox/` 验证过的构建、隔离网段、受控 `llm-proxy` 与容器生命周期封装为独立部署的轻量服务，仅接受受签名内部任务指令；
2. 底层支持通过配置切换 Docker 默认运行时与 `gVisor (runsc)`；补充工具 Mock 桩与样本级文件系统重置；
3. 在 `hub-web` 新增「GitHub 源码沙箱评测」向导页与脱敏构建/运行日志查看。

### 验证
- 补齐各子项 JUnit 5 单元测试与安全边界测试（验证沙箱不可用不回退宿主机、密钥不进入容器、思考内容不突破内存上界），执行 `mvn -B -Pisolated-build verify` 与 `hub-web` 的 `npm run format:check && npm run check`。
```
