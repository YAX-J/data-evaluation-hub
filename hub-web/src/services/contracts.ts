import { z } from 'zod';

const id = z.string().min(1);

const count = z.number().int().nonnegative();

const timestamp = z.string().datetime({ offset: true });

export const permissionSchema = z.enum([
  'PROJECT_CREATE',
  'USER_MANAGE',
  'PROJECT_READ',
  'PROJECT_MANAGE',
  'DATASET_WRITE',
  'PIPELINE_WRITE',
  'EVAL_WRITE',
  'ARENA_REVIEW',
  'GATE_WRITE',
  'SUT_WRITE',
  'PLUGIN_MANAGE',
  'CREDENTIAL_MANAGE',
  'CREDENTIAL_USE',
]);

export const projectRoleSchema = z.enum(['PROJECT_ADMIN', 'DEVELOPER', 'EVALUATOR', 'VIEWER']);

export const sessionSchema = z.object({
  id,
  name: z.string(),
  email: z.string(),
  permissions: z.array(permissionSchema),
});

export const projectSchema = z.object({
  id,
  name: z.string(),
  description: z.string(),
  role: projectRoleSchema,
  permissions: z.array(permissionSchema),
  createdAt: timestamp,
});

export const page = <T extends z.ZodType>(schema: T) =>
  z.object({
    items: z.array(schema),
    total: count,
    page: z.number().int().positive(),
    pageSize: z.number().int().positive(),
  });

export const statusSchema = z.enum([
  'DRAFT',
  'PENDING',
  'QUEUED',
  'RUNNING',
  'PAUSED',
  'SUCCEEDED',
  'FAILED',
  'CANCELLED',
  'PUBLISHED',
  'PASSED',
  'BLOCKED',
  'ACTIVE',
  'DISABLED',
  'APPROVED',
  'REJECTED',
]);

export const datasetSchema = z.object({
  id,
  name: z.string(),
  description: z.string(),
  modality: z.enum(['TEXT', 'CHAT', 'IMAGE', 'AUDIO', 'VIDEO', 'STRUCTURED']),
  visibility: z.enum(['PRIVATE', 'SHARED', 'PUBLIC']),
  latestVersion: z.string().nullable(),
  sampleCount: count,
  updatedAt: timestamp,
});

export const privacyEvidenceKindSchema = z.enum(['OPERATOR_REDACTION', 'MANUAL_ATTESTATION']);

/** 版本已绑定的隐私证据摘要；没有证据时后端返回 null。 */
export const privacyEvidenceSchema = z.object({
  kind: privacyEvidenceKindSchema,
  operatorId: z.string().nullable(),
  operatorVersion: z.string().nullable(),
  redactedCount: count.nullable(),
  sourceTaskId: id.nullable(),
  contentHash: z
    .string()
    .regex(/^[a-f0-9]{64}$/)
    .nullable()
    .optional(),
  attestedBy: id.nullable(),
  attestedAt: timestamp.nullable(),
  reason: z.string().nullable(),
});

export const versionSchema = z.object({
  id,
  version: z.string(),
  contentHash: z.string().nullable(),
  status: statusSchema,
  sampleCount: count,
  splits: z.object({ TRAIN: count, EVAL: count, GOLD: count }),
  parentVersionIds: z.array(id),
  createdAt: timestamp,
  privacyStatus: z.enum(['PENDING', 'PASSED', 'FAILED']),
  leakageStatus: z.enum(['PENDING', 'PASSED', 'FAILED']),
  importComplete: z.boolean(),
  importTaskId: id.nullable(),
  privacyEvidence: privacyEvidenceSchema.nullable().optional(),
});

export const datasetReviewSchema = z.object({
  privacyPassed: z.boolean(),
  privacyEvidence: privacyEvidenceKindSchema,
  noSensitiveFieldsConfirmed: z.boolean().optional(),
  leakagePassed: z.boolean(),
  reason: z.string().trim().min(1).max(1000),
});

export const historicalPrivacyAttestationSchema = z.object({
  noSensitiveFieldsConfirmed: z.literal(true),
  reason: z.string().trim().min(1).max(1000),
});

export const leakageReportSchema = z.object({
  taskId: id,
  versionId: id,
  status: z.enum(['PENDING', 'PASSED', 'FAILED']),
  candidateCount: count,
  scannedCount: count,
  matchedCount: count,
  pollutionRate: z.number().min(0).max(1).nullable(),
  ngramSize: z.number().int().positive(),
  similarityThreshold: z.number().min(0).max(1),
  maxPollutionRate: z.number().min(0).max(1),
  baselineFingerprint: z.string(),
  createdAt: timestamp,
  completedAt: timestamp.nullable(),
});

export const leakageMatchSchema = z.object({
  id,
  trainingVersionId: id,
  trainingSampleId: id,
  method: z.string(),
  similarity: z.number().min(0).max(1),
});

