# F2.2 插件注册与凭证托管开发约定

状态：已实现并完成隔离验收（2026-12-03）。本文先于业务代码更新，以下边界已与实现、测试收敛；已提交为 `dea2da5`、`a10bc66`，部署状态以运维记录为准。

## 范围与服务归属

控制面拥有项目插件登记及凭证表，新增 Flyway V3，保持已执行 V1/V2 不变。core 只增加元信息、传输对象、枚举及 SPI；执行服务不访问控制面数据库。

插件部署由受信维护者通过 Java SPI 或 Spring 组件完成，F2.2 不提供在线 JAR/脚本上传。执行服务从实际插件实例读取元信息；元信息提供者必须声明稳定 ID、版本、类型、能力、名称、说明和 JSON Schema，并与具体 SUT/算子/评测接口一致。重复身份、声明冲突、非法 Schema 不作为可用目录返回。现有测试 provider 不进入生产包；没有生产插件时目录为空。

控制面通过 clients 读取执行服务的受保护目录，登记项目级版本快照；同项目同运行时插件身份不重复登记。项目注册引用保留独立 ID，后续流水线/SUT/套件可绑定它。插件启用和配置校验前核对实际目录及元信息，缺失或漂移时拒绝使用；变更版本需新登记，不覆盖历史 Schema。

## 权限、接口与结果

所有公开接口位于 /api/v1/projects/{projectId}，沿用 F2.1 会话、CSRF、稳定分页及安全错误结构。项目读取使用 PROJECT_READ；新增 PLUGIN_MANAGE、CREDENTIAL_MANAGE 仅项目管理员拥有，CREDENTIAL_USE 授予管理员、开发者和评测员，只读成员不获得使用权。组织管理员不能绕过项目成员关系。

| 接口 | 约定 |
| --- | --- |
| GET /plugin-catalog | 真实执行服务目录，包含执行服务和元信息；依赖不可用返回 503，不能伪造空成功 |
| GET /plugins | 项目已登记插件，分页、名称搜索，保留 ACTIVE/DISABLED |
| POST /plugins | 从目录选择执行服务、类型、插件 ID 和版本，保存项目快照 |
| PUT /plugins/{id}/status | 启停，使用修订号防并发覆盖 |
| POST /plugins/{id}/validate | 检查启用、运行时一致性及 JSON Schema，返回安全校验结果，不执行插件 |
| GET /credentials/status | 托管是否已启用及当前配置可用性，不暴露主密钥 |
| GET /credentials | 只返回元数据、固定掩码、修订号和状态 |
| POST /credentials | 写入新秘密值，响应仅返回引用和掩码 |
| PUT /credentials/{id} | 使用期望修订号替换秘密值和说明，冲突返回 409 |
| PUT /credentials/{id}/status | 启停，停用后禁止引用校验通过 |
| POST /credentials/{id}/rewrap | 使用当前活动主密钥重新加密，保持引用稳定，修订号增加 |

插件配置遵循受限的离线 JSON Schema 2020-12 校验：元 Schema 使用库内置资源，本期拒绝所有 $ref / $dynamicRef / $recursiveRef、$id、自定义元 Schema 及词汇声明（包括本地递归引用），不允许远程加载。Schema 和配置各限制 64 KiB、嵌套深度 32，最多返回 50 项路径/关键字错误，不回显请求值。前端生成字符串、数值、布尔和字符串枚举表单，复杂结构保留 JSON 编辑与服务端校验入口；最终校验以服务端为准。

执行服务的 /internal/v1/plugins 仅接受受控服务凭证，网关不暴露。控制面的内部项目插件/凭证引用检查同时校验服务凭证、原始用户会话和项目使用权限，修改类调用另校验原会话 CSRF。内部接口仅返回元信息或引用检查结果；没有明文取密 HTTP 接口。后续 F5 需要的真正凭证消费协议单独设计，不能借托管入口公开秘密。

## 加密与凭证生命周期

使用 AES/GCM/NoPadding、256 位主密钥、每次独立随机 96 位 IV、128 位认证标签。AAD 绑定协议版本、项目 ID、凭证引用和密钥 ID，防止跨行/跨项目密文替换。数据库只保存密文、IV、密钥 ID 及非敏感元数据，不保存主密钥、秘密值摘要或可推导长度的掩码。

凭证请求的 secret 为只写字段，默认字符串表示和 JSON 响应均排除；响应固定使用 ********，不返回前后缀或真实长度。客户端发起提交时立即清空秘密输入，取消或切换项目也清空；失败时保留安全元数据供修正，但必须重新输入秘密，不预填已有秘密，也不持久化到浏览器存储。认证和凭证请求不进入幂等重试正文缓存。

配置使用 hub.vault 的强类型属性。默认禁用托管；显式启用后必须配置可用活动密钥及 Base64 编码的 32 字节密钥环，错误配置启动失败或业务返回 503，禁止明文降级。密钥来自环境/受控配置中心，与业务数据库分离，示例文件仅放空值。

轮换时同时保留旧、新密钥，切换活动密钥后逐条调用重包；确认没有旧 keyId 引用后再移除旧密钥。重包不能使用不存在的旧密钥；认证标签、AAD 或密文被改动时拒绝解密，错误响应和日志不包含秘密、密文或密钥值。创建、替换、启停、重包和插件登记/启停均与审计在同一事务内完成。

