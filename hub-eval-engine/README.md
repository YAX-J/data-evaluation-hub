# hub-eval-engine

多维度自动化评测引擎、被测对象适配器实现、结果归因分析与 CI/CD 质量门禁模块。

## 包职责规划

- `com.hub.eval.scheduler`：基于 Java 21 虚拟线程的高并发评测调度、内容寻址推理缓存与分层抽样预检
- `com.hub.eval.sut`：内置 `SutAdapter` 标准实现（OpenAI 兼容、HTTP/gRPC 通用接口、RAG/Agent 轨迹适配器）
- `com.hub.eval.evaluator.deterministic`：EM、F1、BLEU/ROUGE、JSON Schema 校验等确定性客观指标
- `com.hub.eval.evaluator.benchmark`：标准公开与组织级 Benchmark 基准集加载与运行器
- `com.hub.eval.evaluator.judge`：基于 Spring AI / LangChain4j 的 LLM-as-a-Judge 裁判、位置交换消偏与投票校准
- `com.hub.eval.evaluator.sandbox`：Docker / GraalVM 隔离沙箱代码评测（`pass@k`、SQL 执行校验）
- `com.hub.eval.evaluator.arena`：Pairwise 人工盲测任务分发与 Kappa 一致性统计
- `com.hub.eval.report`：版本 Regression Diff、Badcase 聚类归因与跨项目动态排行榜
- `com.hub.eval.gate`：CI/CD 质量门禁（绝对阈值、基线退化容忍、安全红线一票否决）判定引擎
- `com.hub.eval.analytics`：ClickHouse 亿级样本评测明细写入与聚合查询
- `resources/prompts`：版本化裁判 Prompt 与评分 Rubric 模板目录

## 独立微服务运行

本模块现在是独立 Spring Cloud 应用，入口为 `HubEvalEngineApplication`，默认端口 `8083`，依赖 core 与 clients，不依赖其他服务实现。构建后执行 `java -jar hub-eval-engine/target/hub-eval-engine-0.1.0-SNAPSHOT.jar`。

默认 local profile 直连，nacos profile 启用服务发现和必需配置导入；提供 `/actuator/health` 和 `/v3/api-docs`。业务 API、权限、数据库及异步任务仍按功能计划开发，现有业务规则实现继续保留。完整说明见 [微服务架构方案](../docs/architecture/微服务架构方案.md)。

## 已有中间件接入

启用 middleware profile 后使用本服务独立的 PostgreSQL 数据源和 Flyway 迁移，并装配 Redis、Kafka 与对象存储；评测服务额外连接 ClickHouse。未启用时保留独立调试能力。地址及凭证使用本机私有配置或受控配置中心，真实初始化和测试步骤见 [中间件与数据库接入](../docs/architecture/中间件与数据库接入.md)。