export const sharingWriteSchema = z.object({
  versionId: id,
  targetVisibility: z.enum(['SHARED', 'PUBLIC']),
  reason: z.string().trim().min(1).max(1000),
});

export const sharingDecisionSchema = z.object({
  approved: z.boolean(),
  reason: z.string().trim().min(1).max(1000),
});

export const sharingRequestSchema = sharingWriteSchema.extend({
  id,
  datasetId: id,
  expectedVisibility: z.enum(['PRIVATE', 'SHARED', 'PUBLIC']),
  status: z.enum(['PENDING', 'APPROVED', 'REJECTED']),
  requestedBy: id,
  createdAt: timestamp,
});

export const sharedDatasetSchema = z.object({
  id,
  sourceProjectId: id,
  name: z.string(),
  description: z.string(),
  modality: z.string(),
  versionId: id,
  version: z.string(),
  sampleCount: count,
  visibility: z.enum(['SHARED', 'PUBLIC']),
});

export const datasetReferenceWriteSchema = z.object({
  sourceProjectId: id,
  sourceDatasetId: id,
  sourceVersionId: id,
});

export const datasetReferenceSchema = datasetReferenceWriteSchema.extend({
  id,
  createdAt: timestamp,
});

export const datasetRefSchema = z.object({
  name: z.string(),
  kind: z.enum(['BRANCH', 'TAG']),
  versionId: id,
});

export const datasetRefWriteSchema = z.object({
  name: z.string().regex(/^[A-Za-z0-9][A-Za-z0-9._-]{0,79}$/),
  versionId: id,
  expectedVersionId: id.nullable().optional(),
});

export const datasetDiffSchema = z.object({
  added: count,
  removed: count,
  changed: count,
  unchanged: count,
});

export const sampleSchema = z.object({
  id,
  modality: z.string(),
  split: z.enum(['TRAIN', 'EVAL', 'GOLD']),
  payload: z.record(z.string(), z.unknown()),
  tags: z.array(z.string()),
});

export const lineageSchema = z.object({
  nodes: z.array(
    z.object({
      id,
      label: z.string(),
      type: z.enum(['SOURCE', 'VERSION', 'PIPELINE', 'EVALUATION']),
    }),
  ),
  edges: z.array(
    z.object({
      id,
      source: id,
      target: id,
      operation: z.string(),
      runId: id,
      errorTags: z.array(z.string()).optional(),
    }),
  ),
});

export const sutCapabilitySchema = z.enum([
  'GENERATE',
  'STREAM',
  'LOGPROB',
  'TOOL_CALL',
  'STRUCTURED',
  'MULTIMODAL',
]);
export const templateSnapshotSchema = z.object({
  templateId: id,
  version: id,
  prompt: z.string().min(1).max(8192),
  variables: z.array(id).max(32),
  privateFields: z.array(id).max(64),
  extractor: z.enum(['PASSTHROUGH', 'REGEX', 'JSON_PATH', 'CODE_FENCE', 'LIST_ID']),
  expression: z.string().max(512).nullish(),
  source: id,
  license: id,
  checksum: z.string().regex(/^[a-f0-9]{64}$/),
  requiredCapabilities: z.array(sutCapabilitySchema),
});
export const taskTemplateSchema = z.object({
  snapshot: templateSnapshotSchema,
  published: z.boolean(),
  builtin: z.boolean(),
});
const templateRef = { taskTemplateId: id, taskTemplateVersion: id };
export const previewSchema = z.object({
  ...templateRef,
  payload: z.record(z.string(), z.unknown()),
});
const interval = { ciLow: z.number().nullable(), ciHigh: z.number().nullable() };
export const sliceMetricSchema = z.object({
  sutId: id,
  tag: id,
  metric: id,
  sampleCount: count,
  mean: z.number(),
  ...interval,
});
export const trendPointSchema = z.object({
  sutId: id,
  taskId: id,
  createdAt: timestamp,
  metric: id,
  value: z.number().nullable(),
  ...interval,
  p95: z.number().nullable(),
  costPerPrediction: z.number().nullable(),
  currency: z.string().nullish(),
  gateStatus: z.enum(['PASS', 'WARN', 'FAIL']).nullish(),
});
export const arenaRatingSchema = z.object({
  sutId: id,
  rating: z.number(),
  votes: count,
  ...interval,
});
export const pluginSchema = z.object({
  id,
  pluginId: id,
  sutCapabilities: z.array(sutCapabilitySchema).optional(),
  executionService: z.enum(['PIPELINE', 'EVAL_ENGINE']),
  capability: z.enum(['ROW', 'BATCH', 'POINTWISE', 'PAIRWISE', 'ADAPTER']),
  fingerprint: z.string().regex(/^[a-f0-9]{64}$/),
  revision: z.number().int().positive(),
  createdAt: timestamp,
  updatedAt: timestamp,
  name: z.string(),
  description: z.string(),
  version: z.string(),
  kind: z.enum(['OPERATOR', 'EVALUATOR', 'ADAPTER']),
  configSchema: z.record(z.string(), z.unknown()),
  status: z.enum(['ACTIVE', 'DISABLED']),
});

