# S9～S11 本机真实环境验收

2026-12-16，两个独立项目、两个 EVAL 发布版本、两个套件、六个成功任务。通过本机 Hub 网关登录，使用控制面调度、PostgreSQL、Redis、Kafka、MinIO、ClickHouse 和本次打包的评测引擎。所有结果均来自项目 API。题集经过防泄漏扫描，Codex 逐题核对后按固定输入摘要记录本机测试审核。评测均为全量性能模式。

**验收通过**。164 次业务实调，推理缓存命中 0 次。重导后逐题按有序文档 ID、冻结标注及线性增益独立复算，492 个分值全部一致。以 myblog 项目路径读取星笺套件及导出星笺任务明细，两次均为 HTTP 404。构建与逐任务摘要见[验收清单](../../scripts/regression/acceptance-20261216.json)。

| 项目和策略 | 任务数 × 题数 | Recall@5 | MRR@5 | nDCG@5 |
| --- | ---: | ---: | ---: | ---: |
| 星笺 BM25 稀疏检索 | 2 × 35 | 1.0000 | 0.9857 | 0.9895 |
| 星笺 BM25 与向量混合检索 | 2 × 35 | 1.0000 | 1.0000 | 1.0000 |
| myblog 历史 Post 服务 | 1 × 12 | 0.8889 | 0.9583 | 0.8869 |
| myblog 当前 Post 服务 | 1 × 12 | 0.8889 | 0.9583 | 0.8869 |

## S9 在线检索

- 星笺 `81ec305`，通过[本机检索入口](../../scripts/regression/stellar_live.py)直接调用业务仓库的 `RetrievalPipeline`。两个策略共享实时公开语料、分块与候选池大小 30。混合检索使用 Ollama 的 `qwen3-embedding:0.6b`，1024 维，内存余弦召回，未开启重排。模型摘要 `ac6da0dfba84a81fdbfbaf330198c33cd77c4cdfc53e8bc50eb581914a15621d`。
- 通过星笺 MySQL 投影视图和内容服务重新验证 [S7 冻结语料](../../scripts/stellar-dev/dev-v1.lock.json)。筛选出 29 篇公开文章，切为 39 个片段。每次取用前后复查公开版本。验收进程记录 70 次稀疏和 70 次混合调用。嵌入请求为建索引 1 次、在线问题 70 次。含额外 `reference` 的请求返回 HTTP 422。
- 从独立开发集 50 题中选取 35 道有明确正例的题，每个来源相关度为 1。15 道应拒题不参与排名。输入 JSONL 的 SHA-256 为 `42067212ef664e95b88370513c0c9e143ca20ccf67955d6e86c3230f5f4af338`。题集保留部分明确给出标题的问题，且仅标注指定正例，因此均值不能外推为真实用户搜索质量或答案正确率。
- 唯一分数变化发生在 `dev1-semantic-01`，问题询问作者偏好个人博客的原因。正例文章 1 在稀疏结果 `[8,1,9,24,28]` 中排第 2，在混合结果 `[1,8,9,6,24]` 中排第 1。两侧均命中，MRR 从 0.5 升至 1，nDCG 从约 0.6309 升至 1。两次同策略运行的逐题排名和分值摘要各自一致。

## S10 定时回归与退化通知

| 北京时间或用途 | 任务 ID | 结果 |
| --- | --- | --- |
| 稀疏基线 | `11a86396-fcd6-497f-97f4-2643ba3454f3` | 35/35 |
| 12:40 周期，混合候选 | `d1ffd3b2-680b-449b-9533-46ec1b7f04af` | 35/35，PASS |
| 12:41 周期，混合候选 | `35c8e898-4dad-4891-a6ca-561b905f6028` | 35/35，PASS |
| 反向验收，稀疏候选 | `08d606b0-92f7-40f3-9d95-1e2eed0efdb3` | 35/35，REGRESSION |

实际运行 `watch` 两个相邻的一分钟窗口，两次均全量实调，趋势包含两个独立点，未发出退化通知。随后用第二轮混合任务作为独立基线，反向实调稀疏检索。验收阈值为零，MRR 下降 0.014286，nDCG 下降 0.010545，Recall 持平。此操作验证退化检测，不能解读为正向版本退化。

