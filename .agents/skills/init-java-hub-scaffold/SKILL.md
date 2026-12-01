---
name: init-java-hub-scaffold
description: >-
  Use this skill when initializing or extending the multi-module Java 21 + Spring Boot 3.x
  Maven scaffold, module dependencies, or local Docker Compose infrastructure for data-evaluation-hub.
---

# 初始化 Java 多模块工程骨架（init-java-hub-scaffold）

本指南用于将 `data-evaluation-hub` 从文档规划阶段初始化为标准的 Java 21 + Spring Boot 3.x 多模块 Maven 工程，并配备本地基础设施开发环境。

## 1. 模块划分与依赖拓扑

创建根 `pom.xml`（`packaging = pom`）及以下 5 个子模块：

```text
data-evaluation-hub/
├── pom.xml                  # 父 POM：统一管理 Java 21、Spring Boot BOM、Spring AI BOM 与插件版本
├── hub-core/                # 零重依赖核心契约：DataContract、EvalSample、SutAdapter、SPI 接口
├── hub-control-plane/       # Spring Boot 3 Web/API 控制面、PostgreSQL/Flyway、RBAC、血缘与版本服务
├── hub-pipeline/            # 数据清洗/去重/PII脱敏/合成算子引擎（Spark/Flink/Temporal Worker）
├── hub-eval-engine/         # 评测调度、Spring AI 裁判、ClickHouse 明细写入与质量门禁判定
├── hub-sdk/                 # 对外发布的 Maven Starter SDK 与 Picocli 命令行工具
└── docker/
    └── docker-compose.yml   # 本地开发中间件（PG 16、ClickHouse、MinIO、Redis、Kafka）
```

### 强制依赖规则

1. `hub-core` **禁止**依赖 `hub-control-plane`、`hub-pipeline`、`hub-eval-engine` 或 Spring Web/JPA 等重框架，仅允许 `jakarta.validation-api`、`jackson-annotations` 与 SLF4J API。
2. 所有子模块只允许单向依赖 `hub-core`；`hub-pipeline` 与 `hub-eval-engine` 之间禁止互相直接引用。
3. 根 `pom.xml` 统一锁定：
   - `java.version`: `21`
   - `spring-boot-dependencies` BOM（3.3.x / 3.4.x）
   - `spring-ai-bom`
   - `maven-compiler-plugin` 开启 `-parameters` 与 `--enable-preview`（如无需预览特性则保持标准 Java 21）

## 2. 核心契约先行（`hub-core`）

在编写任何控制器或引擎代码前，先在 `hub-core` 定义不可变 Java `record` 与 SPI 接口：

- `com.hub.core.contract.DataSample`：`sampleId`、`modality`、`split`（`TRAIN` / `EVAL` / `GOLD`）、`sourceLineage`、`tags`、`payload`（`Map<String, Object>`）
- `com.hub.core.contract.DatasetVersion`：`datasetId`、`version`、`contentHash`、`storageUri`、`schemaJson`、`parentVersionIds`
- `com.hub.core.sut.SutAdapter`：`PredictionResult predict(DataSample sample, SutConfig config)`
- `com.hub.core.pipeline.DataOperator`：数据清洗/合成算子 SPI
- `com.hub.core.eval.Evaluator`：评测指标/裁判 SPI

## 3. 本地开发环境配置（`docker/docker-compose.yml`）

在 `docker/docker-compose.yml` 中提供一键启动的轻量基础设施：

- `postgres:16`（控制面元数据 + Flyway 迁移）
- `clickhouse/clickhouse-server`（样本级评测明细 `eval_sample_results`）
- `minio/minio`（数据集 Parquet 分片与多模态文件存储，自动初始化默认 Bucket）
- `redis:7`（推理结果缓存与分布式限流）
- `apache/kafka`（或 Redpanda 单节点，用于异步评测/门禁事件）

同时在 `hub-control-plane/src/main/resources/application-local.yml` 配置虚拟线程开启：

```yaml
spring:
  threads:
    virtual:
      enabled: true
```

## 4. 验证步骤

完成骨架搭建或依赖调整后，必须依次执行以下验证：

1. 检查模块依赖树无循环依赖且版本无冲突：
   `mvn dependency:tree -Dverbose`
2. 执行全模块编译与单元测试：
   `mvn clean test`
3. 若包含 Flyway / Testcontainers 集成测试，在 Docker 可用环境中执行：
   `mvn verify`
4. 确认 `hub-control-plane` 启动后可正常访问 `/actuator/health` 与 `/v3/api-docs`。