/** 已部署插件元信息与项目登记使用同一契约。 */
export const pluginDescriptorSchema = pluginSchema.omit({
  id: true,
  executionService: true,
  fingerprint: true,
  revision: true,
  createdAt: true,
  updatedAt: true,
  status: true,
});

export const pluginCatalogSchema = z.array(
  z.object({
    executionService: z.enum(['PIPELINE', 'EVAL_ENGINE']),
    descriptor: pluginDescriptorSchema,
    fingerprint: z.string().regex(/^[a-f0-9]{64}$/),
  }),
);

export const pluginRegisterSchema = z.object({
  executionService: z.enum(['PIPELINE', 'EVAL_ENGINE']),
  kind: z.enum(['OPERATOR', 'EVALUATOR', 'ADAPTER']),
  pluginId: id,
  version: id,
  fingerprint: z.string().regex(/^[a-f0-9]{64}$/),
});

export const resourceStatusSchema = z.object({
  status: z.enum(['ACTIVE', 'DISABLED']),
  expectedRevision: z.number().int().positive(),
});

export const revisionSchema = z.object({ expectedRevision: z.number().int().positive() });

export const pluginValidateSchema = z.object({
  parameters: z.record(z.string(), z.unknown()).meta({ writeOnly: true }),
});

export const schemaValidationSchema = z.object({
  valid: z.boolean(),
  violations: z.array(z.object({ path: z.string(), keyword: z.string() })),
});

export const credentialSchema = z.object({
  id,
  name: z.string(),
  description: z.string(),
  kind: z.enum(['API_KEY', 'BEARER_TOKEN', 'SECRET']),
  status: z.enum(['ACTIVE', 'DISABLED']),
  revision: z.number().int().positive(),
  mask: z.literal('********'),
  createdAt: timestamp,
  updatedAt: timestamp,
});

export const credentialWriteSchema = z.object({
  name: z.string().trim().min(1).max(100),
  description: z.string().max(1000),
  kind: z.enum(['API_KEY', 'BEARER_TOKEN', 'SECRET']),
  secret: z
    .string()
    .min(1)
    .max(8192)
    .refine((v) => v.trim().length > 0, '请输入秘密值')
    .meta({ writeOnly: true }),
  expectedRevision: z.number().int().nonnegative().optional(),
});

export const vaultStatusSchema = z.object({ enabled: z.boolean(), available: z.boolean() });

export const pipelineNodeSchema = z.object({
  id,
  pluginId: id
    .regex(/^[A-Za-z0-9_-]{1,128}$/)
    .describe(
      '本项目算子登记记录 ID（POST /plugins 返回的 id，通常为 UUID），不能填写运行时插件标识。',
    ),
  label: z.string(),
  position: z.object({ x: z.number(), y: z.number() }),
  config: z.record(z.string(), z.unknown()),
});

export const pipelineEdgeSchema = z.object({ id, source: id, target: id });

export const pipelineSchema = z.object({
  id,
  name: z.string(),
  description: z.string(),
  nodes: z.array(pipelineNodeSchema),
  edges: z.array(pipelineEdgeSchema),
  revision: z.number().int().positive(),
  updatedAt: timestamp,
});

export const runSchema = z.object({
  id,
  name: z.string(),
  status: statusSchema,
  progress: z.number().min(0).max(100),
  createdAt: timestamp,
  error: z.string().nullable(),
  outputVersionId: id.nullable(),
});

export const pipelineNodeMetricsSchema = z.object({
  nodeId: id,
  inputCount: count,
  outputCount: count,
  filteredCount: count,
  elapsedMillis: count,
  status: statusSchema,
  tokens: count.optional(),
});

export const pipelineRunSchema = runSchema.extend({
  taskId: id.nullable(),
  datasetId: id,
  nodes: z.array(pipelineNodeMetricsSchema),
});

export const pipelineRunRequestSchema = z.object({
  datasetId: id,
  datasetVersionId: id,
  storageBytes: z.number().int().positive().max(1073741824).optional(),
  tokenBudget: z.number().int().min(0).max(5000000).optional(),
});

export const pipelineDryRunSchema = z.object({
  samples: z.array(sampleSchema).max(100),
  nodes: z.array(pipelineNodeMetricsSchema),
});

export const taskSubmitSchema = z.object({
  type: z.enum(['EVALUATION', 'GATE_EVALUATION']),
  name: z.string().trim().min(1).max(200),
  payload: z.record(z.string(), z.unknown()),
  storageBytes: count,
  tokens: count,
});

