import { randomUuid } from '../lib/uuid';
import { z } from 'zod';
import * as c from './contracts';
import { API_BASE, json, projectPath, request, search, segment } from './http';

export const api = {
  pluginCatalog: (p: string, signal?: AbortSignal) =>
    request(projectPath(p, '/plugin-catalog'), c.pluginCatalogSchema, { signal }),
  registerPlugin: (p: string, values: z.infer<typeof c.pluginRegisterSchema>) =>
    request(projectPath(p, '/plugins'), c.pluginSchema, json(c.pluginRegisterSchema.parse(values))),
  pluginStatus: (p: string, id: string, values: z.infer<typeof c.resourceStatusSchema>) =>
    request(
      projectPath(p, `/plugins/${segment(id)}/status`),
      c.pluginSchema,
      json(c.resourceStatusSchema.parse(values), 'PUT'),
    ),
  validatePlugin: (p: string, id: string, parameters: Record<string, unknown>) =>
    request(
      projectPath(p, `/plugins/${segment(id)}/validate`),
      c.schemaValidationSchema,
      json({ parameters }),
    ),
  credentials: (p: string, page: number, query: string, signal?: AbortSignal, pageSize = 20) =>
    request(
      projectPath(p, `/credentials${search({ page, pageSize, query })}`),
      c.page(c.credentialSchema),
      { signal },
    ),
  vaultStatus: (p: string, signal?: AbortSignal) =>
    request(projectPath(p, '/credentials/status'), c.vaultStatusSchema, { signal }),
  createCredential: (p: string, values: z.infer<typeof c.credentialWriteSchema>) =>
    request(
      projectPath(p, '/credentials'),
      c.credentialSchema,
      json(c.credentialWriteSchema.parse(values)),
    ),
  replaceCredential: (p: string, id: string, values: z.infer<typeof c.credentialWriteSchema>) =>
    request(
      projectPath(p, `/credentials/${segment(id)}`),
      c.credentialSchema,
      json(c.credentialWriteSchema.parse(values), 'PUT'),
    ),
  credentialStatus: (p: string, id: string, values: z.infer<typeof c.resourceStatusSchema>) =>
    request(
      projectPath(p, `/credentials/${segment(id)}/status`),
      c.credentialSchema,
      json(c.resourceStatusSchema.parse(values), 'PUT'),
    ),
  rewrapCredential: (p: string, id: string, expectedRevision: number) =>
    request(
      projectPath(p, `/credentials/${segment(id)}/rewrap`),
      c.credentialSchema,
      json({ expectedRevision }),
    ),
  me: (signal?: AbortSignal) => request('/auth/me', c.sessionSchema, { signal }),
  registrationEnabled: (signal?: AbortSignal) =>
    request('/auth/registration', c.registrationEnabledSchema, { signal }),
  register: (values: z.infer<typeof c.registerSchema>) =>
    request('/auth/register', c.sessionSchema, json(c.registerSchema.parse(values))),
  issueRegistrationInvite: (values: z.infer<typeof c.registrationInviteRequestSchema>) =>
    request('/users/registration-invitations', c.registrationInviteSchema, json(values)),
  login: (values: { username: string; password: string }) =>
    request('/auth/login', c.sessionSchema, json(values)),
  logout: () => request('/auth/logout', z.void(), { method: 'POST' }),
  health: (signal?: AbortSignal) => request('/health', c.healthSchema, { signal }),
  projects: (page: number, query: string, signal?: AbortSignal) =>
    request(`/projects${search({ page, pageSize: 100, query })}`, c.page(c.projectSchema), {
      signal,
    }),
  createProject: (values: z.infer<typeof c.createProjectSchema>) =>
    request('/projects', c.projectSchema, json(c.createProjectSchema.parse(values))),
  project: (p: string, signal?: AbortSignal) =>
    request(projectPath(p, ''), c.projectSchema, { signal }),
  updateProject: (p: string, values: z.infer<typeof c.createProjectSchema>) =>
    request(projectPath(p, ''), c.projectSchema, json(c.createProjectSchema.parse(values), 'PUT')),
  archiveProject: (p: string) => request(projectPath(p, ''), z.void(), { method: 'DELETE' }),
  createUser: (values: z.infer<typeof c.createUserSchema>) =>
    request('/users', c.sessionSchema, json(c.createUserSchema.parse(values))),
  quota: (p: string, signal?: AbortSignal) =>
    request(projectPath(p, '/quota'), c.quotaSchema, { signal }),
  updateQuota: (p: string, values: z.infer<typeof c.quotaWriteSchema>) =>
    request(projectPath(p, '/quota'), c.quotaSchema, json(c.quotaWriteSchema.parse(values), 'PUT')),
  audits: (p: string, page: number, signal?: AbortSignal) =>
    request(
      projectPath(p, `/audit-events${search({ page, pageSize: 20 })}`),
      c.page(c.auditEventSchema),
      { signal },
    ),
  operations: (p: string, signal?: AbortSignal) =>
    request(projectPath(p, '/operations'), c.projectOperationsSchema, { signal }),
  overview: (p: string, signal?: AbortSignal) =>
    request(projectPath(p, '/overview'), c.overviewSchema, { signal }),
  scanLeakage: (p: string, d: string, v: string) =>
    request(
      projectPath(p, `/datasets/${segment(d)}/versions/${segment(v)}/leakage-scans`),
      c.taskRunSchema,
      { ...json({}), headers: { 'Idempotency-Key': randomUuid() } },
    ),
  leakageReport: (p: string, d: string, v: string, signal?: AbortSignal) =>
    request(
      projectPath(p, `/datasets/${segment(d)}/versions/${segment(v)}/leakage-scans`),
      c.leakageReportSchema.nullable(),
      { signal },
    ),
  leakageMatches: (
    p: string,
    d: string,
    v: string,
    task: string,
    page: number,
    signal?: AbortSignal,
  ) =>
    request(
      projectPath(
        p,
        `/datasets/${segment(d)}/versions/${segment(v)}/leakage-scans/${segment(task)}/matches${search({ page, pageSize: 20 })}`,
      ),
      c.page(c.leakageMatchSchema),
      { signal },
    ),
  persistentTask: (p: string, task: string, signal?: AbortSignal) =>
    request(projectPath(p, `/tasks/${segment(task)}`), c.taskRunSchema, { signal }),
  cancelPersistentTask: (p: string, task: string) =>
    request(projectPath(p, `/tasks/${segment(task)}/cancel`), c.taskRunSchema, json({})),
  sharingRequests: (p: string, d: string, signal?: AbortSignal) =>
    request(
      projectPath(p, `/datasets/${segment(d)}/sharing-requests`),
      z.array(c.sharingRequestSchema),
      { signal },
    ),
  requestSharing: (p: string, d: string, values: z.infer<typeof c.sharingWriteSchema>) =>
    request(projectPath(p, `/datasets/${segment(d)}/sharing-requests`), c.sharingRequestSchema, {
      ...json(c.sharingWriteSchema.parse(values)),
      headers: { 'Idempotency-Key': randomUuid() },
    }),
  decideSharing: (
    p: string,
    d: string,
    id: string,
    values: z.infer<typeof c.sharingDecisionSchema>,
  ) =>
    request(
      projectPath(p, `/datasets/${segment(d)}/sharing-requests/${segment(id)}/decision`),
      c.sharingRequestSchema,
      json(c.sharingDecisionSchema.parse(values)),
    ),
  revokeSharing: (p: string, d: string) =>
    request(projectPath(p, `/datasets/${segment(d)}/sharing/revoke`), z.undefined(), json({})),
  sharedDatasets: (p: string, page: number, query: string, signal?: AbortSignal, pageSize = 20) =>
    request(
      projectPath(p, `/shared-datasets${search({ page, pageSize, query })}`),
      c.page(c.sharedDatasetSchema),
      { signal },
    ),
  createDatasetReference: (p: string, values: z.infer<typeof c.datasetReferenceWriteSchema>) =>
    request(projectPath(p, '/dataset-references'), c.datasetReferenceSchema, {
      ...json(c.datasetReferenceWriteSchema.parse(values)),
      headers: { 'Idempotency-Key': randomUuid() },
    }),
  readonlyReferences: (p: string, page: number, signal?: AbortSignal) =>
    request(
      projectPath(p, `/dataset-references${search({ page, pageSize: 20 })}`),
      c.page(c.datasetReferenceSchema),
      { signal },
    ),
  referencedSamples: (p: string, id: string, page: number, signal?: AbortSignal) =>
    request(
      projectPath(p, `/dataset-references/${segment(id)}/samples${search({ page, pageSize: 10 })}`),
      c.page(c.sampleSchema),
      { signal },
    ),
  datasets: (p: string, page: number, query: string, signal?: AbortSignal, pageSize = 20) =>
    request(
      projectPath(p, `/datasets${search({ page, pageSize, query })}`),
      c.page(c.datasetSchema),
      { signal },
    ),
  createDataset: (p: string, values: z.infer<typeof c.createDatasetSchema>) =>
    request(
      projectPath(p, '/datasets'),
      c.datasetSchema,
      json(c.createDatasetSchema.parse(values)),
    ),
  dataset: (p: string, d: string, signal?: AbortSignal) =>
    request(projectPath(p, `/datasets/${segment(d)}`), c.datasetSchema, { signal }),
  versions: (p: string, d: string, page: number, signal?: AbortSignal, query = '') =>
    request(
      projectPath(p, `/datasets/${segment(d)}/versions${search({ page, pageSize: 20, query })}`),
      c.page(c.versionSchema),
      { signal },
    ),
  version: (p: string, d: string, id: string, signal?: AbortSignal) =>
    request(projectPath(p, `/datasets/${segment(d)}/versions/${segment(id)}`), c.versionSchema, {
      signal,
    }),
  importDataset: (p: string, d: string, body: FormData, key: string = randomUuid()) =>
    request(projectPath(p, `/datasets/${segment(d)}/imports`), c.taskRunSchema, {
      method: 'POST',
      body,
      headers: { 'Idempotency-Key': key },
    }),
  importRun: (p: string, d: string, run: string, signal?: AbortSignal) =>
    request(projectPath(p, `/datasets/${segment(d)}/imports/${segment(run)}`), c.taskRunSchema, {
      signal,
    }),
  cancelImport: (p: string, d: string, run: string) =>
    request(
      projectPath(p, `/datasets/${segment(d)}/imports/${segment(run)}/cancel`),
      c.taskRunSchema,
      json({}),
    ),
  reviewVersion: (p: string, d: string, v: string, body: z.infer<typeof c.datasetReviewSchema>) =>
    request(
      projectPath(p, `/datasets/${segment(d)}/versions/${segment(v)}/review`),
      c.versionSchema,
      json(c.datasetReviewSchema.parse(body)),
    ),
  attestHistoricalPrivacy: (p: string, d: string, v: string, body: unknown) =>
    request(
      projectPath(p, `/datasets/${segment(d)}/versions/${segment(v)}/privacy-attestation`),
      c.versionSchema,
      json(c.historicalPrivacyAttestationSchema.parse(body)),
    ),
  datasetRefs: (p: string, d: string, signal?: AbortSignal) =>
    request(projectPath(p, `/datasets/${segment(d)}/refs`), z.array(c.datasetRefSchema), {
      signal,
    }),
  bindDatasetRef: (
    p: string,
    d: string,
    kind: 'BRANCH' | 'TAG',
    body: z.infer<typeof c.datasetRefWriteSchema>,
  ) =>
    request(
      projectPath(p, `/datasets/${segment(d)}/refs/${kind}`),
      c.datasetRefSchema,
      json(c.datasetRefWriteSchema.parse(body)),
    ),
  datasetDiff: (
    p: string,
    d: string,
    fromVersionId: string,
    toVersionId: string,
    signal?: AbortSignal,
  ) =>
    request(
      projectPath(
        p,
        `/datasets/${segment(d)}/versions/diff${search({ fromVersionId, toVersionId })}`,
      ),
      c.datasetDiffSchema,
      { signal },
    ),
  asyncTasks: (p: string, page: number, signal?: AbortSignal) =>
    request(projectPath(p, `/tasks${search({ page, pageSize: 20 })}`), c.page(c.taskRunSchema), {
      signal,
    }),
  asyncTask: (p: string, id: string, signal?: AbortSignal) =>
    request(projectPath(p, `/tasks/${segment(id)}`), c.taskRunSchema, { signal }),
  submitTask: (p: string, key: string, body: z.infer<typeof c.taskSubmitSchema>) =>
    request(projectPath(p, '/tasks'), c.taskRunSchema, {
      ...json(c.taskSubmitSchema.parse(body)),
      headers: { 'Idempotency-Key': key },
    }),
  asyncTaskAction: (p: string, id: string, action: 'cancel' | 'pause' | 'resume') =>
    request(projectPath(p, `/tasks/${segment(id)}/${action}`), c.taskRunSchema, json({})),
  publishVersion: (p: string, d: string, v: string) =>
    request(
      projectPath(p, `/datasets/${segment(d)}/versions/${segment(v)}/publish`),
      c.versionSchema,
      json({}),
    ),
  samples: (p: string, d: string, v: string, page: number, signal?: AbortSignal) =>
    request(
      projectPath(
        p,
        `/datasets/${segment(d)}/versions/${segment(v)}/samples${search({ page, pageSize: 10 })}`,
      ),
      c.page(c.sampleSchema),
      { signal },
    ),
  lineage: (p: string, d: string, signal?: AbortSignal) =>
    request(projectPath(p, `/datasets/${segment(d)}/lineage`), c.lineageSchema, { signal }),
  pipelines: (p: string, page: number, query: string, signal?: AbortSignal, pageSize = 20) =>
    request(
      projectPath(p, `/pipelines${search({ page, pageSize, query })}`),
      c.page(c.pipelineSchema),
      { signal },
    ),
  pipeline: (p: string, id: string, signal?: AbortSignal) =>
    request(projectPath(p, `/pipelines/${segment(id)}`), c.pipelineSchema, { signal }),
  savePipeline: (
    p: string,
    id: string | undefined,
    values: z.infer<typeof c.createPipelineSchema>,
  ) =>
    request(
      projectPath(p, `/pipelines${id ? `/${segment(id)}` : ''}`),
      c.pipelineSchema,
      json(c.createPipelineSchema.parse(values), id ? 'PUT' : 'POST'),
    ),
  runPipeline: (
    p: string,
    id: string,
    datasetId: string,
    versionId: string,
    key: string,
    storageBytes: number,
    tokenBudget?: number,
  ) =>
    request(projectPath(p, `/pipelines/${segment(id)}/runs`), c.pipelineRunSchema, {
      ...json(
        c.pipelineRunRequestSchema.parse({
          datasetId,
          datasetVersionId: versionId,
          storageBytes,
          tokenBudget,
        }),
      ),
      headers: { 'Idempotency-Key': key },
    }),
  pipelineRuns: (p: string, id: string, page: number, signal?: AbortSignal) =>
    request(
      projectPath(p, `/pipelines/${segment(id)}/runs${search({ page, pageSize: 20 })}`),
      c.page(c.pipelineRunSchema),
      { signal },
    ),
  previewPipeline: (p: string, id: string, datasetId: string, versionId: string) =>
    request(
      projectPath(p, `/pipelines/${segment(id)}/dry-run`),
      c.pipelineDryRunSchema,
      json(c.pipelineRunRequestSchema.parse({ datasetId, datasetVersionId: versionId })),
    ),
  suts: (p: string, page: number, query: string, signal?: AbortSignal, pageSize = 20) =>
    request(projectPath(p, `/suts${search({ page, pageSize, query })}`), c.page(c.sutSchema), {
      signal,
    }),
  sut: (p: string, id: string, signal?: AbortSignal) =>
    request(projectPath(p, `/suts/${segment(id)}`), c.sutSchema, { signal }),
  createSut: (p: string, values: z.infer<typeof c.createSutSchema>) =>
    request(projectPath(p, '/suts'), c.sutSchema, json(c.createSutSchema.parse(values))),
  planAgentSandbox: (p: string, values: z.infer<typeof c.agentSandboxPlanRequestSchema>) =>
    request(
      projectPath(p, '/suts/agent-sandbox/plan'),
      c.agentSandboxPlanSchema,
      json(c.agentSandboxPlanRequestSchema.parse(values)),
    ),
  testSut: (p: string, id: string) =>
    request(
      projectPath(p, `/suts/${segment(id)}/test`),
      z.object({
        reachable: z.boolean(),
        latencyMs: z.number().nonnegative(),
        message: z.string(),
      }),
      json({}),
    ),
  suites: (p: string, page: number, query: string, signal?: AbortSignal, pageSize = 20) =>
    request(projectPath(p, `/suites${search({ page, pageSize, query })}`), c.page(c.suiteSchema), {
      signal,
    }),
  suite: (p: string, id: string, signal?: AbortSignal) =>
    request(projectPath(p, `/suites/${segment(id)}`), c.suiteSchema, { signal }),
  templates: (p: string, signal?: AbortSignal) =>
    request(projectPath(p, '/task-templates'), z.array(c.taskTemplateSchema), { signal }),
  template: (p: string, id: string, version: string) =>
    request(
      projectPath(p, `/task-templates/${segment(id)}/${segment(version)}`),
      c.taskTemplateSchema,
    ),
  createTemplate: (p: string, body: z.infer<typeof c.templateSnapshotSchema>) =>
    request(
      projectPath(p, '/task-templates'),
      c.taskTemplateSchema,
      json(c.templateSnapshotSchema.parse(body)),
    ),
  publishTemplate: (p: string, id: string, version: string) =>
    request(
      projectPath(p, `/task-templates/${segment(id)}/${segment(version)}/publish`),
      c.taskTemplateSchema,
      json({}),
    ),
  previewTemplate: (p: string, body: z.infer<typeof c.previewSchema>) =>
    request(
      projectPath(p, '/suites/template-preview'),
      z.record(z.string(), z.unknown()),
      json(c.previewSchema.parse(body)),
    ),
  reEvaluate: (p: string, id: string, suiteId: string, key: string) =>
    request(projectPath(p, `/evaluations/${segment(id)}/re-evaluate`), c.evalTaskSchema, {
      ...json({ suiteId }),
      headers: { 'Idempotency-Key': key },
    }),
  trends: (
    p: string,
    id: string,
    windowDays: number,
    signal?: AbortSignal,
    sutId?: string,
    performanceOnly?: boolean,
    samplingPercent?: number,
  ) =>
    request(
      projectPath(
        p,
        `/suites/${segment(id)}/trends${search({ windowDays, sutId, performanceOnly: performanceOnly?.toString(), samplingPercent })}`,
      ),
      z.array(c.trendPointSchema),
      { signal },
    ),
  slices: (p: string, id: string, signal?: AbortSignal) =>
    request(
      projectPath(p, `/evaluations/${segment(id)}/report/slices`),
      z.array(c.sliceMetricSchema),
      { signal },
    ),
  ratings: (p: string, evaluationId: string, signal?: AbortSignal) =>
    request(
      projectPath(p, `/arena/ratings${search({ evaluationId })}`),
      z.array(c.arenaRatingSchema),
      { signal },
    ),
  createSuite: (p: string, values: z.infer<typeof c.createSuiteSchema>) =>
    request(projectPath(p, '/suites'), c.suiteSchema, json(c.createSuiteSchema.parse(values))),
  tasks: (
    p: string,
    page: number,
    query: string,
    signal?: AbortSignal,
    pageSize = 20,
    status?: c.Status,
    scope?: { suiteId?: string; sutId?: string },
  ) =>
    request(
      projectPath(p, `/evaluations${search({ page, pageSize, query, status, ...scope })}`),
      c.page(c.evalTaskSchema),
      { signal },
    ),
  task: (p: string, id: string, signal?: AbortSignal) =>
    request(projectPath(p, `/evaluations/${segment(id)}`), c.evalTaskSchema, { signal }),
  evaluationScores: (p: string, id: string, page: number, signal?: AbortSignal) =>
    request(
      projectPath(p, `/evaluations/${segment(id)}/scores${search({ page, pageSize: 20 })}`),
      c.page(c.evalSampleScoreSchema),
      { signal },
    ),
  createTask: (p: string, values: z.infer<typeof c.createEvalSchema>) =>
    request(projectPath(p, '/evaluations'), c.evalTaskSchema, {
      ...json(c.createEvalSchema.parse(values)),
      headers: { 'Idempotency-Key': randomUuid() },
    }),
  taskAction: (p: string, id: string, action: 'cancel' | 'resume') =>
    request(projectPath(p, `/evaluations/${segment(id)}/${action}`), c.evalTaskSchema, {
      ...json({}),
      headers: { 'Idempotency-Key': randomUuid() },
    }),
  answerQuality: (p: string, id: string, sutId: string, page: number, signal?: AbortSignal) =>
    request(
      projectPath(
        p,
        `/evaluations/${segment(id)}/answer-quality${search({ sutId, page, pageSize: 50 })}`,
      ),
      c.page(c.answerQualitySchema),
      { signal },
    ),
  evidence: (p: string, id: string, sutId: string, sampleId: string, signal?: AbortSignal) =>
    request(
      projectPath(p, `/evaluations/${segment(id)}/evidence${search({ sutId, sampleId })}`),
      c.evidenceSchema,
      { signal },
    ),
  reviewAnswer: (p: string, id: string, sutId: string, sampleId: string, review: c.AnswerReview) =>
    request(
      projectPath(p, `/evaluations/${segment(id)}/evidence/reviews${search({ sutId, sampleId })}`),
      c.evidenceSchema,
      {
        ...json(c.answerReviewSchema.parse(review)),
        headers: { 'Idempotency-Key': randomUuid() },
      },
    ),
  report: (p: string, id: string, signal?: AbortSignal) =>
    request(projectPath(p, `/evaluations/${segment(id)}/report`), c.reportSchema, { signal }),
  reportDetailsUrl: (p: string, id: string, sutId?: string) =>
    `${API_BASE}${projectPath(p, `/evaluations/${segment(id)}/report/samples/export`)}${search({ sutId })}`,
  reportExport: (p: string, id: string, format: 'md' | 'xlsx' | 'pdf') =>
    request(
      projectPath(p, `/evaluations/${segment(id)}/report/export${search({ format })}`),
      z.instanceof(Blob),
      {},
      'blob',
    ),
  badcaseClusters: (p: string, id: string, signal?: AbortSignal, threshold?: number) =>
    request(
      projectPath(p, `/evaluations/${segment(id)}/badcases/clusters${search({ threshold })}`),
      z.array(c.badcaseClusterSchema),
      { signal },
    ),
  badcases: (
    p: string,
    id: string,
    page: number,
    category?: string,
    signal?: AbortSignal,
    threshold?: number,
  ) =>
    request(
      projectPath(
        p,
        `/evaluations/${segment(id)}/badcases${search({ page, pageSize: 10, category, threshold })}`,
      ),
      c.page(c.badcaseSchema),
      { signal },
    ),
  feedback: (
    p: string,
    id: string,
    sampleIds: string[],
    datasetId: string,
    retryOf: string[] = [],
    threshold?: number,
  ) =>
    request(
      projectPath(p, `/evaluations/${segment(id)}/feedback`),
      c.versionSchema,
      {
        ...json(
          c.feedbackWriteSchema.parse({
            threshold,
            sampleIds: [...new Set(sampleIds)].sort(),
            datasetId,
          }),
        ),
        headers: { 'Idempotency-Key': randomUuid() },
      },
      'json',
      JSON.stringify([...new Set(retryOf)].sort()),
    ),
  compare: (
    p: string,
    id: string,
    baselineTaskId: string,
    page: number,
    baselineSutId?: string,
    candidateSutId?: string,
    metric?: string,
    signal?: AbortSignal,
  ) =>
    request(
      projectPath(
        p,
        `/evaluations/${segment(id)}/comparison${search({ baselineTaskId, page, pageSize: 10, baselineSutId, candidateSutId, metric })}`,
      ),
      c.comparisonSchema,
      { signal },
    ),
  leaderboard: (
    p: string,
    page: number,
    query: string,
    suiteId?: string,
    order?: string,
    signal?: AbortSignal,
    samplingPercent = 100,
  ) =>
    request(
      projectPath(
        p,
        `/leaderboard${search({ page, pageSize: 20, query, suiteId, order, samplingPercent })}`,
      ),
      c.page(c.leaderboardSchema),
      { signal },
    ),
  gates: (p: string, page: number, query: string, signal?: AbortSignal, pageSize = 20) =>
    request(projectPath(p, `/gates${search({ page, pageSize, query })}`), c.page(c.gateSchema), {
      signal,
    }),
  createGate: (p: string, values: z.infer<typeof c.createGateSchema>) =>
    request(projectPath(p, '/gates'), c.gateSchema, json(c.createGateSchema.parse(values))),
  updateGate: (p: string, id: string, values: z.infer<typeof c.createGateSchema>) =>
    request(
      projectPath(p, `/gates/${segment(id)}`),
      c.gateSchema,
      json(c.createGateSchema.parse(values), 'PUT'),
    ),
  gateResults: (p: string, page: number, signal?: AbortSignal) =>
    request(
      projectPath(p, `/gate-results${search({ page, pageSize: 20 })}`),
      c.page(c.gateResultSchema),
      { signal },
    ),
  runGate: (p: string, policyId: string, taskId: string, commitSha: string, sutId?: string) =>
    request(projectPath(p, `/gates/${segment(policyId)}/evaluate`), c.gateResultSchema, {
      ...json({ taskId, sutId, commitSha }),
      headers: { 'Idempotency-Key': randomUuid() },
    }),
  arena: (p: string, signal?: AbortSignal) =>
    request(projectPath(p, '/arena/next'), c.arenaSchema.nullable(), { signal }),
  arenaQueue: (p: string, evaluationId: string, signal?: AbortSignal) =>
    request(projectPath(p, `/arena${search({ evaluationId })}`), z.array(c.arenaQueueItemSchema), {
      signal,
    }),
  arenaClose: (p: string, pairId: string, outcome: z.infer<typeof c.arenaOutcomeSchema>) =>
    request(
      projectPath(p, `/arena/${segment(pairId)}/close${search({ outcome })}`),
      c.arenaResultSchema,
      { method: 'POST' },
    ),
  arenaResult: (p: string, pairId: string, signal?: AbortSignal) =>
    request(projectPath(p, `/arena/${segment(pairId)}/result`), c.arenaResultSchema, { signal }),
  arenaCalibration: (p: string, evaluationId: string, signal?: AbortSignal) =>
    request(
      projectPath(p, `/arena/calibration${search({ evaluationId })}`),
      c.arenaCalibrationSchema,
      { signal },
    ),
  createArena: (p: string, body: z.infer<typeof c.arenaCreateSchema>) =>
    request(
      projectPath(p, '/arena'),
      z.object({ created: z.number().int().nonnegative() }),
      json(c.arenaCreateSchema.parse(body)),
    ),
  vote: (p: string, pairId: string, values: z.infer<typeof c.voteSchema>) =>
    request(projectPath(p, `/arena/${segment(pairId)}/votes`), z.void(), {
      ...json(c.voteSchema.parse(values)),
      headers: { 'Idempotency-Key': pairId },
    }),
  plugins: (p: string, page: number, query: string, signal?: AbortSignal, pageSize = 20) =>
    request(
      projectPath(p, `/plugins${search({ page, pageSize, query })}`),
      c.page(c.pluginSchema),
      { signal },
    ),
  members: (p: string, page: number, signal?: AbortSignal) =>
    request(projectPath(p, `/members${search({ page, pageSize: 20 })}`), c.page(c.memberSchema), {
      signal,
    }),
  invite: (p: string, email: string, role: z.infer<typeof c.projectRoleSchema>) =>
    request(
      projectPath(p, '/members'),
      c.memberSchema,
      json(c.memberWriteSchema.parse({ email, role })),
    ),
  changeMemberRole: (p: string, subject: string, role: z.infer<typeof c.projectRoleSchema>) =>
    request(
      projectPath(p, `/members/${segment(subject)}`),
      c.memberSchema,
      json(c.memberRoleWriteSchema.parse({ role }), 'PUT'),
    ),
  removeMember: (p: string, subject: string) =>
    request(projectPath(p, `/members/${segment(subject)}`), z.void(), { method: 'DELETE' }),
};
