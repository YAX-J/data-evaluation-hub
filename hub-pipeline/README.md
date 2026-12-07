# hub-pipeline

数据加工、清洗、PII 脱敏与合成数据引擎模块。

## 包职责规划

- `com.hub.pipeline.engine`：DAG 拓扑解析、Spark/Flink 分布式算子执行引擎与断点续跑调度
- `com.hub.pipeline.operator.normalize`：多源格式规整与 `DataContract` 字段映射算子
- `com.hub.pipeline.operator.dedup`：精确哈希、MinHash/LSH 近重复与向量语义去重算子
- `com.hub.pipeline.operator.privacy`：PII 敏感信息识别、脱敏及跨项目共享合规校验算子
- `com.hub.pipeline.operator.filter`：低质量/毒害文本过滤与分布均衡算子
- `com.hub.pipeline.operator.synthetic`：基于种子样本/长文档的合成数据生成与 AI 辅助预标注算子
- `com.hub.pipeline.lineage`：样本级血缘边与算子吞吐/过滤率统计采集
- `resources/META-INF/services`：Java SPI `DataOperator` 注册文件目录

## 数据契约的执行实现

`com.hub.pipeline.contract` 承接从 core 迁出的业务逻辑：

- `DataSampleService` 实现 core 的 `DataSampleFactory`，规范化样本数值、生成确定性 SHA-256 指纹，并拒绝错误或缺失的指纹。
- `DataContractService` 实现 core 的 `DataContractMapper`，执行 RFC 6901 JSON Pointer 提取、重复目标检查和必填字段校验。
- `CanonicalJson` 为包内数据处理实现，执行数值规范化、对象字段排序和指纹编码。

以上服务由 `HubPipelineAutoConfiguration` 注册。Spring 消费方通过构造函数注入 core 接口：

```java
@Service
@RequiredArgsConstructor
public class EvaluationInputService {
    private final DataSampleFactory samples;
    private final DataContractMapper mapper;

    public Map<String, Object> prepare(DataContract contract, DataSample input) {
        DataSample prepared = samples.create(input);
        return mapper.extract(contract, prepared.getPayload());
    }
}
```

`create` 返回新的不可变规范化样本；输入哈希为空时补齐，提供错误哈希时抛出 `CONTENT_HASH_MISMATCH`。`verify` 校验已有样本，哈希为空或错误均拒绝。JSON 恢复后、进入评测或推理缓存前须显式调用这两个接口之一；模型构造本身不执行此业务校验。

输入模态、ID、分区和 payload 不会原地修改。重复调用 `create` 得到内容相同的样本；已有哈希的样本不能在修改内容后重新使用该哈希。

### v1 内容指纹协议

指纹为 UTF-8 字节串 `hub-sample-v1\n<MODALITY>\n<规范化 payload JSON>` 的 SHA-256 小写十六进制。规范化将有限数字转为去尾零的 `BigDecimal`，使用其 `toString()`；对象键按 Java 字符串自然序递归排序，数组保留顺序；字符串转义引号、反斜杠，并将控制字符和非 ASCII UTF-16 单元编码为小写 `\uXXXX`。该协议保持原有 v1 计算结果，变更编码须演进版本。

指纹覆盖模态和完整 payload，排除 ID、分区、来源与标签，支持跨 Train/Eval/Gold 的精确内容比对。语义近似、字段映射差异和多模态 URI 指向文件的实际内容校验仍由后续功能实现。

自动配置为 Boot 管理的 `ObjectMapper` 开启 `USE_BIG_DECIMAL_FOR_FLOATS`；自行创建的 mapper 也须显式启用以保留十进制精度。JSON 恢复后的整数类型可能变化，`create` 负责统一表示，`verify` 按规范化内容比对指纹。

### 字段映射规则与验证

路径支持嵌套对象、数组和 `~0` / `~1` 转义，空指针选择整个 payload。目标限定为 `prompt`、`reference`、`context`、`label`；重复目标拒绝执行。必填路径缺失或值为 null 时抛出 `REQUIRED_FIELD_MISSING`，可选字段缺失或为 null 时省略，保留 false、0、空字符串和空集合。输入和输出集合均不受调用方后续修改影响。

根目录 `mvn clean test` 可运行字段提取、规范化、哈希确定性、JSON 恢复后校验、异常分支及 Spring 自动配置和方法参数校验测试。本轮按用户要求仅编译用例，不执行自动化套件。数据集发布归控制面所有。

## 独立微服务运行

本模块现在是独立 Spring Cloud 应用，入口为 `HubPipelineApplication`，默认端口 `8082`，依赖 core 与 clients，不依赖其他服务实现。构建后执行 `java -jar hub-pipeline/target/hub-pipeline-0.1.0-SNAPSHOT.jar`。

默认 local profile 直连，nacos profile 启用服务发现和必需配置导入；提供 `/actuator/health` 和 `/v3/api-docs`。D4 业务 API 和 Worker 在 middleware profile 装配，使用受保护的控制面授权与任务协议。完整说明见 [微服务架构方案](../docs/architecture/微服务架构方案.md)。

## D4 流水线执行

已实现定义及 revision 编辑、服务端图与插件校验、运行快照和幂等、前 100 条预览、真实 ROW/BATCH 本地流式执行、节点指标与检查点、受租约保护的版本回写。新增本服务 V2 迁移和项目隔离的 MyBatis-Plus 持久化；根 POM 统一依赖版本。资源边界与后端扩展见 [D4 说明](../docs/api/pipeline-dag.md)。D5 新增项目内可登记的清洗、过滤、分层限额、去重及 PII 脱敏算子，使用加工库 V3 持久化跨批次状态。参数、限制和页面复验见 [D5 说明](../docs/api/data-operators.md)。

## 已有中间件接入

需要模型的种子扩增、文档问答、难例合成和置信度路由见 [D6 合成数据与 AI 预标注](../docs/api/synthetic-operators.md)。

启用 middleware profile 后使用本服务独立的 PostgreSQL 数据源和 Flyway 迁移，并装配 Redis、Kafka 与对象存储；评测服务额外连接 ClickHouse。未启用时保留独立调试能力。地址及凭证使用本机私有配置或受控配置中心，真实初始化和测试步骤见 [中间件与数据库接入](../docs/architecture/中间件与数据库接入.md)。