export const taskRunSchema = runSchema.extend({
  type: z.enum(['LEAKAGE_SCAN', 'DATASET_IMPORT', 'PIPELINE', 'EVALUATION', 'GATE_EVALUATION']),
  priority: count,
  checkpoint: z.record(z.string(), z.unknown()),
  storageBytes: count,
  tokens: count,
  cost: z.number().nonnegative(),
  cancelRequested: z.boolean(),
  updatedAt: timestamp,
});

export const sutSchema = z.object({
  id,
  name: z.string(),
  version: z.string(),
  adapterId: id,
  endpoint: z.string(),
  credentialRef: z.string().nullable(),
  config: z.record(z.string(), z.unknown()),
  status: statusSchema,
  createdAt: timestamp,
});

export const suiteSchema = z.object({
  id,
  name: z.string(),
  datasetId: id,
  datasetVersionId: id,
  evaluatorIds: z.array(id),
  config: z.record(z.string(), z.unknown()),
  createdAt: timestamp,
});

export const evalTaskSchema = runSchema.extend({
  commitSha: z.string().nullish(),
  performanceMode: z.boolean().optional(),
  repeatN: z.number().int().min(1).max(10).optional(),
  tokenBudget: count.optional(),
  actualTokens: count.optional(),
  overageTokens: count.optional(),
  suiteId: id,
  sutIds: z.array(id),
  childStatuses: z.record(z.string(), statusSchema).optional(),
  cancellable: z.boolean().optional(),
  completedSamples: count,
  totalSamples: count,
});

export const evalSampleScoreSchema = z.object({
  sampleId: id,
  sutId: id,
  scores: z.record(z.string(), z.number().min(0).max(1)),
  reasons: z.record(z.string(), z.string()),
  errorCode: z.string().nullable(),
});

const verdict = z.enum(['CORRECT', 'INCORRECT', 'UNSURE']);

/** 分析页只读取题号、标注、作答状态和结论，正文按需在证据抽屉读取。 */
export const answerQualitySchema = z.object({
  sampleId: id,
  sampleHash: id,
  category: id.nullish(),
  answerable: z.boolean().nullish(),
  outcome: z.enum(['ANSWERED', 'REFUSED', 'ERROR', 'UNKNOWN']),
  passed: z.record(z.string(), z.boolean()),
  verdict: verdict.nullish(),
});
export type AnswerQuality = z.infer<typeof answerQualitySchema>;

export const answerReviewSchema = z.object({
  answerFingerprint: z.string().regex(/^[0-9a-f]{64}$/),
  verdict,
  containsFacts: z.boolean().optional(),
  comment: z.string().trim().min(1).max(1000),
});

export const evidenceSchema = z.object({
  sampleId: id,
  prompt: z.string(),
  answerable: z.boolean().nullish(),
  expectedAnswer: z.string(),
  refusals: z.array(z.string()),
  absentTitles: z.array(z.string()),
  sources: z.array(
    z.object({
      kind: z.string(),
      id: z.string(),
      version: z.string(),
      quotes: z.array(z.string()),
    }),
  ),
  answer: z.string(),
  doneReason: z.string(),
  evidenceSufficient: z.boolean().nullish(),
  citations: z.array(
    z.object({
      kind: z.string(),
      postId: z.string(),
      title: z.string(),
      version: z.string(),
      chunkIndex: z.string(),
      snippet: z.string(),
    }),
  ),
  scores: evalSampleScoreSchema.shape.scores,
  reasons: evalSampleScoreSchema.shape.reasons,
  errorCode: z.string(),
  answerFingerprint: answerReviewSchema.shape.answerFingerprint,
  reviews: z.array(
    z.object({
      reviewerId: id,
      verdict,
      containsFacts: z.boolean().nullish(),
      comment: z.string(),
      reviewedAt: timestamp,
    }),
  ),
});

export type AnswerEvidence = z.infer<typeof evidenceSchema>;
export type AnswerReview = z.infer<typeof answerReviewSchema>;

export const reportSchema = z.object({
  taskId: id,
  name: z.string(),
  generatedAt: timestamp,
  metrics: z.array(
    z.object({
      key: z.string(),
      name: z.string(),
      unit: z.string(),
      higherIsBetter: z.boolean(),
      values: z.array(
        z.object({
          sutId: id,
          sutName: z.string(),
          value: z.number(),
          ciLow: z.number().nullable(),
          ciHigh: z.number().nullable(),
        }),
      ),
    }),
  ),
  usage: z.object({
    inputTokens: count.nullable(),
    outputTokens: count.nullable(),
    cacheHitRate: z.number().min(0).max(1).nullable(),
    cost: z.number().nonnegative().nullable(),
    currency: z.string(),
  }),
});

