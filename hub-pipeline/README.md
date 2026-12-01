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
