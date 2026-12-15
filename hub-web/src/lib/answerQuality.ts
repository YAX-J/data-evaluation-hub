import type { AnswerQuality as Row } from '../services/contracts';

/** 一次统计必须拿到该版本的全部样本，取消、漏页、重复和总数漂移均不得给出部分结果。 */
export async function loadQuality(
  load: (page: number) => Promise<{ page: number; pageSize: number; total: number; items: Row[] }>,
) {
  const items: Row[] = [];
  const seen = new Set<string>();
  let total: number | undefined;
  let pageSize: number | undefined;
  for (let page = 1; ; page++) {
    const next = await load(page);
    total ??= next.total;
    pageSize ??= next.pageSize;
    if (
      next.page !== page ||
      next.pageSize !== pageSize ||
      pageSize < 1 ||
      total !== next.total ||
      next.items.length !== Math.min(total - items.length, next.pageSize)
    ) {
      throw new Error('评测数据分页不完整，请刷新后重试。');
    }
    for (const item of next.items) {
      if (seen.has(item.sampleId)) throw new Error('发现重复题号，请刷新后重试。');
      seen.add(item.sampleId);
      items.push(item);
    }
    if (items.length === total) return items;
  }
}

export const issueNames = {
  falseRefusal: '误拒答',
  missedRefusal: '应拒未拒',
  falsePass: '自动通过但复核错误',
  falseFail: '自动未通过但复核正确',
  incorrect: '语义错误',
  unsure: '复核存疑',
  pending: '未复核',
  error: '调用失败',
  unknown: '输出未识别',
  unlabeled: '缺少作答标注',
  regressed: '语义退化',
  improved: '语义改善',
} as const;

export type Issue = keyof typeof issueNames;

function decided(item: Row) {
  return item.verdict === 'CORRECT' || item.verdict === 'INCORRECT';
}

/** 自动标记与最新明确结论逐指标比较，未评分或存疑不能计为分歧。 */
export function disagreements(item: Row) {
  if (!decided(item)) return [];
  return Object.entries(item.passed)
    .filter(([, passed]) => passed !== (item.verdict === 'CORRECT'))
    .map(([metric, passed]) => ({ metric, passed }));
}

export function issues(item: Row, baseline?: Row) {
  const tags: Issue[] = [];
  if (item.outcome === 'ERROR') tags.push('error');
  if (item.outcome === 'UNKNOWN') tags.push('unknown');
  if (item.answerable == null) tags.push('unlabeled');
  if (item.answerable === true && item.outcome === 'REFUSED') tags.push('falseRefusal');
  if (item.answerable === false && item.outcome === 'ANSWERED') tags.push('missedRefusal');
  if (!item.verdict) tags.push('pending');
  if (item.verdict === 'UNSURE') tags.push('unsure');
  if (item.verdict === 'INCORRECT') tags.push('incorrect');
  const diff = disagreements(item);
  if (diff.some((d) => d.passed)) tags.push('falsePass');
  if (diff.some((d) => !d.passed)) tags.push('falseFail');
  if (baseline && decided(baseline) && decided(item) && item.verdict !== baseline.verdict) {
    tags.push(item.verdict === 'CORRECT' ? 'improved' : 'regressed');
  }
  return tags;
}

/** 分母为零时保留空值，同时保留分子和分母供报告审计。 */
function rate(numerator: number, denominator: number) {
  return { numerator, denominator, value: denominator ? numerator / denominator : null };
}

export function qualitySummary(rows: Row[]) {
  const count = (condition: (item: Row) => boolean) => rows.filter(condition).length;
  const correct = count((item) => item.verdict === 'CORRECT');
  const incorrect = count((item) => item.verdict === 'INCORRECT');
  const unsure = count((item) => item.verdict === 'UNSURE');
  const reviewed = correct + incorrect + unsure;
  // 作答决策指标只取有布尔标注且能识别作答状态的样本。
  const valid = rows.filter(
    (item) =>
      item.answerable != null && (item.outcome === 'ANSWERED' || item.outcome === 'REFUSED'),
  );
  const answerable = valid.filter((item) => item.answerable).length;
  const expectedRefusals = valid.length - answerable;
  const refused = valid.filter((item) => item.outcome === 'REFUSED');
  const trueRefusals = refused.filter((item) => !item.answerable).length;
  const metrics = new Set(rows.flatMap((item) => Object.keys(item.passed)));
  return {
    total: rows.length,
    correct,
    incorrect,
    unsure,
    pending: rows.length - reviewed,
    excluded: rows.length - valid.length,
    semantic: rate(correct, correct + incorrect),
    coverage: rate(reviewed, rows.length),
    falseRefusal: rate(refused.length - trueRefusals, answerable),
    refusalPrecision: rate(trueRefusals, refused.length),
    refusalRecall: rate(trueRefusals, expectedRefusals),
    missedRefusal: rate(expectedRefusals - trueRefusals, expectedRefusals),
    divergence: [...metrics].sort().map((metric) => {
      const comparable = rows.filter((item) => decided(item) && Object.hasOwn(item.passed, metric));
      return {
        metric,
        comparable: comparable.length,
        falsePass: comparable.filter((item) => item.passed[metric] && item.verdict === 'INCORRECT')
          .length,
        falseFail: comparable.filter((item) => !item.passed[metric] && item.verdict === 'CORRECT')
          .length,
      };
    }),
  };
}

/** 同一套件中，仅题号与输入指纹均一致的样本可以配对。语义变化还要求两端均明确复核。 */
export function pairQuality(rows: Row[], baseline: Row[]) {
  const left = new Map(baseline.map((item) => [item.sampleId, item]));
  const matches = new Map<string, Row>();
  let improved = 0,
    regressed = 0,
    unchanged = 0;
  for (const row of rows) {
    const before = left.get(row.sampleId);
    if (!before || before.sampleHash !== row.sampleHash) continue;
    matches.set(row.sampleId, before);
    if (!decided(row) || !decided(before)) continue;
    if (row.verdict === before.verdict) unchanged++;
    else if (row.verdict === 'CORRECT') improved++;
    else regressed++;
  }
  return {
    matches,
    stats: {
      paired: matches.size,
      baselineOnly: baseline.length - matches.size,
      candidateOnly: rows.length - matches.size,
      comparable: improved + regressed + unchanged,
      improved,
      regressed,
      unchanged,
    },
  };
}