export const badcaseSchema = z.object({
  id,
  sampleId: id,
  sutId: id,
  input: z.string(),
  expected: z.string().nullable(),
  actual: z.string(),
  reason: z.string(),
  category: z.string(),
  score: z.number().nullable(),
  feedbackDatasetVersionId: id.nullable(),
  feedback: z
    .object({
      sampleId: id,
      datasetId: id,
      versionId: id,
      version: z.string(),
      importTaskId: id,
      importStatus: statusSchema,
      error: z.string().nullish(),
      versionStatus: z.enum(['DRAFT', 'PUBLISHED']),
      retests: z.array(
        z.object({ taskId: id, suiteId: id, sutId: id, score: z.number().nullable() }),
      ),
    })
    .nullish(),
});

export type Badcase = z.infer<typeof badcaseSchema>;

export const badcaseClusterSchema = z.object({
  category: z.string(),
  label: z.string(),
  count,
});

export const comparisonSchema = z.object({
  pValue: z.number().min(0).max(1).nullish(),
  statisticallySignificant: z.boolean().nullish(),
  testMethod: z.enum(['MCNEMAR', 'PAIRED_BOOTSTRAP', 'INSUFFICIENT_SAMPLES']).optional(),
  improved: count,
  unchanged: count,
  regressed: count,
  baselineOnly: count,
  candidateOnly: count,
  unscored: count,
  page: z.number().int().positive(),
  pageSize: z.number().int().positive(),
  total: count,
  metric: z.string(),
  baselineSutId: id,
  candidateSutId: id,
  items: z.array(
    z.object({
      sampleId: id,
      baseline: z.string(),
      candidate: z.string(),
      baselineScore: z.number(),
      candidateScore: z.number(),
      delta: z.number(),
    }),
  ),
});

export const leaderboardSchema = z.object({
  rank: z.number().int().positive(),
  sutId: id,
  sutName: z.string(),
  version: z.string(),
  suiteName: z.string(),
  score: z.number(),
  cost: z.number().nonnegative().nullable(),
  currency: z.string(),
  efficiency: z.number().nonnegative().nullable(),
  evaluatedAt: timestamp,
  samplingPercent: z.number().int().min(1).max(100),
  sampleCount: z.number().int().positive(),
  scoredSamples: count,
  sampleFingerprint: z.string().min(1),
  cacheHits: count,
  cacheObservations: count,
});

export const gateRuleSchema = z.object({
  requireStatisticalSignificance: z.boolean().optional(),
  sliceTag: z.string().min(1).max(128).nullish(),
  metric: z.string().min(1),
  operator: z.enum(['GTE', 'LTE', 'EQ']),
  threshold: z.number(),
  maxRegression: z.number().nonnegative().nullable(),
  maxRegressionRatio: z.number().nonnegative().nullable(),
  hardBlocker: z.boolean(),
  higherIsBetter: z.boolean().nullable().optional(),
});

export const gateSchema = z.object({
  id,
  name: z.string(),
  suiteId: id,
  baselineTaskId: id.nullable(),
  baselineSutId: id.nullable().optional(),
  baselineMode: z.enum(['STATIC_TASK', 'LAST_PASSED_RELEASE']).optional(),
  baselineMissingBehavior: z.enum(['ABSOLUTE_ONLY_WITH_WARNING', 'BLOCK']),
  rules: z.array(gateRuleSchema).min(1),
  enabled: z.boolean(),
  updatedAt: timestamp,
});

export const gateResultSchema = z.object({
  id,
  policyId: id,
  taskId: id,
  sutId: id.nullable(),
  baselineTaskId: id.nullable(),
  status: z.enum(['PASS', 'FAIL', 'WARN']),
  evaluatedAt: timestamp,
  reasons: z.array(z.string()),
  ruleResults: z.array(
    z.object({
      ruleId: id,
      metric: id,
      status: z.enum(['PASS', 'FAIL', 'WARN']),
      reason: z.string(),
      currentValue: z.number().nullable(),
      pValue: z.number().nullish(),
      baselineValue: z.number().nullable(),
    }),
  ),
  badcaseSampleIds: z.array(z.string()),
  commitSha: z.string().nullable(),
  mrId: z.string().nullable(),
  pipelineUrl: z.url({ protocol: /^https?$/ }).nullable(),
});

export const arenaSchema = z.object({
  id,
  prompt: z.string(),
  left: z.string(),
  right: z.string(),
  dimensions: z.array(z.string()),
  expiresAt: timestamp,
});

/** 盲测工作项在仲裁队列中的生命周期状态。 */
export const arenaQueueStateSchema = z.enum(['OPEN', 'REVIEW', 'CLOSED']);

/** 匿名仲裁队列只暴露工作项元数据，不返回候选模型身份。 */
export const arenaQueueItemSchema = z.object({
  id: z.uuid(),
  state: arenaQueueStateSchema,
  votes: count,
  expiresAt: timestamp,
});

/** 人工仲裁可选择的最终结论；与后端固定候选顺序一致。 */
export const arenaOutcomeSchema = z.enum(['FIRST', 'SECOND', 'TIE', 'BOTH_BAD']);

