import { describe, expect, it } from 'vitest';
import {
  arenaSchema,
  createEvalSchema,
  gateRuleSchema,
  page,
  projectSchema,
  projectRoleSchema,
  quotaWriteSchema,
  credentialSchema,
  credentialWriteSchema,
  resourceStatusSchema,
  permissionSchema,
  leakageReportSchema,
  leakageMatchSchema,
  sharingWriteSchema,
  datasetReferenceWriteSchema,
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
    const input = { name: 'input', suiteId: 's', sutIds: ['t'], concurrency: 8, samplingRate: 1 };
    expect(createEvalSchema.safeParse(input).success).toBe(true);
    for (const invalid of [
      { sutIds: [] },
      { concurrency: 0 },
      { concurrency: 257 },
      { samplingRate: 0 },
      { samplingRate: 2 },
    ]) {
      expect(createEvalSchema.safeParse({ ...input, ...invalid }).success).toBe(false);
    }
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
});
