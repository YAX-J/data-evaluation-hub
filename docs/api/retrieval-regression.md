# 检索评测、定时回归与业务接入

从仓库根目录运行以下命令。脚本使用 Node.js 24 内置的 `node:sqlite`，首次启动时可能显示实验性功能提示。回放和测试都可以离线运行。提交真实任务需要已部署本次变更的 Hub、分析查询服务、项目权限及可访问的两个 SUT。

## S9 检索评测

每个样本占一行，`reference` 的键为文档 ID，值为 0～32 的有限相关度，至少一个正例。请求深度 `topK` 是 1～1000 的整数，必须覆盖各指标的 `k`，指标省略 `k` 时取 10。将样本发布为 EVAL 版本，再用 `config.benchmark = "retrieval"` 建套件。

```json
{"id":"blog-01","prompt":"索引","topK":5,"reference":{"12":2,"9":1}}
```

- [检索模板](../../hub-eval-engine/src/main/java/com/hub/eval/evaluator/benchmark/BenchmarkSamples.java) 只向被测对象传递 `prompt` 和 `topK`。金标及其他备注留在评判侧。检索数据必须使用检索套件发起评测，单独的原始推理不经过此模板。
- 返回有序 ID 数组，例如 `{"retrievedPosts":[9,12]}`，适配器选取 `$.retrievedPosts`。整数与等值字符串统一为字符串，按首次出现的文档去重再截断，原始顺序保留在预测里。空榜得 0 分，缺失、非法榜单或缺少正例均不可计分。问答的 `citations` 不提供完整排名。
- `hub.metric.recall-at-k` 计算前 K 名命中的正例占全部正例的比例。`hub.metric.mrr-at-k` 的单题分为首个命中名次的倒数，未命中为 0。`hub.metric.ndcg-at-k` 用实际折损增益除以理想排序的折损增益。模板显式指定 `gain: "linear"` 对齐星笺的相关度，默认仍为 `exponential`。按题等权取均值。
- 题集、语料或评分配置变化时重建套件和基线。无正例题进入独立的[拒答与语义复核统计](stellar-qa-s8-quality-20261215.md)。

**星笺离线回放**使用本机相邻检出的公开测试夹具。只读取黄金集和同一份策略结果，核对两侧题号、问题、正例与排名。下面两条命令分别用于完整正例转换和双策略归档回放，输出目录分开，防止混用。

```powershell
$fixtures = '../stellar-ink/stellar-ink-ai/tests/fixtures'
node scripts/regression/run.mjs stellar "$fixtures/eval/golden_v1.json" target/golden 10
node scripts/regression/replay.mjs stellar "$fixtures/eval/golden_v1.json" "$fixtures/eval_run_response.json" target/stellar-replay sparse hybrid
```

第一条生成 `target/golden/retrieval.jsonl`。本机黄金集有 20 题带正例，10 题无正例。第二条在新目录生成匹配归档的 4 题 `retrieval.jsonl` 和 `stellar.local.json`，监听 `127.0.0.1:55905` 的 `/baseline` 与 `/candidate`。保留该终端，另开终端按 S11 绑定。回放命令要求输出文件不存在，再次启动请使用新目录。回放的 HTTP 耗时只反映本地读档。

[JUnit 回放](../../hub-eval-engine/src/test/java/com/hub/eval/evaluator/RetrievalScoringTest.java) 使用[无正文排名夹具](../../hub-eval-engine/src/test/resources/stellar/retrieval.jsonl)，按星笺原报告的截断值逐项对账。归档使用 FakeProvider，以下数值仅验证评分口径。通用模板默认三项统一取 K=5，回放命令生成的模板额外配置 `"cutoffs":{"hub.metric.mrr-at-k":10}`，使 MRR 覆盖归档完整深度。

| 策略 | Recall@5 | nDCG@5 | MRR@10 |
| --- | ---: | ---: | ---: |
| sparse | 1.0000 | 0.9119 | 0.8750 |
| dense | 0.2083 | 0.1093 | 0.1333 |
| hybrid | 0.4583 | 0.3514 | 0.5500 |
| hybrid+rerank | 0.2083 | 0.1093 | 0.1333 |
| sparse+floor | 0.9167 | 0.8775 | 0.8750 |

## S10 定时回归

已有同项目单版本基线时，直接准备以下本地计划即可，亦可使用 S11 生成的计划。示例监控 S8 问答结构分，`limits` 的键必须已绑定在套件中。使用归一化且越高越好的指标。通过环境变量 `HUB_USERNAME`、`HUB_PASSWORD` 提供具备读取项目和提交评测权限的固定账号。登录仅允许本机 HTTP Hub。

```json
{
  "hub": "http://127.0.0.1:8080",
  "projectId": "PROJECT_ID",
  "suiteId": "SUITE_ID",
  "baselineTaskId": "BASELINE_TASK_ID",
  "baselineSutId": "BASELINE_SUT_ID",
  "candidateSutId": "CANDIDATE_SUT_ID",
  "intervalMinutes": 1440,
  "tokenBudget": 100000,
  "limits": {"hub.metric.json-schema": 0.02}
}
```