/** 封箱后才允许读取的可识别结果。 */
export const arenaResultSchema = z.object({
  id: z.uuid(),
  firstSutId: id,
  secondSutId: id,
  outcome: arenaOutcomeSchema,
  votes: count,
  agreement: z.number().min(0).max(1),
  judgeOutcome: z.string().nullable(),
});

/** 人机一致性校准结果；样本不足时后端返回 kappa = null。 */
export const arenaCalibrationSchema = z.object({
  count,
  kappa: z.number().nullable(),
});

/** 难例回流请求必须使用当前项目的真实样本与目标数据集。 */
export const feedbackWriteSchema = z.object({
  threshold: z.number().positive().max(1).optional(),
  sampleIds: z.array(id).min(1).max(40),
  datasetId: id,
});

/** 概览任务摘要只暴露控制面自有任务字段，评测专属字段不在此处伪造。 */
export const overviewTaskSchema = z.object({
  id,
  name: z.string(),
  type: z.string(),
  status: statusSchema,
  progress: count,
  createdAt: timestamp,
});

/** 概览动态来自项目审计事件，审计事件本身没有执行状态。 */
export const activitySchema = z.object({
  id,
  title: z.string(),
  type: z.string(),
  createdAt: timestamp,
});

/** 管理员实时快照。未知积压、空窗口时长和失败率必须与零区分。 */
export const projectOperationsSchema = z.object({
  tasks: z.object({
    queued: count,
    oldestWaitSeconds: count,
    expiredLeases: count,
    finished: count,
    failed: count,
    p95DurationSeconds: count.nullable(),
    overageTokens: count,
    feedbackFailures: count,
  }),
  failureRate: z.number().min(0).max(1).nullable(),
  pendingAnalytics: count.nullable(),
  alerts: z.array(z.string().min(1)),
});
export type ProjectOperations = z.infer<typeof projectOperationsSchema>;

export const overviewSchema = z.object({
  datasetCount: count,
  sampleCount: count,
  versionCount: count,
  runningTaskCount: count,
  completedTaskCount: count,
  gatePassRate: z.number().min(0).max(1).nullable(),
  gateStatsAvailable: z.boolean().optional(),
  gateDecisionCount: count.optional(),
  recentTasks: z.array(overviewTaskSchema),
  recentTasksAvailable: z.boolean().optional(),
  activities: z.array(activitySchema),
  trend: z.array(z.object({ date: z.string(), completed: count, failed: count })),
});

export const healthSchema = z.object({
  status: z.enum(['UP', 'DEGRADED', 'DOWN']),
  version: z.string(),
  components: z.array(
    z.object({
      name: z.string(),
      status: z.enum(['UP', 'DOWN', 'UNKNOWN']),
      detail: z.string().nullable(),
    }),
  ),
});

export const memberSchema = z.object({
  id,
  name: z.string(),
  email: z.string(),
  role: projectRoleSchema,
});

// 配额计数必须在 JavaScript 安全整数范围内，避免大整数被静默舍入后重新提交。
const safeCount = z.number().int().nonnegative().max(Number.MAX_SAFE_INTEGER);

export const quotaWriteSchema = z.object({
  storageLimitBytes: safeCount,
  monthlyTokenLimit: safeCount,
});

export const quotaSchema = quotaWriteSchema.extend({
  storageUsedBytes: safeCount,
  storageReservedBytes: safeCount,
  monthlyTokensUsed: safeCount,
  monthlyTokensReserved: safeCount,
  month: z.string().regex(/^\d{4}-\d{2}$/),
});

export const auditEventSchema = z.object({
  id,
  projectId: id,
  subjectId: id,
  action: z.string(),
  resourceId: id,
  createdAt: timestamp,
});

export const memberWriteSchema = z.object({ email: z.email().max(200), role: projectRoleSchema });

export const memberRoleWriteSchema = z.object({ role: projectRoleSchema });

export const registrationEnabledSchema = z.boolean();
export const registrationInviteRequestSchema = z.object({ email: z.email().max(200) });
export const registrationInviteSchema = z.object({
  email: z.email(),
  code: z.string().regex(/^[A-Za-z0-9_-]{43}$/),
  expiresAt: timestamp,
});

export const registerSchema = z.object({
  username: z.string().regex(/^[A-Za-z0-9_.@-]{3,100}$/),
  name: z.string().trim().min(1).max(100),
  email: z.email().max(200),
  password: z
    .string()
    .min(12)
    .max(72)
    .refine(
      (value) => new TextEncoder().encode(value).length <= 72,
      '密码 UTF-8 长度不能超过 72 字节',
    ),
  invitationCode: z.string().regex(/^[A-Za-z0-9_-]{43}$/),
});

export const createUserSchema = registerSchema
  .omit({ invitationCode: true })
  .extend({ projectCreator: z.boolean() });

export const errorSchema = z.object({
  code: z.string(),
  message: z.string(),
  traceId: z.string().optional(),
});

