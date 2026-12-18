import { describe, expect, it } from 'vitest';
import {
  arenaCalibrationSchema,
  taskTemplateSchema,
  createSuiteSchema,
  trendPointSchema,
  sliceMetricSchema,
  arenaRatingSchema,
  arenaOutcomeSchema,
  arenaQueueItemSchema,
  arenaResultSchema,
  arenaSchema,
  createEvalSchema,
  gateRuleSchema,
  page,
  projectSchema,
  projectRoleSchema,
  quotaWriteSchema,
  credentialSchema,
  credentialWriteSchema,
  feedbackWriteSchema,
  leaderboardSchema,
  resourceStatusSchema,
  permissionSchema,
  leakageReportSchema,
  leakageMatchSchema,
  sharingWriteSchema,
  datasetReferenceWriteSchema,
  agentSandboxPlanRequestSchema,
  agentSandboxPlanSchema,
} from './contracts';

describe('domain contract boundaries', () => {
  it('accepts only fixed credential masks and keeps secret fields out of metadata', () => {
    const metadata = {
      id: 'ref',
      name: 'key',
      description: '',
      kind: 'API_KEY',
      status: 'ACTIVE',
      revision: 1,
      mask: '********',
      createdAt: new Date().toISOString(),
      updatedAt: new Date().toISOString(),
    };
    expect(credentialSchema.safeParse(metadata).success).toBe(true);
    expect(credentialSchema.safeParse({ ...metadata, mask: 'sk-test-last4' }).success).toBe(false);
    expect(
      credentialSchema.parse({ ...metadata, secret: 'test-only', keyId: 'v1' }),
    ).not.toHaveProperty('secret');
    expect(
      credentialSchema.parse({ ...metadata, secret: 'test-only', keyId: 'v1' }),
    ).not.toHaveProperty('keyId');
  });
  it('requires new secret input and positive revisions for status changes', () => {
    const request = { name: 'test', description: '', kind: 'SECRET', secret: 'test-only' };
    expect(credentialWriteSchema.safeParse(request).success).toBe(true);
    expect(credentialWriteSchema.safeParse({ ...request, secret: '' }).success).toBe(false);
    expect(credentialWriteSchema.safeParse({ ...request, secret: '  ' }).success).toBe(false);
    expect(resourceStatusSchema.safeParse({ status: 'ACTIVE', expectedRevision: 0 }).success).toBe(
      false,
    );
    for (const permission of ['PLUGIN_MANAGE', 'CREDENTIAL_MANAGE', 'CREDENTIAL_USE']) {
      expect(permissionSchema.safeParse(permission).success).toBe(true);
    }
  });
  it('requires explicit project permissions rather than inferring privileges from role text', () => {
    expect(
      projectSchema.safeParse({
        id: 'p',
        name: 'p',
        description: '',
        role: 'PROJECT_ADMIN',
        createdAt: new Date().toISOString(),
      }).success,
    ).toBe(false);
  });
  it('accepts the four governed roles and rejects legacy role names', () => {
    for (const role of ['PROJECT_ADMIN', 'DEVELOPER', 'EVALUATOR', 'VIEWER']) {
      expect(projectRoleSchema.safeParse(role).success).toBe(true);
    }
    for (const role of ['ADMIN', 'EDITOR', 'OWNER', '']) {
      expect(projectRoleSchema.safeParse(role).success).toBe(false);
    }
  });
  it('keeps quota writes nonnegative and within the JSON safe integer range', () => {
    expect(quotaWriteSchema.safeParse({ storageLimitBytes: 0, monthlyTokenLimit: 0 }).success).toBe(
      true,
    );
    expect(
      quotaWriteSchema.safeParse({ storageLimitBytes: -1, monthlyTokenLimit: 0 }).success,
    ).toBe(false);
    expect(
      quotaWriteSchema.safeParse({
        storageLimitBytes: 0,
        monthlyTokenLimit: Number.MAX_SAFE_INTEGER + 1,
      }).success,
    ).toBe(false);
  });
  it('rejects missing evaluation targets and invalid concurrency or sampling', () => {
    const input = {
      name: 'input',
      suiteId: 's',
      sutIds: ['t'],
      concurrency: 8,
      samplingRate: 1,
      tokenBudget: 100,
    };
    expect(createEvalSchema.safeParse(input).success).toBe(true);
    for (const invalid of [
      { sutIds: [] },
      { concurrency: 0 },
      { concurrency: 257 },
      { tokenBudget: 0 },
      { tokenBudget: undefined },
      { commitSha: 'abcdef0' },
      { performanceMode: 'true' },
      { samplingRate: 0 },
      { samplingRate: 2 },
      { repeatN: 0 },
      { repeatN: 11 },
      { repeatN: 1.5 },
    ]) {
      expect(createEvalSchema.safeParse({ ...input, ...invalid }).success).toBe(false);
    }
    expect(createEvalSchema.safeParse({ ...input, repeatN: 3 }).success).toBe(true);
  });
  it('validates agent sandbox plan boundaries and immutable 40-char commit SHAs', () => {
    const validPlanReq = {
      name: 'open-agent',
      repoUrl: 'https://github.com/example/open-agent.git',
      commitSha: '0123456789abcdef0123456789abcdef01234567',
      entryType: 'python-callable',
      entry: 'agent:solve',
      hostPort: 18090,
      upstreamUrl: 'http://host.docker.internal:11434/v1',
      model: 'qwen2.5:14b',
      maxCallsPerSample: 15,
      maxTokensPerSample: 32000,
      cpus: 2,
      memoryMb: 2048,
      sampleTimeoutSeconds: 120,
      ociRuntime: 'runsc',
    };
    expect(agentSandboxPlanRequestSchema.safeParse(validPlanReq).success).toBe(true);
    expect(
      agentSandboxPlanRequestSchema.safeParse({ ...validPlanReq, commitSha: 'main' }).success,
    ).toBe(false);
    expect(agentSandboxPlanRequestSchema.safeParse({ ...validPlanReq, hostPort: 80 }).success).toBe(
      false,
    );
    expect(
      agentSandboxPlanRequestSchema.safeParse({ ...validPlanReq, ociRuntime: 'privileged' })
        .success,
    ).toBe(false);
    expect(
      agentSandboxPlanSchema.safeParse({
        manifestYaml: 'name: open-agent\n',
        launchCommand: 'pwsh -File scripts/agent-sandbox/Invoke-AgentSandboxEval.ps1',
        privateOriginFlag: 'HUB_SUT_ALLOWED_PRIVATE_ORIGINS=http://127.0.0.1:18090',
        sutRegistration: {
          name: 'open-agent',
          version: validPlanReq.commitSha,
          adapterId: 'agent-trace',
          endpoint: 'http://127.0.0.1:18090/predict',
          credentialRef: null,
          config: { usageMapping: { inputTokens: '$.usage.inputTokens' } },
        },
      }).success,
    ).toBe(true);
  });
  it('requires valid paginated envelopes and nonnegative totals', () => {
    expect(
      page(projectSchema).safeParse({ items: [], total: 0, page: 1, pageSize: 20 }).success,
    ).toBe(true);
    expect(
      page(projectSchema).safeParse({ items: [], total: -1, page: 1, pageSize: 20 }).success,
    ).toBe(false);
  });
  it('strips model identity from blind review payloads', () => {
    const parsed = arenaSchema.parse({
      id: 'pair',
      prompt: 'input',
      left: 'A',
      right: 'B',
      dimensions: [],
      expiresAt: new Date().toISOString(),
      leftSutId: 'private-identity',
    });
    expect(parsed).not.toHaveProperty('leftSutId');
  });
  it('supports hard blockers and disallows negative regression tolerances', () => {
    const rule = {
      metric: 'safety',
      operator: 'EQ',
      threshold: 1,
      maxRegression: null,
      maxRegressionRatio: null,
      hardBlocker: true,
    };
    expect(gateRuleSchema.safeParse(rule).success).toBe(true);
    expect(gateRuleSchema.safeParse({ ...rule, maxRegression: -0.1 }).success).toBe(false);
  });
  it('keeps incomplete leakage reports distinct from passed scans and rejects invalid rates', () => {
    const report = {
      taskId: 'scan',
      versionId: 'version',
      status: 'PENDING',
      candidateCount: 20,
      scannedCount: 1,
      matchedCount: 0,
      pollutionRate: null,
      ngramSize: 3,
      similarityThreshold: 0.8,
      maxPollutionRate: 0,
      baselineFingerprint: 'hash',
      createdAt: new Date().toISOString(),
      completedAt: null,
    };
    expect(leakageReportSchema.parse(report).pollutionRate).toBeNull();
    expect(leakageReportSchema.safeParse({ ...report, pollutionRate: -0.05 }).success).toBe(false);
    expect(leakageReportSchema.safeParse({ ...report, pollutionRate: Number.NaN }).success).toBe(
      false,
    );
    expect(
      leakageMatchSchema.safeParse({
        id: 'e',
        trainingVersionId: 'v',
        trainingSampleId: 't',
        method: 'NGRAM',
        similarity: 1.1,
      }).success,
    ).toBe(false);
  });
  it('requires an explicit approved version scope and real sharing reasons', () => {
    expect(
      sharingWriteSchema.safeParse({ versionId: 'v', targetVisibility: 'PRIVATE', reason: 'test' })
        .success,
    ).toBe(false);
    expect(
      sharingWriteSchema.safeParse({ versionId: 'v', targetVisibility: 'PUBLIC', reason: ' ' })
        .success,
    ).toBe(false);
    expect(
      datasetReferenceWriteSchema.safeParse({ sourceProjectId: 'p', sourceDatasetId: 'd' }).success,
    ).toBe(false);
    expect(
      datasetReferenceWriteSchema.parse({
        sourceProjectId: 'p',
        sourceDatasetId: 'd',
        sourceVersionId: 'v',
        writable: true,
      }),
    ).not.toHaveProperty('writable');
  });
  it('models blind-review lifecycle states and closed results without model identity leaks', () => {
    const queue = {
      id: 'f52c3bb1-06b3-4ee5-9370-16f95e0f4cf8',
      state: 'REVIEW',
      votes: 3,
      expiresAt: new Date().toISOString(),
    };
    expect(arenaQueueItemSchema.safeParse(queue).success).toBe(true);
    expect(arenaQueueItemSchema.safeParse({ ...queue, state: 'OPENING' }).success).toBe(false);
    const result = {
      id: queue.id,
      firstSutId: 'sut-a',
      secondSutId: 'sut-b',
      outcome: 'FIRST',
      votes: 3,
      agreement: 0.667,
      judgeOutcome: null,
      leftSutId: 'must-not-be-used',
    };
    expect(arenaResultSchema.parse(result)).not.toHaveProperty('leftSutId');
    expect(arenaResultSchema.safeParse({ ...result, outcome: 'DRAW' }).success).toBe(false);
    expect(arenaOutcomeSchema.options).toEqual(['FIRST', 'SECOND', 'TIE', 'BOTH_BAD']);
  });
  it('accepts null Kappa when calibration samples are insufficient', () => {
    expect(arenaCalibrationSchema.safeParse({ count: 0, kappa: null }).success).toBe(true);
    expect(arenaCalibrationSchema.safeParse({ count: 12, kappa: 0.82 }).success).toBe(true);
    expect(arenaCalibrationSchema.safeParse({ count: -1, kappa: null }).success).toBe(false);
  });
  it('requires nonempty, bounded feedback sample lists', () => {
    expect(feedbackWriteSchema.safeParse({ sampleIds: ['a'], datasetId: 'd' }).success).toBe(true);
    expect(feedbackWriteSchema.safeParse({ sampleIds: [], datasetId: 'd' }).success).toBe(false);
    expect(feedbackWriteSchema.safeParse({ sampleIds: ['a'], datasetId: '' }).success).toBe(false);
    expect(
      feedbackWriteSchema.safeParse({
        sampleIds: Array.from({ length: 41 }, (_, index) => `s${index}`),
        datasetId: 'd',
      }).success,
    ).toBe(false);
  });
});

