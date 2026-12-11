# 防泄漏、血缘与受控共享（D3）

2026-12-06 已完成 F3.3 / F3.4 的代码及隔离验收。所有接口保留 `/api/v1/projects/{projectId}`、会话、CSRF 与服务层 RBAC，D3 只新增 V6，不修改 V1–V5 或历史发布快照；R3 另新增 V8 隐私证据迁移，同样不修改 V1–V7。

## 防泄漏

- `POST datasets/{datasetId}/versions/{versionId}/leakage-scans` 以 `Idempotency-Key` 创建持久化 LEAKAGE_SCAN 任务；同键重试返回原始冻结任务，训练基线变化或版本发布不改变幂等结果，新扫描使用新键；GET 同路径返回最近扫描报告，`/{taskId}/matches` 分页返回疑似样本标识，不返回训练载荷。
- 候选必须导入完成、只包含 EVAL/GOLD，训练基线固定为本项目全部已发布 TRAIN 版本。扫描不读取其他项目训练数据。未发布训练草稿不作为稳定基线；新训练版本发布后，旧扫描不能用于新候选发布。
- 精确指纹使用模态和规范化载荷，排除分区、标签及顶层导入标识，避免原指纹包含 split 导致跨区碰撞漏检。近重复使用 Unicode NFKC、小写、空白规整后的字符 n-gram Jaccard；空文本不近似匹配。向量余弦相似度按 R7.1 正式定位为外部可插拔 SPI（`LeakageSimilarityProvider`）：仓库不提供内置实现、不默认联网，也不在当前 DoD 内；当前内置检测能力是精确指纹与 n-gram 路径。
- 服务端配置 `hub.leakage` 固定扫描策略，默认 n=3、相似度 0.8、允许污染率 0。按候选去重计数；超过允许率时报告 FAILED 并拦截发布。比较预算超限明确失败，不截断后返回通过。样本正文不进入报告、任务断点、日志。
- Worker 在有界批次提交检查点和疑似项，恢复从已完成样本继续，报告写入受当前任务租约与版本绑定保护。取消、失败、未完成扫描均不能授权发布。人工复核保留隐私审核，不能覆盖自动扫描失败。
- 新评测版本发布必须具备与当前训练基线和内容一致的成功扫描；混合 TRAIN 与 EVAL/GOLD 的版本禁止发布。历史发布快照保持不变；套件引用校验再次拒绝 TRAIN、未审核和不完整版本，并重新核对当前训练基线。历史快照或已发布版本的扫描过期时，须从原始数据生成新草稿并重新扫描发布，不原地修改已发布快照。

## 血缘与共享

- `GET datasets/{datasetId}/lineage` 返回本数据集所有版本及其完整上下游可达版本和边；可选 versionId 定位单版本、direction=UPSTREAM/DOWNSTREAM/BOTH。仅查询当前项目，不沿共享引用泄露源项目私有图谱。不静默截断。
- 共享申请固定一个已发布、隐私通过且已绑定隐私证据的版本，不包含未来版本。`POST .../sharing-requests` 提交目标 SHARED/PUBLIC 和依据；项目管理员通过 `POST .../sharing-requests/{id}/decision` 审批。非隐私通过或缺少证据的版本在提交前即拒绝；申请和审批均写审计。
- `GET shared-datasets` 按当前项目权限访问组织内已批准版本目录；`POST dataset-references` 在目标项目创建只读引用。引用查询和样本读取每次重新确认源资产仍可共享；仅固定批准版本，不转授源项目权限，不暴露源私有草稿或对象地址。引用无法修改、发布或审核源资产。跨项目引用在服务层校验源版本隐私证据，缺证据返回 409。
- 可见性 PRIVATE → SHARED → PUBLIC，审批时核对预期可见性防止旧申请回退；撤回为 PRIVATE 后已有引用读取立即拒绝。共享审批与版本隐私证据、数据库 `dataset_sharing_requires_approval` 同时校验。

