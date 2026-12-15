import { expect, it } from 'vitest';
import type { AnswerQuality as Row } from '../services/contracts';
import { qualitySummary, loadQuality, issues, pairQuality } from './answerQuality';

const row = (sampleId: string, fields: Partial<Row> = {}): Row => ({
  sampleId,
  sampleHash: 'hash-' + sampleId,
  answerable: true,
  outcome: 'ANSWERED',
  passed: {},
  ...fields,
});

it('语义正确率排除未复核和存疑，拒答率只使用有标注和明确作答的样本', () => {
  const result = qualitySummary([
    row('1', { verdict: 'CORRECT' }),
    row('2', { verdict: 'INCORRECT', outcome: 'REFUSED' }),
    row('3', { answerable: false, outcome: 'REFUSED', verdict: 'UNSURE' }),
    row('4', { answerable: false }),
    row('5', { answerable: null, outcome: 'REFUSED' }),
    row('6', { outcome: 'ERROR' }),
    row('7', { outcome: 'UNKNOWN' }),
  ]);
  expect(result.semantic).toEqual({ numerator: 1, denominator: 2, value: 0.5 });
  expect(result.coverage).toEqual({ numerator: 3, denominator: 7, value: 3 / 7 });
  expect(result.pending).toBe(4);
  expect(result.excluded).toBe(3);
  for (const key of ['refusalRecall', 'falseRefusal', 'refusalPrecision', 'missedRefusal'] as const)
    expect(result[key]).toEqual({ numerator: 1, denominator: 2, value: 0.5 });
});

it('无分母时显示未知，正确拒答与误拒使用不同分母', () => {
  expect(qualitySummary([]).coverage.value).toBeNull();
  const result = qualitySummary([
    row('1', { outcome: 'REFUSED', answerable: false }),
    row('2', { answerable: false }),
    row('3', { answerable: false }),
  ]);
  expect(result.semantic.value).toBeNull();
  expect(result.falseRefusal.value).toBeNull();
  expect(result.refusalPrecision.value).toBe(1);
  expect(result.refusalRecall.value).toBe(1 / 3);
  expect(result.missedRefusal.value).toBe(2 / 3);
});

it('逐指标统计两个方向的分歧，缺失分数、未复核与存疑均不计入', () => {
  const incorrect = row('1', {
    verdict: 'INCORRECT',
    passed: { structure: true, citation: false },
  });
  const correct = row('2', { verdict: 'CORRECT', passed: { citation: false } });
  expect(issues(incorrect)).toEqual(['incorrect', 'falsePass']);
  expect(issues(correct)).toEqual(['falseFail']);
  expect(
    qualitySummary([
      incorrect,
      correct,
      row('3', { verdict: 'UNSURE', passed: { citation: true } }),
      row('4', { passed: { structure: true } }),
    ]).divergence,
  ).toEqual([
    { metric: 'citation', comparable: 2, falsePass: 0, falseFail: 1 },
    { metric: 'structure', comparable: 1, falsePass: 1, falseFail: 0 },
  ]);
});

it('配对必须同时匹配题号与输入指纹，双侧明确结论才计算语义变化', () => {
  const before = ['a', 'b', 'c', 'd', 'e'].map((id) =>
    row(id, { verdict: id === 'b' ? 'INCORRECT' : 'CORRECT' }),
  );
  const after = [
    row('b', { verdict: 'CORRECT' }),
    row('a', { verdict: 'INCORRECT' }),
    row('c', { verdict: 'UNSURE' }),
    row('d', { verdict: 'CORRECT' }),
    row('e', { sampleHash: 'other', verdict: 'INCORRECT' }),
  ];
  const paired = pairQuality(after, before);
  expect(paired.stats).toEqual({
    paired: 4,
    baselineOnly: 1,
    candidateOnly: 1,
    comparable: 3,
    improved: 1,
    regressed: 1,
    unchanged: 1,
  });
  expect(issues(after[0], paired.matches.get('b'))).toContain('improved');
  expect(issues(after[1], paired.matches.get('a'))).toContain('regressed');
  expect(issues(after[4], paired.matches.get('e'))).not.toContain('regressed');
});

it('分页拉齐后再统计，漏页、重复、总数漂移时中断', async () => {
  const next = (page: number) => ({ page, pageSize: 1, total: 2, items: [row(String(page))] });
  expect(await loadQuality(async (p) => next(p))).toHaveLength(2);
  for (const broken of [
    next(1),
    { ...next(2), items: [] },
    { ...next(2), total: 3 },
    { ...next(2), items: [row('1')] },
  ]) {
    await expect(loadQuality(async (p) => (p === 1 ? next(p) : broken))).rejects.toThrow();
  }
});
