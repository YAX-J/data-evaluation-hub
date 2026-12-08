# D5 数据清洗、去重与 PII 脱敏

D5 内置算子部署在 `hub-pipeline`，通过插件中心登记到项目，再从流水线编辑器选择。算子读取冻结的配置和同分区样本，产出新版本。修改载荷后由执行器重算指纹，保留样本身份、原分区和源血缘。

| 算子 ID | 配置示例 | 行为 |
| --- | --- | --- |
| `hub.normalize.text` | `{"textField":"prompt","messagesField":"messages","script":"SIMPLIFIED"}` | 清理替换字符和非法代理项，统一 Unicode 字形，按需做繁简转换，移除常见 HTML 和 Markdown 标记，规整多轮消息角色。 |
| `hub.filter.text-quality` | `{"minLength":4,"maxLength":4096,"maxNoisePercent":10,"language":"ZH","blockedTerms":["示例词"]}` | 按字符数、噪声比例、语种和字面词库过滤。语言识别使用字系与英语功能词启发式，结果适合基础筛选。 |
| `hub.filter.stratified-quota` | `{"labelField":"intent","limitPerLabel":30}` | 按输入顺序保留每层的前 N 条，缺失标签单独归为一层。 |
| `hub.dedup.exact` | `{}` | 规范化完整载荷并计算 SHA-256，同一内容保留首条。 |
| `hub.dedup.near` | `{"textField":"prompt","thresholdPercent":85}` | 对词项二元组计算 MinHash，使用 LSH 查询候选，再以实际 Jaccard 比例复核，保留首条代表样本。 |
| `hub.privacy.redact` | `{"strategy":"MASK"}` | 递归处理样本字段、嵌套对象及数组、对象键和标签。策略可选 `MASK`、`HASH`、`ENCRYPT`、`DROP`。 |

## 跨批次状态

加工库 V3 新增状态表。精确去重、分层配额及近重复候选隔离到项目、运行、节点和分区，与批次分片目录及输入偏移在同一事务提交。近重复索引仅保存词项摘要与桶标识，单条至多 1024 个词项，候选至多 128 条，超限失败以避免悄悄跳过候选。LSH 候选是近似检索。预览只处理前 100 条样本，不持久化状态。

向量语义去重按 R7.1 正式定位为**外部可插拔 SPI 扩展点**：外部实现可实现 `SemanticDeduplicationOperator`，通过 Spring 或 `DataOperator` SPI 注册。Embedding 模型和向量库使用部署端配置引用，插件声明参数 Schema，并负责索引作用域与重放一致性。仓库不提供内置向量后端，该能力也不在当前 DoD 内。

## 脱敏与发布

规则覆盖中国大陆手机号及身份证号、邮箱、经 Luhn 复核的卡号、常见私有 IP、JWT、常见 API Key 和结构化秘密字段。文本中的掩码如 `[PHONE]`。暂存与最终输出沿用项目私有存储；若不可变样本 ID 或源血缘本身命中敏感规则，或脱敏键名产生冲突，丢弃该行。

`HASH` 使用项目隔离的 HMAC-SHA256。`ENCRYPT` 使用项目及规则类型隔离的 AES-GCM 认证密文，两种模式均需 `HUB_PIPELINE_PRIVACY_MASTER_KEY`，值为经 Base64 编码的 32 字节服务端密钥。密钥不进入插件参数、快照或输出。已有密文需要保留历史密钥才能在可信环境解密。可逆伪匿名内容仍需要管控。

样本标签附带 `piiChecked`、`redactedCount`、`redactedTypes` 和 `redactedFields`，可在预览或产出样本中查看。它们是 R3 自动隐私证据的唯一来源：控制面在流水线 append 阶段聚合已解码分片的标签，要求全行都有 `piiChecked=true` 且每行恰有一个非负 `redactedCount=N`，并结合冻结的算子标识与版本绑定到版本；普通文件导入不产生自动证据。标签和自动证据仍不等于审批通过，管理员必须在复核时显式选择证据种类并记录理由。检测范围是 JSON 载荷及标签，不解析引用文件、不做 OCR。

## 隐私证据绑定（R3）

`POST /datasets/{datasetId}/versions/{versionId}/review` 的请求体新增必填 `privacyEvidence`（`OPERATOR_REDACTION` / `MANUAL_ATTESTATION`）与可选 `noSensitiveFieldsConfirmed`。`privacyPassed=true` 时：选自动证据但版本没有真实脱敏执行记录返回 422；选人工确认但未勾选确认标记返回 422。`publish`、共享申请/审批与跨项目只读引用都要求版本存在证据，缺证据返回 409。V8 迁移新增证据列与 3 条 `NOT VALID` 约束，历史行不回溯、新写入强制。接口口径见 [接口说明](./README.md)。

## 页面复验

1. 在独立项目的插件中心登记所需算子，输入使用该项目下已发布的单分区版本。
2. 在流水线画布连接文本规整、去重及 PII 脱敏，保存后先预览。核对输出内容、节点过滤数和脱敏标签。
3. 正式运行，在执行记录查看节点指标；打开产出草稿核对样本数、父血缘、标签和待审核状态。
4. 如需检验跨批次精确去重，准备超过默认 100 条批次的数据，把相同载荷放在第一批和后续批次且使用不同样本 ID，正式运行后应只保留首条。

当时快照（2026-12-07）：在“D5 页面验收”项目登记了六个算子，使用 103 条自造训练样本运行六步流水线。预览读取前 100 条，验证了全半角与繁简转换、消息角色规整和 PII 掩码。正式运行中精确去重从 103 条保留 101 条，近重复去重在 65% 阈值下保留 2 条。输出版本为项目私有草稿，隐私和防泄漏复核仍待处理。产出样本保留了审核标签，首条样本记录 6 处替换。

流水线 ID 为 `09006edd-e6e0-4e84-bd32-348088e70006`，运行 ID 为 `ba426f0d-2a6e-4bf1-b9e5-718e95c30bb2`。JDK 21 后端打包、前端类型检查和构建通过；JUnit 回归用例当时仅编译、未执行。此次页面验收使用掩码模式，HMAC、认证加密及向量后端未做页面验收。