export const createProjectSchema = z.object({
  name: z.string().trim().min(1).max(80),
  description: z.string().max(1000),
});

export const createDatasetSchema = z.object({
  name: z.string().trim().min(1).max(80),
  description: z.string().max(1000),
  modality: datasetSchema.shape.modality,
});

export const createSutSchema = sutSchema
  .pick({
    name: true,
    version: true,
    adapterId: true,
    endpoint: true,
    credentialRef: true,
    config: true,
  })
  .extend({
    name: z.string().trim().min(1),
    version: id,
    endpoint: z
      .url()
      .refine((v) => /^(https?|grpcs?):\/\//i.test(v), '使用 HTTP(S) 或 gRPC(S) 地址'),
    credentialRef: z.string().trim().min(1).optional(),
  });

export const agentSandboxPlanRequestSchema = z.object({
  name: z.string().regex(/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/),
  repoUrl: z.string().trim().min(1).max(512),
  commitSha: z.string().regex(/^[0-9a-f]{40}$/),
  entryType: z.enum(['http', 'python-callable', 'cli']).default('python-callable'),
  entry: z.string().trim().min(1).max(512),
  hostPort: z.number().int().min(1024).max(65535).default(18090),
  upstreamUrl: z.string().trim().min(1).max(512),
  model: z.string().trim().min(1).max(128),
  maxCallsPerSample: z.number().int().min(1).max(100).default(15),
  maxTokensPerSample: z.number().int().min(64).max(500000).default(32000),
  cpus: z.number().min(0.25).max(16).default(2),
  memoryMb: z.number().int().min(256).max(16384).default(2048),
  sampleTimeoutSeconds: z.number().int().min(1).max(600).default(120),
  ociRuntime: z.enum(['default', 'runsc']).default('default'),
});

export const agentSandboxPlanSchema = z.object({
  manifestYaml: z.string().min(1),
  launchCommand: z.string().min(1),
  privateOriginFlag: z.string().min(1),
  sutRegistration: createSutSchema.extend({
    credentialRef: z.string().trim().min(1).nullish(),
  }),
});

export const createSuiteSchema = suiteSchema.omit({ id: true, createdAt: true }).extend({
  name: z.string().trim().min(1),
  evaluatorIds: z.array(id).min(1),
  taskTemplateId: id.optional(),
  taskTemplateVersion: id.optional(),
  sutIds: z.array(id).max(8).optional(),
});

export const createPipelineSchema = pipelineSchema
  .omit({ id: true, updatedAt: true, revision: true })
  .extend({
    name: z.string().trim().min(1).max(200),
    nodes: z.array(pipelineNodeSchema).min(1).max(32),
    edges: z.array(pipelineEdgeSchema).max(128),
    expectedRevision: z.number().int().positive().optional(),
  });

export const createGateSchema = gateSchema
  .omit({ id: true, updatedAt: true })
  .extend({ name: z.string().trim().min(1) });

export const createEvalSchema = z.object({
  name: z.string().trim().min(1),
  suiteId: id,
  sutIds: z.array(id).min(1).max(8),
  concurrency: z.number().int().min(1).max(32),
  samplingRate: z.number().min(0.01).max(1),
  tokenBudget: z.number().int().positive(),
  performanceMode: z.boolean().optional(),
  repeatN: z.number().int().min(1).max(10).optional(),
  commitSha: z
    .string()
    .regex(/^([a-f0-9]{40}|[a-f0-9]{64})$/)
    .optional(),
});

export const arenaCreateSchema = z.object({
  evaluationId: id,
  firstSutId: id,
  secondSutId: id,
  count: z.number().int().min(1).max(100).optional(),
  votesRequired: z.number().int().min(2).max(10).optional(),
  ttlMinutes: z.number().int().min(5).max(10080).optional(),
  dimensions: z.array(z.string().min(1).max(40)).max(8).optional(),
  autoJudge: z.boolean().optional(),
});

export const voteSchema = z.object({
  preference: z.enum(['LEFT', 'RIGHT', 'TIE', 'BOTH_BAD']),
  reason: z.string().max(4000),
  scores: z.record(z.string(), z.number().int().min(1).max(5)),
});

export type Permission = z.infer<typeof permissionSchema>;

export type Project = z.infer<typeof projectSchema>;

export type Dataset = z.infer<typeof datasetSchema>;

export type DatasetVersion = z.infer<typeof versionSchema>;

export type Pipeline = z.infer<typeof pipelineSchema>;

export type Sut = z.infer<typeof sutSchema>;

export type AgentSandboxPlanRequest = z.infer<typeof agentSandboxPlanRequestSchema>;

export type AgentSandboxPlan = z.infer<typeof agentSandboxPlanSchema>;

export type Suite = z.infer<typeof suiteSchema>;

export type EvalTask = z.infer<typeof evalTaskSchema>;

export type Report = z.infer<typeof reportSchema>;

export type Gate = z.infer<typeof gateSchema>;

export type ArenaQueueItem = z.infer<typeof arenaQueueItemSchema>;

export type ArenaResult = z.infer<typeof arenaResultSchema>;

export type ArenaCalibration = z.infer<typeof arenaCalibrationSchema>;

export type Plugin = z.infer<typeof pluginSchema>;

export type Status = z.infer<typeof statusSchema>;

/** 项目角色，供界面文案字典与权限展示复用。 */
export type ProjectRole = z.infer<typeof projectRoleSchema>;

export type Page<T> = { items: T[]; total: number; page: number; pageSize: number };

export const schemas = {
  PluginCatalog: pluginCatalogSchema,
  PluginRegister: pluginRegisterSchema,
  PluginValidate: pluginValidateSchema,
  SchemaValidation: schemaValidationSchema,
  ResourceStatus: resourceStatusSchema,
  Revision: revisionSchema,
  Credential: credentialSchema,
  CredentialWrite: credentialWriteSchema,
  VaultStatus: vaultStatusSchema,
  Session: sessionSchema,
  Project: projectSchema,
  LeakageReport: leakageReportSchema.nullable(),
  LeakageMatch: leakageMatchSchema,
  SharingWrite: sharingWriteSchema,
  SharingRequest: sharingRequestSchema,
  SharingDecision: sharingDecisionSchema,
  SharedDataset: sharedDatasetSchema,
  DatasetReferenceWrite: datasetReferenceWriteSchema,
  DatasetReference: datasetReferenceSchema,
  Dataset: datasetSchema,
  DatasetVersion: versionSchema,
  DatasetReview: datasetReviewSchema,
  HistoricalPrivacyAttestation: historicalPrivacyAttestationSchema,
  DatasetRef: datasetRefSchema,
  DatasetRefWrite: datasetRefWriteSchema,
  DatasetDiff: datasetDiffSchema,
  TaskSubmit: taskSubmitSchema,
  TaskRun: taskRunSchema,
  Sample: sampleSchema,
  Lineage: lineageSchema,
  Plugin: pluginSchema,
  Pipeline: pipelineSchema,
  PipelineRun: pipelineRunSchema,
  PipelineRunWrite: pipelineRunRequestSchema,
  PipelineDryRun: pipelineDryRunSchema,
  Run: runSchema,
  Sut: sutSchema,
  Suite: suiteSchema,
  TaskTemplate: taskTemplateSchema,
  CreateTemplate: templateSnapshotSchema,
  TemplatePreview: previewSchema,
  Projection: z.record(z.string(), z.unknown()),
  SliceMetric: sliceMetricSchema,
  TrendPoint: trendPointSchema,
  ReEvaluate: z.object({ suiteId: id }),
  ArenaRating: arenaRatingSchema,
  EvalTask: evalTaskSchema,
  EvalSampleScore: evalSampleScoreSchema,
  AnswerEvidence: evidenceSchema,
  AnswerQuality: answerQualitySchema,
  AnswerReview: answerReviewSchema,
  Report: reportSchema,
  Badcase: badcaseSchema,
  BadcaseCluster: badcaseClusterSchema,
  Comparison: comparisonSchema,
  LeaderboardEntry: leaderboardSchema,
  Gate: gateSchema,
  GateResult: gateResultSchema,
  ArenaPair: arenaSchema,
  ArenaCreate: arenaCreateSchema,
  ArenaQueueItem: arenaQueueItemSchema,
  ArenaResult: arenaResultSchema,
  ArenaCalibration: arenaCalibrationSchema,
  Feedback: feedbackWriteSchema,
  Overview: overviewSchema,
  ProjectOperations: projectOperationsSchema,
  AnalyticsBacklog: count,
  GateSummary: z.object({ passed: count, total: count }),
  Health: healthSchema,
  Member: memberSchema,
  MemberWrite: memberWriteSchema,
  MemberRoleWrite: memberRoleWriteSchema,
  Quota: quotaSchema,
  QuotaWrite: quotaWriteSchema,
  AuditEvent: auditEventSchema,
  CreateUser: createUserSchema,
  Register: registerSchema,
  RegistrationEnabled: registrationEnabledSchema,
  RegistrationInviteRequest: registrationInviteRequestSchema,
  RegistrationInvite: registrationInviteSchema,
  ApiError: errorSchema,
  CreateProject: createProjectSchema,
  CreateDataset: createDatasetSchema,
  CreateSut: createSutSchema,
  AgentSandboxPlanRequest: agentSandboxPlanRequestSchema,
  AgentSandboxPlan: agentSandboxPlanSchema,
  CreateSuite: createSuiteSchema,
  SavePipeline: createPipelineSchema,
  CreateGate: createGateSchema,
  CreateEval: createEvalSchema,
  ArenaVote: voteSchema,
};
