# MyBatis-Plus 持久层迁移

本次仅替换控制面的数据库访问技术，保留现有 HTTP 契约、项目授权、任务状态机、分区隔离、审批与不可变快照规则。D3 的工作区改动全部保留；V1–V6 迁移脚本以迁移前 SHA-256 校验，不做修改。

## 依赖与启动边界

根 POM 统一管理 `mybatis-plus-spring-boot3-starter` 和 `mybatis-plus-jsqlparser` 3.5.16，控制面和 D4 加工服务显式引入；eval-engine 可按需复用统一版本。core、clients、SDK 不引入 ORM。保留 Spring JDBC 和 Spring Session JDBC；会话表仍由 Spring Session 使用原有数据源访问。

依赖选择参考 [官方安装说明](https://baomidou.com/getting-started/install/) 与 [Maven Central 3.5.16 制品](https://central.sonatype.com/artifact/com.baomidou/mybatis-plus-spring-boot3-starter/3.5.16)。只使用 Boot 3 专用 Starter，分页模块与 Starter 版本一致。

`MybatisPlusConfiguration` 仅在 middleware profile 装配，包含 MapperScan 和 PostgreSQL 分页插件。`!middleware` 排除 MP 自动配置；启动类不增加 MapperScan。SQL 参数日志关闭，凭证实体的密文列同时排除默认查询和 toString。

## 持久层边界

- ORM 实体、只用于 SQL 的聚合投影在 `hub-control-plane/entity/<业务>`；Java 枚举通过 String 名称转换，不修改 core 枚举。
- Mapper 接口只声明数据库操作并继承 BaseMapper，XML 放在 `resources/mapper/<业务>`。禁用 BaseMapper 自动生成的无项目 CRUD，误用在发送 SQL 前失败，实际业务仅调用显式 XML 方法。
- 转换器位于 `converter/<业务>`，由服务及其内部受控组件调用。Mapper 不创建公共 VO/BO、不抛出 HubException、不计算业务摘要、不生成业务 ID，也不编排多表写入。
- JSONB 使用 String 与显式 PostgreSQL cast；bytea 与 OffsetDateTime 使用 JDBC 对应的 MyBatis 类型处理器。

## 项目与组织范围

项目资源的读写显式绑定 projectId，所有参数使用 `#{...}`，不使用字符串替换。共享引用保留已批准版本白名单，不能把跨项目私有读取改写成通用查询。

现有库表中，组织账号和登录窗口没有 project_id；登录校验、空库初始化和组织账号管理继续按真实主体及原组织授权执行。组织项目列表以真实 subjectId 关联成员表。跨项目共享目录以目标项目权限和源版本白名单限定。后台抢单、源对象清理保持受控 Worker 扫描语义，领取后继续验证项目、原主体和随机租约。这些入口不从外部传入角色或伪造 projectId，也不新增不存在的数据库字段。

## 必须保留的 PostgreSQL 语义

保留 advisory lock、FOR UPDATE / FOR UPDATE OF v、按项目 SKIP LOCKED 抢单、revision 乐观锁、LATERAL、父血缘有序聚合、完整 FULL JOIN Diff、FILTER、COLLATE "C"、字面量子串检索与原有 UPSERT。

配额结算、导入草稿与血缘创建、分片/索引/计数、版本审核、扫描报告及共享审批的连续写入由服务事务编排。样本索引每批至多 1000 条；指纹通过 fetchSize=500 的流式 ResultHandler 读取，禁止全量 selectList。

## 分步验收

1. 无数据源的 ApplicationStartupTest。
2. auth → project/quota → registry → credential 的转换和事务回归。
3. task → dataset/leakage/sharing 的锁、批处理与游标回归。
4. 根目录依赖树、全量单测，以及 database-it、dataset-it、middleware-it。真实写入测试只使用专用测试库与随机 Schema/私有桶；四服务运行中的 JAR 使用独立构建输出处理，避免覆盖占用产物。

## 复验命令

在仓库根目录的 PowerShell 进程设置 JDK 21。需要已有中间件的测试先执行 `scripts/Use-Middleware.ps1`；数据库测试必须配置专用 `HUB_IT_PG_URL`、`HUB_IT_PG_USERNAME`、`HUB_IT_PG_PASSWORD`，对象存储测试配置 `HUB_IT_S3_ENDPOINT`、`HUB_IT_S3_ACCESS_KEY`、`HUB_IT_S3_SECRET_KEY`。禁止将这些连接值写入仓库。

当现有微服务正使用默认 isolated-build 目录的 JAR 时，可通过 `-Disolated-build.directory=D:/myproject/data-evaluation-hub/target/mp-refactor/verify-build` 将以下构建输出放到独立目录。该属性只改变构建输出，不改变运行中服务及数据库。

### 依赖检查

`mvn dependency:tree -Dverbose`；core、clients、SDK 均不得出现 `com.baomidou` 或 `org.mybatis`。

### 单元测试

`mvn -Pisolated-build test`；包含无 middleware 启动、真实 XML 装配、通用 CRUD 失败关闭、凭证安全投影、千条参数绑定及游标配置测试。

### PostgreSQL 验证

`mvn -Pisolated-build,database-it verify`；覆盖凭证 bytea、JSONB、OffsetDateTime、乐观锁、并发预算及真实项目行锁竞争下的 SKIP LOCKED。

### 大数据集验证

`mvn -Pisolated-build,dataset-it verify`；测试 JVM 固定 `-Xmx512m`，覆盖十万行导入、完整目录指纹、完整 Diff、D3 自动扫描与共享撤回。

### 中间件验证

`mvn -Pisolated-build,middleware-it verify`；需要设置四服务的 `HUB_IT_CONTROL_URL`、`HUB_IT_PIPELINE_URL`、`HUB_IT_EVAL_URL`、`HUB_IT_GATEWAY_URL`。该验收检查当前运行实例与已有中间件；迁移后的代码由上述专用测试上下文验证，不自动替换现有四服务。

## 本次验收结果

使用 Java 21.0.10，在仓库根目录执行上述命令；构建与集成验证通过 `isolated-build.directory` 输出到独立目录。所有测试均为零失败、零错误、零跳过。

| 检查 | 结果 |
| --- | --- |
| dependency:tree -Dverbose | 通过；core、clients、SDK 无 MyBatis / MyBatis-Plus 传递依赖 |
| isolated-build test | 285 项单元测试通过 |
| isolated-build,database-it verify | 全量构建通过，额外 23 项 PostgreSQL 集成测试通过 |
| isolated-build,dataset-it verify | 全量构建通过，额外 10 项数据集集成测试通过，包含 512 MiB 十万行场景 |
| isolated-build,middleware-it verify | 全量构建通过，额外 8 项已有中间件集成测试通过 |
| 迁移与代码检查 | V1–V6 字节级 SHA-256 一致；312 个 Java 文件风格检查无问题；git diff --check 通过 |

不重复计算各次 verify 重跑的单元测试，共验证 326 个不同测试用例。新增映射装配测试位于 `hub-control-plane/src/test/java/com/hub/controlplane/persistence/MybatisPersistenceTest.java`；真实项目锁竞争测试位于 `GovernanceHttpIT.claimSkipsProjectLockedByConcurrentTransaction`。

本地详细执行日志保留于忽略目录 `target/mp-refactor/`：`dependency-tree.log`、`all-unit.log`、`database-it-verify.log`、`dataset-it-verify.log`、`middleware-it-verify.log`。汇总为 `verification-summary.json`，不保存测试连接秘密。
