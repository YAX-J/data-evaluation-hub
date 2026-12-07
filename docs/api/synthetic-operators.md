# D6 合成数据与 AI 辅助标注

D6 在加工服务提供四个模型算子。项目先从插件中心登记所需算子，再在流水线节点配置部署端批准的 `modelRef`、`credentialRef`。模型只读取配置选择的字段，输入必须是本项目已发布的 TEXT 单分区版本。可处理 TRAIN 或 EVAL。GOLD 不能发起合成或预标注。

| 算子 | 专用配置 | 输入及产出 |
| --- | --- | --- |
| `hub.synthetic.evol-instruct` | `textField`（默认 `prompt`）、`count`（1–3） | 基于每条种子生成不同的指令或场景。 |
| `hub.synthetic.rag-qa` | `contextField`（默认 `context`）、`hops`（1 或 2）、`count` | 输入为文档片段或片段数组。平台按输入顺序选取一段或两段不同原文，作为生成依据与可追溯上下文。 |
| `hub.synthetic.badcase` | `textField`、`badcaseField`（默认 `badcase`）、`count` | 用同一授权样本中的、已审查的历史难例模式合成数据质量与应用边界样本。 |
| `hub.synthetic.annotation` | `textField`、`labels`（2–32 个）、`confidencePercent`（默认 85） | 高置信写入 `label`。低置信保留 `suggestedLabel` 并标记 `NEEDS_REVIEW`，供在输出版本中复核。 |

每个算子都有封闭 JSON Schema。模型响应先通过字段白名单、类型、长度、条数和任务专用规则验证，再通过现有 `DataContractService` 检验标准字段。可在节点提供额外的 `outputContract`，用于核对必填映射。结构或契约失败最多重试一次，两次响应的真实 Token 都计入用量。RAG 的上下文直接取自输入原文，回答是否准确使用所有片段仍需人工审核。

平台给生成样本添加 `synthetic=true`、`seedSampleId`、`generatorModel`，保留原分区、源血缘及版本父边。预标注保留原样本的业务字段。所有产出均是新草稿，仍需经过数据资产现有的隐私、防泄漏和发布审批流程。低置信项以产出样本标签和候选内容供人工复核。

## 模型部署与预算

算子通过 Spring AI `ChatModel` 调用模型。可在受信的加工服务部署配置中注册 `SyntheticModelBinding`，固定模型、凭证别名、授权项目、单次输出上限及模型模板余量。连接超时、禁用工具和隐式重试、真实用量返回由模型绑定负责。流水线保存、提交和执行均校验模型与凭证别名。节点配置只保存通过校验的别名，项目凭证托管仍按独立消费协议接入。[Spring AI ChatModel API](https://docs.spring.io/spring-ai/docs/1.0.x/api/org/springframework/ai/chat/model/ChatModel.html)

使用本机已有的 Ollama 模型时，通过以下服务端环境变量启用单一项目的模型绑定。

```powershell
$env:HUB_SYNTHETIC_OLLAMA_ENABLED = 'true'
$env:HUB_SYNTHETIC_OLLAMA_PROJECT = '<授权项目 ID>'
$env:HUB_SYNTHETIC_OLLAMA_MODEL = '<已安装模型名>'
```

该绑定连接 `127.0.0.1:11434`。节点的 `modelRef` 为配置的模型名，`credentialRef` 为 `local`。验收仅使用自造数据。接入远程模型时，应由部署端核对项目数据的传输权限。

模型算子要求正式运行并填写 Token 预算。控制面在提交时预占额度，加工服务在每次调用前检查剩余预算，并使用当前租约同步记录调用状态。响应到达后先记实际用量，再解析内容。任务结束时由控制面按已确认用量结算。若调用结果或用量无法确认，当前任务以失败结束，重领不会重放该笔未知调用。已计量但尚未提交样本检查点的调用，服务重启后可能重新生成，新的实际调用同样计入剩余预算。常规无模型预览仍适用前 100 条规则。

## 页面验收步骤

1. 启用模型绑定，在授权项目导入并发布一条自造 TRAIN 种子。
2. 登记“种子扩增与指令演化”，使用 `{"modelRef":"qwen2.5:0.5b","credentialRef":"local","count":1}` 保存单节点流水线。
3. 正式运行时填写 Token 预算。展开运行记录，核对节点的实际 Token 和产出数量，并在空间设置确认预占释放、已用额度增加。
4. 打开产出版本，检查新草稿、父版本及样本的 `synthetic=true`、`seedSampleId` 与模型标签。

在“D6 页面验收”项目使用本机 `qwen2.5:0.5b` 与自造 TRAIN 种子执行。种子扩增、双跳文档问答、难例合成及低置信度预标注各产出一条草稿样本，分别记录 164、140、161 和 121 Token。双跳草稿保留两段原文，答案覆盖两段资料，问题表述仍需人工复核。预标注样本带 `NEEDS_REVIEW` 标签。

页面验证了未授权别名会被拒绝保存、缺少预算会被拒绝提交。空间设置显示预占额度已释放。结构校验失败的任务同样会结算已确认的 Token。

JDK 21 后端打包、前端类型检查、OpenAPI 一致性检查和前端构建已通过。Mock `ChatModel` 用例随构建编译，按本轮要求未执行自动化套件。