it('requires actual selection and coverage on ranking entries even when fees are unknown', () => {
  const entry = {
    rank: 1,
    sutId: 'sut',
    sutName: '模型',
    version: 'v1',
    suiteName: '套件',
    score: 0.8,
    cost: null,
    currency: '',
    efficiency: null,
    evaluatedAt: '2026-12-12T12:30:00Z',
    samplingPercent: 5,
    sampleCount: 3,
    scoredSamples: 3,
    sampleFingerprint: '9A3B',
    cacheHits: 0,
    cacheObservations: 0,
  };
  expect(leaderboardSchema.parse(entry)).toEqual(entry);
  for (const change of [{ samplingPercent: 101 }, { sampleCount: 0 }, { sampleFingerprint: '' }]) {
    expect(leaderboardSchema.safeParse({ ...entry, ...change }).success).toBe(false);
  }
});

describe('评测优化契约', () => {
  it('允许沿用旧套件，并保留模板版本及预检目标', () => {
    const old = {
      name: '套件',
      datasetId: 'd',
      datasetVersionId: 'v',
      evaluatorIds: ['m'],
      config: { benchmark: 'mmlu' },
    };
    expect(createSuiteSchema.parse(old)).toEqual(old);
    const next = { ...old, taskTemplateId: 'template', taskTemplateVersion: '1', sutIds: ['sut'] };
    expect(createSuiteSchema.parse(next)).toEqual(next);
    const template = {
      builtin: false,
      published: true,
      snapshot: {
        templateId: 'template',
        version: '1',
        prompt: '{{q}}',
        variables: ['q'],
        privateFields: ['gold'],
        extractor: 'REGEX',
        expression: '([AB])',
        license: 'internal',
        source: 'manual',
        checksum: 'a'.repeat(64),
        requiredCapabilities: ['GENERATE'],
      },
    };
    expect(taskTemplateSchema.parse(template)).toEqual(template);
    expect(
      taskTemplateSchema.safeParse({
        ...template,
        snapshot: { ...template.snapshot, extractor: 'SCRIPT' },
      }).success,
    ).toBe(false);
  });
  it('缺少区间时不填零，保留阻断点和切片阈值选项', () => {
    const sample = { sutId: 'target', metric: 'accuracy', ciLow: null, ciHigh: null };
    expect(
      sliceMetricSchema.parse({ ...sample, tag: 'math', sampleCount: 1, mean: 0.5 }).ciLow,
    ).toBeNull();
    expect(arenaRatingSchema.parse({ ...sample, votes: 1, rating: 0.6 }).ciHigh).toBeNull();
    expect(
      trendPointSchema.parse({
        ...sample,
        createdAt: '2026-12-01T00:00:00Z',
        taskId: 'eval',
        value: 0.5,
        p95: null,
        costPerPrediction: 0,
        gateStatus: 'FAIL',
      }).gateStatus,
    ).toBe('FAIL');
    const rule = {
      metric: 'accuracy',
      operator: 'GTE',
      threshold: 0.5,
      maxRegression: 0.01,
      maxRegressionRatio: null,
      hardBlocker: false,
      sliceTag: 'math',
      requireStatisticalSignificance: true,
    };
    expect(gateRuleSchema.parse(rule)).toEqual(rule);
  });
});
