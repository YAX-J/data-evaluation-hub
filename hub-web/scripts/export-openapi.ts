import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { z } from 'zod';
import { schemas } from '../src/services/contracts';

// 统一导出前后端契约。
type Operation = {
  method: 'get' | 'post' | 'put' | 'delete';
  path: string;
  summary: string;
  response?: string;
  successStatus?: 201 | 202;
  paged?: boolean | { defaultSize: number; maxSize: number; searchable: boolean };
  array?: boolean;
  body?: string;
  permission?: string;
  anonymous?: boolean;
  sdkToken?: boolean;
  ci?: 'gitlab' | 'jenkins';
  idempotent?: boolean;
  query?: string[];
  optionalQuery?: string[];
  attachment?: boolean | 'application/x-ndjson';
  multipart?: boolean;
};

const operations: Operation[] = [
  {
    path: '/projects/{projectId}/task-templates',
    summary: '模板版本列表',
    response: 'TaskTemplate',
    method: 'get',
    permission: 'PROJECT_READ',
    array: true,
  },
  {
    path: '/projects/{projectId}/task-templates',
    summary: '创建模板版本',
    response: 'TaskTemplate',
    method: 'post',
    permission: 'EVAL_WRITE',
    body: 'CreateTemplate',
  },
  {
    path: '/projects/{projectId}/task-templates/{id}/{version}',
    summary: '读取模板版本',
    response: 'TaskTemplate',
    method: 'get',
    permission: 'PROJECT_READ',
  },
  {
    path: '/projects/{projectId}/task-templates/{id}/{version}/publish',
    summary: '发布模板',
    response: 'TaskTemplate',
    method: 'post',
    permission: 'EVAL_WRITE',
  },
  {
    path: '/projects/{projectId}/suites/template-preview',
    summary: '预览模板投影',
    response: 'Projection',
    method: 'post',
    permission: 'EVAL_WRITE',
    body: 'TemplatePreview',
  },
  {
    path: '/projects/{projectId}/evaluations/{taskId}/re-evaluate',
    summary: '复用预测重评指标',
    response: 'EvalTask',
    method: 'post',
    permission: 'EVAL_WRITE',
    body: 'ReEvaluate',
    idempotent: true,
    successStatus: 202,
  },
  {
    path: '/projects/{projectId}/evaluations/{taskId}/report/slices',
    summary: '查询标签分片',
    response: 'SliceMetric',
    method: 'get',
    permission: 'PROJECT_READ',
    array: true,
  },
  {
    path: '/projects/{projectId}/suites/{suiteId}/trends',
    summary: '查询套件趋势',
    response: 'TrendPoint',
    method: 'get',
    permission: 'PROJECT_READ',
    array: true,
    optionalQuery: ['windowDays', 'sutId', 'performanceOnly', 'samplingPercent'],
  },
  {
    path: '/projects/{projectId}/arena/ratings',
    summary: '封箱配对排名',
    response: 'ArenaRating',
    method: 'get',
    permission: 'EVAL_WRITE',
    array: true,
    query: ['evaluationId'],
  },
  {
    method: 'post',
    path: '/projects/{projectId}/datasets/{datasetId}/versions/{versionId}/leakage-scans',
    summary: '提交真实异步防泄漏扫描',
    response: 'TaskRun',
    permission: 'DATASET_WRITE',
    idempotent: true,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/datasets/{datasetId}/versions/{versionId}/leakage-scans',
    summary: '读取最近扫描，未扫描时为 null',
    response: 'LeakageReport',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/datasets/{datasetId}/versions/{versionId}/leakage-scans/{taskId}/matches',
    summary: '疑似样本完整分页',
    response: 'LeakageMatch',
    paged: true,
  },
  {
    method: 'post',
    path: '/projects/{projectId}/datasets/{datasetId}/sharing-requests',
    summary: '申请共享指定已发布版本',
    response: 'SharingRequest',
    body: 'SharingWrite',
    permission: 'DATASET_WRITE',
    idempotent: true,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/datasets/{datasetId}/sharing-requests',
    summary: '读取真实共享审批记录',
    response: 'SharingRequest',
    array: true,
  },
  {
    method: 'post',
    path: '/projects/{projectId}/datasets/{datasetId}/sharing-requests/{id}/decision',
    summary: '管理员审批共享版本',
    response: 'SharingRequest',
    body: 'SharingDecision',
    permission: 'PROJECT_MANAGE',
  },
  {
    method: 'post',
    path: '/projects/{projectId}/datasets/{datasetId}/sharing/revoke',
    summary: '撤回共享并使既有读取失效',
    permission: 'PROJECT_MANAGE',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/shared-datasets',
    summary: '共享版本目录分页',
    response: 'SharedDataset',
    paged: true,
  },
  {
    method: 'post',
    path: '/projects/{projectId}/dataset-references',
    summary: '创建跨项目只读引用',
    response: 'DatasetReference',
    body: 'DatasetReferenceWrite',
    permission: 'DATASET_WRITE',
    idempotent: true,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/dataset-references',
    summary: '读取目标项目引用分页',
    response: 'DatasetReference',
    paged: true,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/dataset-references/{id}',
    summary: '读取批准的固定版本元数据',
    response: 'SharedDataset',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/dataset-references/{id}/samples',
    summary: '只读引用样本分页',
    response: 'Sample',
    paged: true,
  },

  {
    method: 'get',
    path: '/projects/{projectId}/tasks',
    summary: '分页读取持久化任务',
    response: 'TaskRun',
    paged: true,
  },
  {
    method: 'post',
    path: '/projects/{projectId}/tasks',
    summary: '按预算预占和幂等键提交持久化任务',
    response: 'TaskRun',
    body: 'TaskSubmit',
    idempotent: true,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/tasks/{taskId}',
    summary: '读取持久化任务进度与断点',
    response: 'TaskRun',
  },
  ...(['cancel', 'pause', 'resume'] as const).map((action) => ({
    method: 'post' as const,
    path: `/projects/{projectId}/tasks/{taskId}/${action}`,
    summary: `任务操作 ${action}`,
    response: 'TaskRun',
    body: 'EmptyRequest',
  })),
  {
    method: 'post',
    path: '/projects/{projectId}/datasets/{datasetId}/imports/{taskId}/cancel',
    summary: '请求取消真实导入',
    response: 'TaskRun',
    permission: 'DATASET_WRITE',
  },
  {
    method: 'post',
    path: '/projects/{projectId}/datasets/{datasetId}/versions/{versionId}/review',
    summary: '项目管理员人工复核隐私和防泄漏并记录依据',
    response: 'DatasetVersion',
    body: 'DatasetReview',
    permission: 'PROJECT_MANAGE',
  },
  {
    method: 'post',
    path: '/projects/{projectId}/datasets/{datasetId}/versions/{versionId}/privacy-attestation',
    summary: '为升级前已发布的版本追加管理员隐私确认',
    response: 'DatasetVersion',
    body: 'HistoricalPrivacyAttestation',
    permission: 'PROJECT_MANAGE',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/datasets/{datasetId}/refs',
    summary: '读取分支和不可变标签',
    response: 'DatasetRef',
    array: true,
  },
  {
    method: 'post',
    path: '/projects/{projectId}/datasets/{datasetId}/refs/{kind}',
    summary: '绑定已发布版本或按旧目标移动分支',
    response: 'DatasetRef',
    body: 'DatasetRefWrite',
    permission: 'DATASET_WRITE',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/datasets/{datasetId}/versions/diff',
    summary: '按完整样本目录统计两个版本的差异',
    response: 'DatasetDiff',
    query: ['fromVersionId', 'toVersionId'],
  },
  {
    method: 'get',
    path: '/projects/{projectId}/plugin-catalog',
    summary: '读取真实执行插件目录',
    response: 'PluginCatalog',
  },
  {
    method: 'post',
    path: '/projects/{projectId}/plugins',
    summary: '登记不可变插件快照',
    response: 'Plugin',
    body: 'PluginRegister',
    permission: 'PLUGIN_MANAGE',
  },
  {
    method: 'put',
    path: '/projects/{projectId}/plugins/{id}/status',
    summary: '按修订号启停插件',
    response: 'Plugin',
    body: 'ResourceStatus',
    permission: 'PLUGIN_MANAGE',
  },
  {
    method: 'post',
    path: '/projects/{projectId}/plugins/{id}/validate',
    summary: '离线校验插件配置与运行时一致性',
    response: 'SchemaValidation',
    body: 'PluginValidate',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/credentials/status',
    summary: '读取托管配置可用状态',
    response: 'VaultStatus',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/credentials',
    summary: '读取固定掩码凭证元数据',
    response: 'Credential',
    paged: true,
  },
  {
    method: 'post',
    path: '/projects/{projectId}/credentials',
    summary: '只写秘密并保存认证密文',
    response: 'Credential',
    body: 'CredentialWrite',
    permission: 'CREDENTIAL_MANAGE',
  },
  {
    method: 'put',
    path: '/projects/{projectId}/credentials/{id}',
    summary: '按修订号替换秘密',
    response: 'Credential',
    body: 'CredentialWrite',
    permission: 'CREDENTIAL_MANAGE',
  },
  {
    method: 'put',
    path: '/projects/{projectId}/credentials/{id}/status',
    summary: '按修订号启停凭证',
    response: 'Credential',
    body: 'ResourceStatus',
    permission: 'CREDENTIAL_MANAGE',
  },
  {
    method: 'post',
    path: '/projects/{projectId}/credentials/{id}/rewrap',
    summary: '使用活动主密钥重包',
    response: 'Credential',
    body: 'Revision',
    permission: 'CREDENTIAL_MANAGE',
  },
  {
    method: 'post',
    path: '/users',
    summary: '组织管理员创建真实账号',
    response: 'Session',
    body: 'CreateUser',
    permission: 'USER_MANAGE',
  },
  { method: 'get', path: '/projects/{projectId}', summary: '读取已授权项目', response: 'Project' },
  {
    method: 'put',
    path: '/projects/{projectId}',
    summary: '更新项目资料',
    response: 'Project',
    body: 'CreateProject',
    permission: 'PROJECT_MANAGE',
  },
  {
    method: 'delete',
    path: '/projects/{projectId}',
    summary: '归档项目并保留历史资产和审计',
    permission: 'PROJECT_MANAGE',
  },
  {
    method: 'put',
    path: '/projects/{projectId}/members/{subjectId}',
    summary: '修改成员角色并保护最后管理员',
    response: 'Member',
    body: 'MemberRoleWrite',
    permission: 'PROJECT_MANAGE',
  },
  {
    method: 'delete',
    path: '/projects/{projectId}/members/{subjectId}',
    summary: '移除成员并保护最后管理员',
    permission: 'PROJECT_MANAGE',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/quota',
    summary: '读取真实项目配额和用量',
    response: 'Quota',
  },
  {
    method: 'put',
    path: '/projects/{projectId}/quota',
    summary: '配置项目配额上限',
    response: 'Quota',
    body: 'QuotaWrite',
    permission: 'PROJECT_MANAGE',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/audit-events',
    summary: '管理员读取只追加项目审计',
    response: 'AuditEvent',
    paged: true,
    permission: 'PROJECT_MANAGE',
  },
  { method: 'get', path: '/auth/me', summary: '读取当前会话及组织权限', response: 'Session' },
  {
    method: 'get',
    path: '/auth/registration',
    summary: '读取当前部署是否开放自助注册',
    response: 'RegistrationEnabled',
    anonymous: true,
  },
  {
    method: 'post',
    path: '/auth/register',
    summary: '以邮箱绑定的一次性邀请码创建或确认普通账号',
    response: 'Session',
    successStatus: 201,
    body: 'Register',
    anonymous: true,
  },
  {
    method: 'post',
    path: '/users/registration-invitations',
    summary: '组织管理员为已核对邮箱签发一次性注册邀请',
    permission: 'USER_MANAGE',
    body: 'RegistrationInviteRequest',
    response: 'RegistrationInvite',
    successStatus: 201,
  },
  {
    method: 'post',
    path: '/auth/login',
    summary: '登录并设置 HttpOnly 会话 Cookie',
    response: 'Session',
    body: 'Login',
    anonymous: true,
  },
  { method: 'post', path: '/auth/logout', summary: '结束当前会话' },
  {
    method: 'post',
    path: '/auth/token/session',
    summary: '以部署授权的 API Token 换取有绝对时限的账号会话',
    response: 'Session',
    sdkToken: true,
  },
  { method: 'get', path: '/health', summary: '读取服务健康状态', response: 'Health' },
  {
    method: 'get',
    path: '/projects',
    summary: '分页读取已授权项目',
    response: 'Project',
    paged: true,
  },
  {
    method: 'post',
    path: '/projects',
    summary: '创建项目空间',
    response: 'Project',
    body: 'CreateProject',
    permission: 'PROJECT_CREATE',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/overview',
    summary: '读取项目真实聚合与趋势',
    response: 'Overview',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/operations',
    summary: '项目管理员读取任务、分析投递积压和告警',
    response: 'ProjectOperations',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/evaluations/operations/backlog',
    summary: '项目管理员读取当前未投递的样本修订数',
    response: 'AnalyticsBacklog',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/datasets',
    summary: '分页读取数据资产',
    response: 'Dataset',
    paged: true,
  },
  {
    method: 'post',
    path: '/projects/{projectId}/datasets',
    summary: '注册默认私有的数据集',
    response: 'Dataset',
    body: 'CreateDataset',
    permission: 'DATASET_WRITE',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/datasets/{datasetId}',
    summary: '读取数据集元数据',
    response: 'Dataset',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/datasets/{datasetId}/versions',
    summary: '分页读取不可变版本',
    response: 'DatasetVersion',
    paged: true,
  },
  {
    method: 'post',
    path: '/projects/{projectId}/datasets/{datasetId}/imports',
    summary: '上传文件并创建异步导入任务',
    response: 'TaskRun',
    permission: 'DATASET_WRITE',
    multipart: true,
    idempotent: true,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/datasets/{datasetId}/versions/{versionId}',
    summary: '读取固定数据版本元数据',
    response: 'DatasetVersion',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/datasets/{datasetId}/imports/{taskId}',
    summary: '查询导入任务进度',
    response: 'TaskRun',
  },
  {
    method: 'post',
    path: '/projects/{projectId}/datasets/{datasetId}/versions/{versionId}/publish',
    summary: '校验导入完成及人工复核通过后冻结发布版本',
    response: 'DatasetVersion',
    body: 'EmptyRequest',
    permission: 'DATASET_WRITE',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/datasets/{datasetId}/versions/{versionId}/samples',
    summary: '分页读取授权样本',
    response: 'Sample',
    paged: true,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/datasets/{datasetId}/lineage',
    summary: '读取真实血缘节点与关系',
    response: 'Lineage',
    query: ['versionId', 'direction'],
  },
  {
    method: 'get',
    path: '/projects/{projectId}/pipelines',
    summary: '分页读取流水线',
    response: 'Pipeline',
    paged: true,
  },
  {
    method: 'post',
    path: '/projects/{projectId}/pipelines',
    summary: '创建 DAG 流水线',
    response: 'Pipeline',
    body: 'SavePipeline',
    permission: 'PIPELINE_WRITE',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/pipelines/{pipelineId}',
    summary: '读取流水线定义',
    response: 'Pipeline',
  },
  {
    method: 'put',
    path: '/projects/{projectId}/pipelines/{pipelineId}',
    summary: '保存流水线定义，不能覆盖历史执行绑定的定义',
    response: 'Pipeline',
    body: 'SavePipeline',
    permission: 'PIPELINE_WRITE',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/pipelines/{pipelineId}/runs',
    summary: '分页读取执行记录',
    response: 'PipelineRun',
    paged: true,
  },
  {
    method: 'post',
    path: '/projects/{projectId}/pipelines/{pipelineId}/runs',
    summary: '绑定输入版本并发起执行，产出新版本与血缘',
    response: 'PipelineRun',
    body: 'PipelineRunWrite',
    permission: 'PIPELINE_WRITE',
    idempotent: true,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/pipelines/{pipelineId}/runs/{runId}',
    summary: '读取固定运行与真实节点统计',
    response: 'PipelineRun',
  },
  {
    method: 'post',
    path: '/projects/{projectId}/pipelines/{pipelineId}/dry-run',
    summary: '预览前一百条真实输入，不创建任务或新版本',
    response: 'PipelineDryRun',
    body: 'PipelineRunWrite',
    permission: 'PIPELINE_WRITE',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/suts',
    summary: '分页读取被测对象',
    response: 'Sut',
    paged: true,
  },
  {
    method: 'post',
    path: '/projects/{projectId}/suts',
    summary: '通过已授权适配器注册被测服务与凭证引用',
    response: 'Sut',
    body: 'CreateSut',
    permission: 'SUT_WRITE',
    successStatus: 201,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/suts/{sutId}',
    summary: '查询固定被测对象版本',
    response: 'Sut',
  },
  {
    method: 'post',
    path: '/projects/{projectId}/suts/{sutId}/status',
    summary: '切换被测对象启停状态',
    response: 'Sut',
    query: ['status'],
    permission: 'SUT_WRITE',
  },
  {
    method: 'post',
    path: '/projects/{projectId}/suts/{sutId}/test',
    summary: '服务端测试被测对象连通性',
    response: 'SutTest',
    body: 'EmptyRequest',
    permission: 'SUT_WRITE',
  },
  {
    method: 'post',
    path: '/projects/{projectId}/suts/agent-sandbox/plan',
    summary: '校验开源 Agent 仓库与限额并生成隔离沙箱运行清单与 SUT 注册预设',
    response: 'AgentSandboxPlan',
    body: 'AgentSandboxPlanRequest',
    permission: 'SUT_WRITE',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/suites',
    summary: '分页读取不可变评测套件',
    response: 'Suite',
    paged: true,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/suites/{suiteId}',
    summary: '按 ID 读取项目内不可变评测套件',
    response: 'Suite',
  },
  {
    method: 'post',
    path: '/projects/{projectId}/evaluations/inference',
    summary: '提交固定版本的全量推理或分层预检',
    response: 'TaskRun',
    body: 'InferenceRun',
    permission: 'EVAL_WRITE',
    idempotent: true,
    successStatus: 202,
  },
  {
    method: 'post',
    path: '/projects/{projectId}/suites',
    summary: '创建绑定已发布 Eval/Gold 版本的不可变套件',
    response: 'Suite',
    body: 'CreateSuite',
    permission: 'EVAL_WRITE',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/evaluations',
    summary: '按搜索词和父级运行状态分页读取评测任务',
    response: 'EvalTask',
    paged: true,
    optionalQuery: ['status', 'suiteId', 'sutId'],
  },
  {
    method: 'post',
    path: '/projects/{projectId}/evaluations',
    summary: '创建可断点续评的评测任务',
    response: 'EvalTask',
    body: 'CreateEval',
    permission: 'EVAL_WRITE',
    idempotent: true,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/evaluations/{taskId}',
    summary: '读取真实任务进度',
    response: 'EvalTask',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/evaluations/{taskId}/scores',
    summary: '分页读取当前样本的实际评分',
    response: 'EvalSampleScore',
    paged: true,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/evaluations/rubrics',
    summary: '读取项目及内置评分量表版本',
    response: 'Rubric',
    array: true,
  },
  {
    method: 'post',
    path: '/projects/{projectId}/evaluations/rubrics',
    summary: '发布不可覆盖的裁判量表版本',
    body: 'Rubric',
    response: 'Rubric',
    permission: 'EVAL_WRITE',
    successStatus: 201,
  },
  ...(['cancel', 'resume'] as const).map((action) => ({
    method: 'post' as const,
    path: `/projects/{projectId}/evaluations/{taskId}/${action}`,
    summary: action === 'cancel' ? '取消任务' : '从已完成样本断点续评',
    response: 'EvalTask',
    body: 'EmptyRequest',
    permission: 'EVAL_WRITE',
    idempotent: true,
  })),
  {
    method: 'get',
    path: '/projects/{projectId}/evaluations/{taskId}/report',
    summary: '读取服务端指标、置信区间、Token 与费用',
    response: 'Report',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/evaluations/{taskId}/report/export',
    summary: '以 Markdown、Excel 或 PDF 下载评测报告',
    query: ['format'],
    attachment: true,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/evaluations/{taskId}/report/samples/export',
    summary: '流式下载完整预测与评分 JSONL',
    optionalQuery: ['sutId'],
    attachment: 'application/x-ndjson',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/evaluations/{taskId}/badcases',
    summary: '分页读取难例及真实错误归因',
    response: 'Badcase',
    paged: true,
    optionalQuery: ['category', 'threshold'],
  },
  {
    method: 'get',
    path: '/projects/{projectId}/evaluations/{taskId}/badcases/clusters',
    optionalQuery: ['threshold'],
    summary: '统计 latest 观测的难例错误标签',
    response: 'BadcaseCluster',
    array: true,
  },
  {
    method: 'post',
    path: '/projects/{projectId}/evaluations/{taskId}/feedback',
    summary: '将难例回流为新 DatasetVersion 并记录血缘',
    response: 'DatasetVersion',
    body: 'Feedback',
    permission: 'DATASET_WRITE',
    idempotent: true,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/evaluations/{taskId}/answer-quality',
    summary: '分页读取已完成版本的作答状态、自动通过标记与当前答案最新复核',
    response: 'AnswerQuality',
    paged: { defaultSize: 50, maxSize: 50, searchable: false },
    query: ['sutId'],
  },
  {
    method: 'get',
    path: '/projects/{projectId}/evaluations/{taskId}/evidence',
    summary: '按被测版本与样本读取单题证据及复核历史',
    response: 'AnswerEvidence',
    query: ['sutId', 'sampleId'],
  },
  {
    method: 'post',
    path: '/projects/{projectId}/evaluations/{taskId}/evidence/reviews',
    summary: '按答案指纹追加人工复核，保留自动评分',
    response: 'AnswerEvidence',
    body: 'AnswerReview',
    permission: 'ARENA_REVIEW',
    query: ['sutId', 'sampleId'],
    idempotent: true,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/evaluations/{taskId}/comparison',
    summary: '校验同套件与样本口径后返回整体摘要和分页差异',
    response: 'Comparison',
    query: ['baselineTaskId'],
    optionalQuery: ['baselineSutId', 'candidateSutId', 'metric', 'page', 'pageSize'],
  },
  {
    method: 'get',
    path: '/projects/{projectId}/leaderboard',
    summary: '按同一套件和抽样比例排名，默认全量，预检按比例独立展示',
    response: 'LeaderboardEntry',
    paged: true,
    optionalQuery: ['suiteId', 'order', 'samplingPercent'],
  },
  {
    method: 'get',
    path: '/projects/{projectId}/gates',
    summary: '分页读取门禁策略',
    response: 'Gate',
    paged: true,
  },
  {
    method: 'post',
    path: '/projects/{projectId}/gates',
    summary: '创建绝对阈值、基线回归与一票否决策略',
    response: 'Gate',
    body: 'CreateGate',
    permission: 'GATE_WRITE',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/gates/{policyId}',
    summary: '读取项目门禁策略详情',
    response: 'Gate',
  },
  {
    method: 'put',
    path: '/projects/{projectId}/gates/{policyId}',
    summary: '更新同套件的门禁配置并保留历史审计',
    response: 'Gate',
    body: 'CreateGate',
    permission: 'GATE_WRITE',
  },
  {
    method: 'post',
    path: '/projects/{projectId}/gates/{policyId}/evaluate',
    summary: '执行确定性判定并保存逐条原因与触发来源',
    response: 'GateResult',
    body: 'EvaluateGate',
    permission: 'GATE_WRITE',
    idempotent: true,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/gate-results',
    summary: '分页读取门禁审计记录',
    response: 'GateResult',
    paged: true,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/gate-results/{executionId}',
    summary: '读取项目门禁执行详情及审计来源',
    response: 'GateResult',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/gate-results/summary',
    summary: '返回近 14 个 UTC 自然日的通过数和门禁判定总数',
    response: 'GateSummary',
  },
  {
    method: 'post',
    path: '/projects/{projectId}/gates/{policyId}/webhooks/gitlab/{bindingId}',
    summary: '验证 GitLab CI 绑定并按审计标识回写合并请求评论',
    ci: 'gitlab',
    response: 'GateWebhook',
    body: 'EvaluateGate',
  },
  {
    method: 'post',
    path: '/projects/{projectId}/gates/{policyId}/webhooks/jenkins/{bindingId}',
    summary: '验证 Jenkins CI 签名并回写固定作业的构建描述',
    ci: 'jenkins',
    response: 'GateWebhook',
    body: 'EvaluateGate',
  },
  {
    method: 'post',
    path: '/projects/{projectId}/arena',
    summary: '将同一评测的两组真实预测加入人工盲测',
    body: 'ArenaCreate',
    response: 'ArenaCreated',
    permission: 'EVAL_WRITE',
    successStatus: 201,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/arena',
    summary: '读取指定评测的匿名仲裁队列',
    response: 'ArenaQueueItem',
    array: true,
    query: ['evaluationId'],
    permission: 'EVAL_WRITE',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/arena/next',
    summary: '分配匿名左右随机样本；无样本返回 JSON null，禁止返回模型标识',
    response: 'ArenaNext',
    permission: 'ARENA_REVIEW',
  },
  {
    method: 'post',
    path: '/projects/{projectId}/arena/{pairId}/votes',
    summary: '幂等提交未过期且属于当前评审员的盲测结果',
    body: 'ArenaVote',
    permission: 'ARENA_REVIEW',
    idempotent: true,
  },
  {
    method: 'post',
    path: '/projects/{projectId}/arena/{pairId}/close',
    summary: '仲裁或封箱已经到期的对比',
    response: 'ArenaResult',
    query: ['outcome'],
    permission: 'EVAL_WRITE',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/arena/{pairId}/result',
    summary: '读取已封箱后的评审结果',
    response: 'ArenaResult',
    permission: 'EVAL_WRITE',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/arena/calibration',
    summary: '计算已封箱样本的 Cohen Kappa',
    response: 'ArenaCalibration',
    query: ['evaluationId'],
    permission: 'EVAL_WRITE',
  },
  {
    method: 'get',
    path: '/projects/{projectId}/plugins',
    summary: '分页读取项目已授权插件及 JSON Schema',
    response: 'Plugin',
    paged: true,
  },
  {
    method: 'get',
    path: '/projects/{projectId}/members',
    summary: '分页读取项目成员',
    response: 'Member',
    paged: true,
  },
  {
    method: 'post',
    path: '/projects/{projectId}/members',
    summary: '添加组织成员及项目角色',
    response: 'Member',
    body: 'InviteMember',
    permission: 'PROJECT_MANAGE',
  },
];