```powershell
$plan = 'target/regression/plan.local.json'
node scripts/regression/run.mjs once $plan
node scripts/regression/run.mjs trend $plan
node scripts/regression/run.mjs history $plan
node scripts/regression/run.mjs watch $plan
```

- `once` 执行当前周期并等待，退出码 0 通过、1 退化、2 未完成或执行异常。`watch` 前台常驻，启动即检查当前周期，按 Unix 时间整周期对齐，1440 分钟对应每天 UTC 零时。按 Ctrl+C 停止本地监听，已提交的 Hub 任务继续。使用同一个账号、计划文件和状态目录重启，优先续查未完成任务，停机期间不批量补跑。暂停任务需要在 Hub 处理后恢复。
- 每周期使用稳定幂等键，候选全量实调并关闭推理缓存。每 5 秒续查，等待超过 15 分钟保留任务，常驻模式遇错 60 秒后重试。候选与基线都必须单 SUT、成功且覆盖整个发布版本。比较接口按题号和指纹配对，每页 50 题。漏配、缺分、重复、汇总不符时保留任务待核查，不写入可用分数。
- 任一指标的均值下降**超过**对应绝对容忍量时触发退化，等于边界通过。0.02 表示归一化分下降 0.02。失败与取消单列，无均值。通知写入标准错误，可通过 `HUB_REGRESSION_WEBHOOK` 显式启用 HTTPS POST，禁止重定向。每个异常周期一条事件，接收端按 `Idempotency-Key` 即 `eventId` 去重。HTTPS 投递失败时保留事件及地址指纹，需使用原计划和原通知地址重试。地址缺失或变化时保留待发状态。本机不保存地址明文。这是开发回归告警，不改变发布门禁。
- `history` 输出 JSON，`trend` 输出 Markdown 表格。两者只读本机归档，不查线上历史。默认状态文件为 `target/regression/history.sqlite`，按 Hub、项目、套件和固定基线隔离。保存任务标识、周期、分数汇总、阈值及投递状态，不保存预测正文、题号或登录凭证。长期运行请将计划后的目录参数统一指定为受限持久目录，避免清理构建产物时丢失历史。每个计划运行一个监听进程。

## S11 通用接入

[通用模板](../../scripts/regression/template.json) 可接收有序标识数组。[myblog 示例](../../scripts/regression/myblog.json) 对应第二个业务项目的 `POST /post/search`，请求使用 `keyword` 和 `size`，默认第一页。响应从 `$.data.list` 逐项提取 `postId`。可选的 `responseIdField` 仅接受单层字段名，必须配置 `responsePath`，不能与 `usageMapping` 合用。任何结果缺少标识都会使本次调用失败。缓存及报告只保留 ID，不保存作者和摘要。

1. 本机受控演练可运行 `node scripts/regression/replay.mjs myblog`，两个端点监听 55903、55904。使用[四道合成题](../../scripts/regression/myblog.jsonl)验证排名调换、空榜、重复文档和首位改善。真实接入时换成对应语料的已审核题集、部署地址和可追溯构建号，不复用演练标签。
2. 评测引擎只为实际使用的回环端点设置精确的 `hub.inference.private-origins`，例如 `http://127.0.0.1:55903`。带凭证的真实端点使用 HTTPS、原点绑定与项目 `credentialRef`，禁止在配置中写入秘密。
3. 在独立项目导入 JSONL 为 EVAL，完成防泄漏扫描、隐私审核与发布。复制模板为本地 `*.local.json`，填入 `projectId`、`datasetId`、`datasetVersionId`、发布版本的 `contentHash`、语料修订和两个构建。不得自动签署业务数据审核。
4. 使用 `node scripts/regression/run.mjs bind target/myblog.local.json`。脚本校验发布指纹，按冻结配置查找或创建套件，登记两版 SUT 并提交全量基线，打印生成的计划路径。要求项目内的套件、SUT 和评测写权限。基线成功后将 S10 的 `$plan` 改为该路径。首次准备由单进程执行，后续可复用同套件，显式传入 `suiteId` 时会核对整个套件配置。

## 验证范围

2026-12-16 在仓库根执行 `mvn verify -Pisolated-build`，补充本机中文字体、[S1 与 S4 归档参数](stellar-sut-local.md)后 537 项通过，无跳过。`node --test scripts/tests/*.test.mjs` 通过 41 项，包含 [12 项回归测试](../../scripts/tests/Regression.test.mjs)。Python 开发集测试 5 项通过。真实 Hub、星笺在线检索、myblog 两版 Post 服务及本机 HTTPS 告警的验收见[六个任务与 164 次实调记录](retrieval-live-20261216.md)。