D5 已实现 PII 脱敏算子；R3 起隐私复核必须绑定证据：`OPERATOR_REDACTION` 要求版本已有真实脱敏执行记录，`MANUAL_ATTESTATION` 要求管理员显式确认无敏感字段并留痕。导入或泄漏扫描结果不能冒充脱敏证据；发布、共享审批与跨项目引用在服务层校验证据，缺证据返回 409。接口细节见 [数据集隐私证据](./README.md)。

## 验收与运行边界

### 恢复缺少已核验证据的已发布版本

待复核的范围包括 V8 前缺少证据的版本，以及保留 `OPERATOR_REDACTION` 但缺少 V10 已核验内容指纹的旧版本。评测与跨项目引用访问这些版本时会收到 HTTP 409 和 `PRIVACY_EVIDENCE_REQUIRED`。

项目管理员可在数据集版本列表点击 **补录隐私确认**，核对无敏感字段后填写依据。也可向 `POST /api/v1/projects/{projectId}/datasets/{datasetId}/versions/{versionId}/privacy-attestation` 提交 `noSensitiveFieldsConfirmed: true` 和 `reason`。V11 扩展了 V9 的补录范围，继续通过独立只追加表记录确认主体、时间和依据，并写入项目审计。界面随后显示人工确认证据，原始版本快照和旧证据字段均保留。

补录后可沿用原版本 ID、已绑定的套件和受控引用。评测仍须满足 EVAL/GOLD 分区及已有自动防泄漏扫描规则。如果无法确认数据无敏感字段，或者扫描已经失效，需生成新版本，完成适用的扫描、隐私复核及发布，再为新版本创建套件。

覆盖 5% 精确/近重复污染、中文和空文本、分区与指纹、扫描恢复/取消/旧租约、训练基线变化、环与完整上下游、未脱敏申请拒绝、审批和只读引用越权、历史迁移。执行根目录 JDK 21 单测、专用随机 Schema/桶集成测试及前端格式/契约/类型/测试/构建。


- 当时快照（2026-12-07）：根目录 JDK 21 的 285 项单元测试和 23 项真实 PostgreSQL/HTTP 回归全部通过，包括 V1→V6 升级、历史快照保持不变和迁移幂等。当前默认构建为 `mvn -B -Pisolated-build clean verify`，464 项通过、1 项跳过。
- `dataset-it`：10 项真实 PostgreSQL/MinIO 用例通过，覆盖 5% 精确与近重复污染、人工不能覆盖扫描失败、分区和套件双重身份、完整检查点重领、取消和预算失败、27 节点/26 边的完整血缘及数据库拒绝环、目标项目独立用户不能读取或写入源私有资源，以及共享撤回。
- 前端：当时快照（2026-12-07）格式、类型、88 项 OpenAPI 路由契约、32 项测试与生产构建通过。当前前端为 47 项测试，契约为 88 条路径 / 111 个操作。浏览器使用真实异步 Worker 完成导入、扫描通过（污染率 0）、人工隐私复核、不可变发布、共享申请/审批、目标项目只读预览与撤回后拒绝读取。审批状态标签新增回归测试。
- 执行使用独立 PostgreSQL 随机 Schema 和私有版本桶，不写入现有业务库；2026-12-07 已关闭旧版四服务并启动 D3 / MyBatis-Plus 新版，控制面完成 V6 升级；用户确认前端页面测试结果与预期一致。测试用例中的服务身份和账号均为独立验收夹具。
- 扫描为有界本地比较器，默认最多 5,000,000 次比较、单条 100,000 Unicode 字符；超限明确失败，不输出部分通过。向量相似度为外部 SPI，不在当前 DoD；大规模索引加速同属后续扩展。PII 状态仍由管理员复核决定，但 R3 起复核结论必须绑定可核验证据，D3 不把导入或扫描结果当作脱敏证据。

复验命令：根目录 `mvn -Pisolated-build test`；专用测试参数就绪后，使用 `mvn -Pisolated-build,database-it test-compile failsafe:integration-test failsafe:verify` 和 `mvn -Pisolated-build,dataset-it test-compile failsafe:integration-test failsafe:verify`。服务运行时不重打包其正在占用的 JAR。前端在 hub-web 执行 `npm run format:check` 与 `npm run check`。