const extras = {
  Login: z.object({ username: z.string().min(1), password: z.string().min(1) }),
  EmptyRequest: z.object({}),
  SutTest: z.object({
    reachable: z.boolean(),
    latencyMs: z.number().nonnegative(),
    message: z.string(),
  }),
  InferenceRun: z.object({
    name: z.string().trim().min(1).max(200),
    targetId: z.string().regex(/^[A-Za-z0-9_-]{1,128}$/),
    datasetId: z.string().regex(/^[A-Za-z0-9_-]{1,128}$/),
    datasetVersionId: z.string().regex(/^[A-Za-z0-9_-]{1,128}$/),
    previewPercent: z.number().int().min(5).max(10).optional(),
    concurrency: z.number().int().min(1).max(32).default(8),
    tokenBudget: z.number().int().positive(),
    performanceMode: z.boolean().optional(),
    repeatN: z.number().int().min(1).max(10).optional(),
    commitSha: z
      .string()
      .regex(/^([a-f0-9]{40}|[a-f0-9]{64})$/)
      .optional(),
  }),
  EvaluateGate: z.object({
    taskId: z.string().min(1),
    sutId: z.string().min(1).optional(),
    commitSha: z.string().regex(/^([a-f0-9]{40}|[a-f0-9]{64})$/),
    mrId: z
      .string()
      .regex(/^[1-9][0-9]{0,17}$/)
      .optional(),
    pipelineUrl: z.url({ protocol: /^https?$/ }).optional(),
    buildNumber: z
      .string()
      .regex(/^[1-9][0-9]{0,17}$/)
      .optional(),
  }),
  GateWebhook: z.object({
    execution: schemas.GateResult,
    markdown: z.string(),
    published: z.boolean(),
  }),
  ArenaNext: schemas.ArenaPair.nullable(),
  ArenaCreated: z.object({ created: z.number().int().min(0) }),
  Rubric: z.object({
    id: z.string().regex(/^[A-Za-z0-9._-]{1,80}$/),
    version: z.string().regex(/^[A-Za-z0-9._-]{1,32}$/),
    name: z.string().trim().min(1).max(100),
    instructions: z.string().trim().min(1).max(4000),
  }),
  InviteMember: schemas.MemberWrite,
  ImportDataset: z.object({
    version: z.string().regex(/^[A-Za-z0-9][A-Za-z0-9._-]{0,79}$/),
    split: z.enum(['TRAIN', 'EVAL', 'GOLD']),
    parentVersionId: z.string().optional(),
    contract: z.string().max(65536).optional(),
  }),
};