HTTPS 接收端只监听本机，使用独立证书，未向外部发送消息。首次受控返回 503，命令退出 2。重启同周期命令后用相同任务及事件键重投，返回 204，命令退出 1。第三次执行仍返回退化退出码 1，没有再提交任务或投递消息。事件 ID 为 `75337cf8c4419e2b0f0f7cfe58f5fa17e17b16ba52ee1dc2eb03557b33b66b6e`。验收完成后停止监听，没有安装长期任务。

## S11 第二个业务项目

myblog 的 `Post` 和 `Common` 分别从 `65e559f` 和 `654a7eb` 加本机工作区快照在独立目录构建。清单中的构建摘要取 Post、Common 两个 JAR 顺序拼接的 SHA-256。两个 Post 服务均通过真实 `POST /post/search` 访问本机 MySQL，连接池只读并分别使用独立 Redis 分区。目录中 20 篇已发布文章的 ID、标题、摘要和发布状态一致。未启动用户服务，文章搜索沿用业务代码的可选用户名补全失败降级。验收只检查文档排序，导出预测只有 `value` 标识数组。

[12 题技术检索集](../../scripts/regression/myblog-search-v1.jsonl)依据公开标题标注相关性，不含作者、正文或账号信息。历史任务 `6a3d4a78-c168-45f1-be1a-cd0e6be139ff`，候选任务 `97e37080-8a9d-4356-ac52-97ec53b43519`。两版搜索 SQL 都按文章创建时间倒序，12 题排名完全一致。同周期复跑复用原任务。已发现以下四道题的共同问题。

| 题号 | 检索词 | 实际观察 |
| --- | --- | --- |
| post-01 | Spring Boot | 命中 24，未命中使用连写 SpringBoot 的 25 |
| post-04 | 前端开发 | 命中 22，未命中相关的 Vue 3 文章 21 |
| post-05 | Spring框架 | 三个标注来源命中两个，缺少 25 |
| post-07 | 性能优化 | 正例 21 排在 25 后面 |

两版在本题集上没有可测的排名差异。检索词及关联文档由本次开发验收选定，尚无业务专家独立标注。

## 复核与重跑

只读复核需要保留对应项目的本机 Hub 和 S7 开发集输出。使用项目可读账号的环境变量 `HUB_USERNAME`、`HUB_PASSWORD`。以下命令核对冻结文件、发布指纹、全量实调、逐条排名和分值摘要，不新建任务。

```powershell
node scripts/regression/verify.mjs audit target/accept-s9/dev
node scripts/regression/run.mjs trend target/accept-s9/stellar.plan.json target/accept-s9
node scripts/regression/run.mjs trend target/accept-s9/reverse.plan.json target/accept-s9
node scripts/regression/run.mjs trend target/accept-s9/blog.plan.json target/accept-s9
```

新环境重新准备星笺检索时，先按[星笺运行指南](stellar-sut-local.md)准备本机服务、配置清单及模型，确保内容服务为 8102、Ollama 为 18201。以下示例使用独立输出目录，最后一条命令前台启动检索服务。

```powershell
./scripts/Invoke-StellarDev.ps1 -Action Prepare -Directory target/retrieval-dev
node scripts/regression/verify.mjs prepare target/retrieval-dev
./scripts/Start-StellarRetrieval.ps1
```

将生成的 `retrieval.jsonl` 按[通用接入步骤](retrieval-regression.md#s11-通用接入)导入新项目。两个端点是 `http://127.0.0.1:55906/sparse` 与 `http://127.0.0.1:55906/hybrid`，请求和响应映射与通用模板相同。实际构建、模型或语料有变化时使用新版本。myblog 按真实部署修改模板端点、语料和构建标识，使用本页 12 题，不能混用四题受控样例。验收清单只用于核对原任务。

本次运行目录位于 `target/accept-s9`，包含本机归档和临时构建，清理构建目录会删除这些文件。复核脚本和不含原始回答的清单随源码保存。
