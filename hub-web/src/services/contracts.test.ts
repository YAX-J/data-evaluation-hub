import { describe, expect, it } from 'vitest';
import { arenaSchema, createEvalSchema, gateRuleSchema, page, projectSchema } from './contracts';

describe('domain contract boundaries', () => {
  it('requires explicit project permissions rather than inferring privileges from role text', () => {
    expect(
      projectSchema.safeParse({
        id: 'p',
        name: 'p',
        description: '',
        role: 'ADMIN',
        createdAt: new Date().toISOString(),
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
    ])
      expect(createEvalSchema.safeParse({ ...input, ...invalid }).success).toBe(false);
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
});