const components: Record<string, unknown> = {};

for (const [name, schema] of Object.entries({ ...schemas, ...extras })) {
  const { $schema, ...json } = z.toJSONSchema(schema, { io: 'input' });
  components[name] = json;
}

const ref = (name: string) => ({ $ref: `#/components/schemas/${name}` });

const paths: Record<string, Record<string, unknown>> = {};

for (const operation of operations) {
  const parameters: unknown[] = [...operation.path.matchAll(/\{(\w+)\}/g)].map((match) => ({
    in: 'path',
    name: match[1],
    required: true,
    schema: { type: 'string', minLength: 1 },
    description:
      match[1] === 'projectId'
        ? '服务端必须校验项目归属与 RBAC，禁止信任前端隐藏状态'
        : '必须属于当前项目的资源 ID',
  }));
  if (operation.paged) {
    const paging =
      operation.paged === true
        ? { defaultSize: 20, maxSize: 100, searchable: true }
        : operation.paged;
    for (const [name, value] of [
      ['page', 1],
      ['pageSize', paging.defaultSize],
    ] as const) {
      parameters.push({
        in: 'query',
        name,
        schema: {
          type: 'integer',
          minimum: 1,
          ...(name === 'pageSize' ? { maximum: paging.maxSize } : {}),
          default: value,
        },
      });
    }
    if (paging.searchable) {
      parameters.push({
        in: 'query',
        name: 'query',
        schema: { type: 'string' },
        description: '按名称或相关资源名搜索',
      });
    }
  }
  for (const name of operation.query || []) {
    parameters.push({
      in: 'query',
      name,
      required: true,
      schema: { type: 'string', minLength: 1 },
    });
  }
  for (const name of operation.optionalQuery || []) {
    parameters.push({
      in: 'query',
      name,
      schema:
        name === 'status'
          ? {
              type: 'string',
              enum: ['QUEUED', 'PENDING', 'RUNNING', 'PAUSED', 'SUCCEEDED', 'FAILED', 'CANCELLED'],
            }
          : name === 'windowDays'
            ? { type: 'integer', minimum: 1, maximum: 365, default: 30 }
            : name === 'performanceOnly'
              ? { type: 'boolean', default: false }
              : name === 'threshold'
                ? { type: 'number', exclusiveMinimum: 0, maximum: 1, default: 0.6 }
                : name === 'samplingPercent' && operation.path.endsWith('/trends')
                  ? { type: 'integer', minimum: 1, maximum: 100 }
                  : name === 'samplingPercent'
                    ? { type: 'integer', minimum: 1, maximum: 100, default: 100 }
                    : ['page', 'pageSize'].includes(name)
                      ? { type: 'integer', minimum: 1 }
                      : { type: 'string' },
    });
  }
  if (operation.idempotent) {
    parameters.push({
      in: 'header',
      name: 'Idempotency-Key',
      required: true,
      schema: { type: 'string', minLength: 1 },
      description:
        '以项目、当前主体、接口与请求体为作用域；重复请求返回相同结果；同键不同请求体返回 409',
    });
  }
  const ciHeaders =
    operation.ci === 'gitlab'
      ? ['webhook-id', 'webhook-timestamp', 'X-Gitlab-Event-UUID']
      : operation.ci === 'jenkins'
        ? ['X-Hub-Delivery', 'X-Hub-Timestamp']
        : [];
  for (const name of ciHeaders) {
    parameters.push({
      in: 'header',
      name,
      required: operation.ci === 'jenkins',
      schema: { type: 'string' },
    });
  }
  const resolveResponseSchema = () => {
    if (operation.response) {
      if (operation.array) {
        return { type: 'array', items: ref(operation.response) };
      } else if (operation.paged) {
        return {
          type: 'object',
          required: ['items', 'total', 'page', 'pageSize'],
          properties: {
            items: { type: 'array', items: ref(operation.response) },
            total: { type: 'integer', minimum: 0 },
            page: { type: 'integer', minimum: 1 },
            pageSize: { type: 'integer', minimum: 1 },
          },
        };
      } else {
        return ref(operation.response);
      }
    } else {
      return undefined;
    }
  };

  const responseSchema = resolveResponseSchema();
  const responses: Record<string, unknown> = {
    [operation.successStatus ?? (operation.response || operation.attachment ? 200 : 204)]: {
      description: operation.attachment
        ? '报告附件。'
        : '成功。直接返回 JSON，不套额外 data/code 包装。',
      ...(operation.attachment
        ? {
            content: Object.fromEntries(
              (operation.attachment === true
                ? [
                    'text/markdown',
                    'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
                    'application/pdf',
                  ]
                : [operation.attachment]
              ).map((mime) => [mime, { schema: { type: 'string', format: 'binary' } }]),
            ),
          }
        : responseSchema
          ? { content: { 'application/json': { schema: responseSchema } } }
          : {}),
    },
  };
  for (const [code, description] of Object.entries({
    400: '请求无效',
    401: '会话无效',
    403: '权限不足',
    404: '资源不存在',
    409: '版本冲突或请求重复',
    413: '上传文件超过 100 MiB 限制',
    422: '领域约束校验失败',
    429: '配额或速率限制',
    500: '服务错误',
    503: '依赖不可用',
  })) {
    responses[code] = { description, content: { 'application/json': { schema: ref('ApiError') } } };
  }
  const entry: Record<string, unknown> = {
    summary: operation.summary,
    operationId: `${operation.method}_${operation.path.replace(/[^a-zA-Z0-9]+/g, '_')}`,
    tags: [operation.path.split('/')[operation.path.startsWith('/projects/{') ? 3 : 1]],
    security: operation.sdkToken
      ? [{ sdkApiToken: [], csrfHeader: [] }]
      : operation.ci === 'gitlab'
        ? [{ gitlabWebhookToken: [] }, { gitlabWebhookSignature: [] }]
        : operation.ci === 'jenkins'
          ? [{ jenkinsWebhookSignature: [] }]
          : operation.anonymous
            ? operation.method === 'get'
              ? []
              : [{ csrfHeader: [] }]
            : [{ sessionCookie: [], ...(operation.method !== 'get' ? { csrfHeader: [] } : {}) }],
    ...(operation.permission ? { 'x-required-permission': operation.permission } : {}),
    parameters,
    responses,
  };
  if (operation.body) {
    entry.requestBody = {
      required: true,
      content: { 'application/json': { schema: ref(operation.body) } },
    };
  }
  if (operation.multipart) {
    entry.requestBody = {
      required: true,
      content: {
        'multipart/form-data': {
          schema: {
            allOf: [
              ref('ImportDataset'),
              {
                type: 'object',
                required: ['file'],
                properties: {
                  file: {
                    type: 'string',
                    format: 'binary',
                    description:
                      '真实数据文件，最大 100 MiB；服务端必须验证内容、解压限额、文件类型及分区隔离。',
                  },
                },
              },
            ],
          },
        },
      },
    };
  }
  (paths[operation.path] ||= {})[operation.method] = entry;
}

