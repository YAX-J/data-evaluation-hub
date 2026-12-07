# 防泄漏、血缘与受控共享（D3）

2026-12-06 已完成 F3.3 / F3.4 的代码及隔离验收。所有接口保留 `/api/v1/projects/{projectId}`、会话、CSRF 与服务层 RBAC，数据库只新增 V6，不修改 V1–V5 或历史发布快照。

## 防泄漏

- `POST datasets/{datasetId}/versions/{versionId}/leakage-scans` 以 `Idempotency-Key` 创建持久化 LEAKAGE_SCAN 任务；同键重试返回原始冻结任务，训练基线变化或版本发布不改变幂等结果，新扫描使用新键；GET 同路径返回最近扫描报告，`/{taskId}/matches` 分页返回疑似样本标识，不返回训练载荷。
- 候选必须导入完成、只包含 EVAL/GOLD，训练基线固定为本项目全部已发布 TRAIN 版本。扫描不读取其他项目训练数据。未发布训练草稿不作为稳定基线；新训练版本发布后，旧扫描不能用于新候选发布。
- 精确指纹使用模态和规范化载荷，排除分区、标签及顶层导入标识，避免原指纹包含 split 导致跨区碰撞漏检。近重复使用 Unicode NFKC、小写、空白规整后的字符 n-gram Jaccard；空文本不近似匹配。向量相似度保留 SPI，不默认联网。
- 服务端配置 `hub.leakage` 固定扫描策略，默认 n=3、相似度 0.8、允许污染率 0。按候选去重计数；超过允许率时报告 FAILED 并拦截发布。比较预算超限明确失败，不截断后返回通过。样本正文不进入报告、任务断点、日志。
- Worker 在有界批次提交检查点和疑似项，恢复从已完成样本继续，报告写入受当前任务租约与版本绑定保护。取消、失败、未完成扫描均不能授权发布。人工复核保留隐私审核，不能覆盖自动扫描失败。
- 新评测版本发布必须具备与当前训练基线和内容一致的成功扫描；混合 TRAIN 与 EVAL/GOLD 的版本禁止发布。历史发布快照保持不变；套件引用校验再次拒绝 TRAIN、未审核和不完整版本，并重新核对当前训练基线。历史快照或已发布版本的扫描过期时，须从原始数据生成新草稿并重新扫描发布，不原地修改已发布快照。

## 血缘与共享

- `GET datasets/{datasetId}/lineage` 返回本数据集所有版本及其完整上下游可达版本和边；可选 versionId 定位单版本、direction=UPSTREAM/DOWNSTREAM/BOTH。仅查询当前项目，不沿共享引用泄露源项目私有图谱。不静默截断。
- 共享申请固定一个已发布且隐私通过的版本，不包含未来版本。`POST .../sharing-requests` 提交目标 SHARED/PUBLIC 和依据；项目管理员通过 `POST .../sharing-requests/{id}/decision` 审批。非隐私通过的版本在提交前即拒绝；申请和审批均写审计。
- `GET shared-datasets` 按当前项目权限访问组织内已批准版本目录；`POST dataset-references` 在目标项目创建只读引用。引用查询和样本读取每次重新确认源资产仍可共享；仅固定批准版本，不转授源项目权限，不暴露源私有草稿或对象地址。引用无法修改、发布或审核源资产。
- 可见性 PRIVATE → SHARED → PUBLIC，审批时核对预期可见性防止旧申请回退；撤回为 PRIVATE 后已有引用读取立即拒绝。共享审批与版本隐私、数据库 `dataset_sharing_requires_approval` 同时校验。

自动 PII 检测算子属于 F4.4；D3 使用已有真实管理员隐私审核记录，不能把导入或泄漏扫描冒充脱敏。

## 验收与运行边界

覆盖 5% 精确/近重复污染、中文和空文本、分区与指纹、扫描恢复/取消/旧租约、训练基线变化、环与完整上下游、未脱敏申请拒绝、审批和只读引用越权、历史迁移。执行根目录 JDK 21 单测、专用随机 Schema/桶集成测试及前端格式/契约/类型/测试/构建。


- 根目录 JDK 21：285 项单元测试和 23 项真实 PostgreSQL/HTTP 回归全部通过，包括 V1→V6 升级、历史快照保持不变和迁移幂等。
- `dataset-it`：10 项真实 PostgreSQL/MinIO 用例通过，覆盖 5% 精确与近重复污染、人工不能覆盖扫描失败、分区和套件双重身份、完整检查点重领、取消和预算失败、27 节点/26 边的完整血缘及数据库拒绝环、目标项目独立用户不能读取或写入源私有资源，以及共享撤回。
- 前端：格式、类型、88 项 OpenAPI 路由契约、32 项测试与生产构建通过。浏览器使用真实异步 Worker 完成导入、扫描通过（污染率 0）、人工隐私复核、不可变发布、共享申请/审批、目标项目只读预览与撤回后拒绝读取。审批状态标签新增回归测试。
- 执行使用独立 PostgreSQL 随机 Schema 和私有版本桶，不写入现有业务库；2026-12-07 已关闭旧版四服务并启动 D3 / MyBatis-Plus 新版，控制面完成 V6 升级；用户确认前端页面测试结果与预期一致。测试用例中的服务身份和账号均为独立验收夹具。
- 扫描为有界本地比较器，默认最多 5,000,000 次比较、单条 100,000 Unicode 字符；超限明确失败，不输出部分通过。大规模向量/索引加速需后续通过 SPI 扩展。PII 状态仍来自有依据的管理员隐私复核，D3 不宣称已经实现 F4.4 自动脱敏。

复验命令：根目录 `mvn -Pisolated-build test`；专用测试参数就绪后，使用 `mvn -Pisolated-build,database-it test-compile failsafe:integration-test failsafe:verify` 和 `mvn -Pisolated-build,dataset-it test-compile failsafe:integration-test failsafe:verify`。服务运行时不重打包其正在占用的 JAR。前端在 hub-web 执行 `npm run format:check` 与 `npm run check`。