参考：[Java 21 JCA](https://docs.oracle.com/en/java/javase/21/security/java-cryptography-architecture-jca-reference-guide.html)、[Cipher API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/javax/crypto/Cipher.html)、[JSON Schema 校验器](https://github.com/networknt/json-schema-validator)。

## 验收与交付顺序

1. 先更新本文、功能拆分和接口说明；再补 core 元信息及请求/响应契约。
2. 实现实际插件发现、内部目录和控制面项目登记，再实现离线 Schema 校验及前端表单。
3. 实现 V3、AES-GCM、凭证元数据与修订号事务，以及内部引用检查。
4. 单元测试覆盖空值、非法声明、重复插件、类型不符、外部引用、非法配置、停用、目录漂移、缺失密钥、随机 IV、篡改和跨项目 AAD。
5. 专用 PostgreSQL + HTTP 验证真实注册、权限、密文存储、并发修订、轮换及审计；测试秘密不出现在响应中。
6. 根目录 JDK 21 执行隔离构建与测试，前端执行 npm run check；浏览器验证真实空目录/错误、凭证只写、掩码、启停与项目隔离。无生产插件时明确说明，不加入演示 provider 冒充真实实现。

## 接入与部署

插件实现须同时实现原执行 SPI 与 core 的 PluginDescriptorProvider。descriptor() 返回不可变 PluginDescriptor；算子 id/version、评测 id/version/evalMode 和适配器 type 必须与声明一致。加工服务接受 ROW/BATCH 算子，评测服务接受 POINTWISE/PAIRWISE 评测器和 ADAPTER；双能力但声明不明确的实现关闭目录。Spring Bean 自动发现；Java SPI 的 provider 列入对应执行接口的 META-INF/services（如 com.hub.core.spi.pipeline.RowOperator），不能仅登记元信息接口。相同实现类在 Spring/SPI 重复出现时去重；不同实现争用同一身份则拒绝整个目录。

部署主密钥通过 HUB_VAULT_ENABLED、HUB_VAULT_ACTIVE_KEY_ID、HUB_VAULT_KEY_V1/V2 注入；配置示例只留空值。活动主密钥为密码学安全随机 32 字节的 Base64，不能使用示例字符串或账号密码派生代替；更多 keyId 可通过受控配置中心配置 hub.vault.keys。只配置 v1 时空 v2 不阻止启用。维护者必须备份密钥并限制配置读取权限；仅备份数据库无法恢复秘密。

轮换先保留旧密钥，再加入新密钥并切换活动 ID，逐项按最新 expectedRevision 调用 rewrap。正常返回只含固定掩码；维护者从控制面自有数据库统计 project_credentials 的 key_id 引用数，确认旧密钥无引用后再移除。重包失败回滚修订和审计，不覆盖原密文。停用、替换及重包均保留稳定引用，不支持取回原秘密值。

内部只读引用检查为 GET /internal/v1/projects/{projectId}/plugins/{id}/reference 和 credentials/{id}/reference。R4 起两者都要求 `X-Hub-Service: hub-eval-engine` 与按调用方配置的 `X-Hub-Service-Token`（控制面 `REFERENCE` 范围只允许评测引擎），并同时要求真实用户会话；插件按评测任务权限检查，凭证要求 CREDENTIAL_USE。加工使用流水线协议内的插件校验入口，不借用该引用接口。任何公开或内部接口都不返回秘密；D7 的推理取密走独立的签名通道（`InferenceCredentialClient` 与评测服务专用签名密钥），不改变上述约束。

治理 HTTP 集成测试使用实际 PostgreSQL、会话及生产控制面组件，下游目录在该测试边界使用声明替身；真实 Spring/SPI 发现和真实 Feign 头传输分别单独测试。浏览器验收使用 test classpath 的 RegistryBrowserApplication 和真正执行服务，不把下游替身当作生产插件。

## 已完成验收

- 当时快照（2026-12-04）：仓库根目录 JDK 21 执行 mvn '-Pisolated-build,database-it' clean verify，276 项测试通过，零失败、零跳过，其中 19 项真实 PostgreSQL/HTTP 集成测试。当前默认构建为 `mvn -B -Pisolated-build clean verify`，464 项通过、1 项跳过。新增 V3 可从空库及已部署 V1 升级，旧迁移保持不变。
- 前端 npm run check 当时快照（2026-12-04）：类型、OpenAPI 一致性、26 项测试及生产构建通过。当前前端为 47 项测试，契约共 88 条路径 / 111 个操作，已实现范围以 [接口说明](./README.md) 为准。
- 浏览器先使用无生产插件的实际执行服务验证真实空目录，再显式加载 test 源码的 BrowserFixtureOperator，验证 ServiceLoader 发现、项目登记、动态数值表单成功、JSON 非法参数返回路径/关键字及停用后禁用校验。测试 provider 不进入生产 JAR。
- 凭证创建、替换、停用、启用和重包均经真实浏览器/HTTP/数据库完成；稳定引用不变，修订依次从 1 增至 5，列表只显示固定掩码。替换表单不预填原秘密；切换另一项目后列表和新建输入均为空。修复并复验首次打开凭证弹窗默认类型丢失的问题。
- 数据库/HTTP 测试覆盖重复登记、目录不可用、运行时漂移、跨项目引用、会话角色权限、CSRF、并发修订、密文与 AAD 篡改、密钥缺失、轮换后移除旧密钥和失败事务不增加审计。
- 隔离浏览器会话、测试认证条目、测试进程、随机 Schema 及临时测试密钥文件均已清理；未将本次验收写入已有业务数据库。真实业务插件、在线上传及 F5 推理凭证消费不在本阶段范围。