const spec = {
  openapi: '3.1.0',
  info: {
    title: '数据·评测中心控制面契约（前端先行）',
    version: '0.1.0',
    description:
      '数据·评测中心公开契约，覆盖 F1~F6。所有项目资源读写必须在服务层验证项目归属与 RBAC。无数据返回空列表，未知统计返回显式 null。凭证响应只含固定掩码和稳定引用。',
  },
  servers: [{ url: '/api/v1' }],
  paths,
  components: {
    schemas: components,
    securitySchemes: {
      sessionCookie: {
        type: 'apiKey',
        in: 'cookie',
        name: 'HUB_SESSION',
        description: 'Secure、HttpOnly、SameSite=Lax 会话；由登录接口设置。',
      },
      csrfHeader: {
        type: 'apiKey',
        in: 'header',
        name: 'X-XSRF-TOKEN',
        description:
          '从同源 XSRF-TOKEN Cookie 获取，服务端校验；GET /auth/me 即使返回 401 也必须初始化 CSRF Cookie，登录同样校验。',
      },
      gitlabWebhookToken: { type: 'apiKey', in: 'header', name: 'X-Gitlab-Token' },
      gitlabWebhookSignature: { type: 'apiKey', in: 'header', name: 'webhook-signature' },
      jenkinsWebhookSignature: { type: 'apiKey', in: 'header', name: 'X-Hub-Signature' },
      sdkApiToken: { type: 'http', scheme: 'bearer' },
    },
  },
};

const target = fileURLToPath(new URL('../../docs/api/openapi.json', import.meta.url));

const content = `${JSON.stringify(spec, null, 2)}\n`;

if (process.argv.includes('--check')) {
  if (readFileSync(target, 'utf8') !== content) {
    throw new Error('接口契约已变化，请运行 npm run api:export 并审阅变更。');
  }
  console.log('OpenAPI 与前端运行时契约一致。');
} else {
  writeFileSync(target, content);
  console.log(`已生成 ${operations.length} 个接口的 OpenAPI 契约。`);
}
