import assert from 'node:assert/strict';
import { parseDetails, verifyUsage } from '../stellar-holdout/verify-report.mjs';

export const schema = 'hub.metric.json-schema';
export const citation = 'hub.metric.stellar-citation';

// 同一构建的版本号由登记信息提供。只接受性能模式下的完整单版本任务。
export function verifyRun({ task, details, report }, binding, cases) {
  const { evalId, suiteId, sutId } = binding;
  assert.equal(task.id, evalId);
  assert.equal(report.taskId, evalId);
  assert.equal(task.suiteId, suiteId);
  assert.deepEqual(task.sutIds, [sutId]);
  assert.equal(task.status, 'SUCCEEDED');
  assert.equal(task.performanceMode, true);
  assert.equal(task.totalSamples, cases.length);
  assert.equal(task.completedSamples, cases.length);
  const { rows } = parseDetails(details, { ...binding, performanceMode: true }, cases);
  const usage = verifyUsage(rows, report);
  if (!usage.unmeteredSamples) assert.equal(task.actualTokens, usage.inputTokens + usage.outputTokens);
  for (const row of rows) {
    assert.ok(!row.errorCode && row.sampleHash, '推理异常或缺少输入指纹');
    assert.ok(Number.isFinite(row.prediction.latencyMs) && row.prediction.latencyMs >= 0, '缺少实测耗时');
  }
  return { rows, usage };
}

// 对比接口的两端均与原始导出交叉核对。即使汇总相同，错题号也不能通过。
export function verifyPair(diff, baseline, candidate, metric) {
  const left = new Map(baseline.map(row => [row.sampleId, row]));
  const right = new Map(candidate.map(row => [row.sampleId, row]));
  assert.equal(diff.metric, metric);
  assert.equal(diff.total, baseline.length);
  assert.equal(diff.items.length, diff.total);
  assert.equal(diff.total, candidate.length);
  assert.ok(diff.total > 0 && diff.baselineSutId !== diff.candidateSutId);
  for (const field of ['baselineOnly', 'candidateOnly', 'unscored']) assert.equal(diff[field], 0);
  const counts = { improved: 0, unchanged: 0, regressed: 0 };
  for (const { sampleId, baselineScore, candidateScore, delta } of diff.items) {
    const a = left.get(sampleId);
    const b = right.get(sampleId);
    assert.ok(a && b && left.delete(sampleId) && right.delete(sampleId), '题号重复或缺失');
    assert.equal(a.datasetVersionId, b.datasetVersionId);
    assert.equal(a.sampleHash, b.sampleHash);
    assert.equal(a.sutId, diff.baselineSutId);
    assert.equal(b.sutId, diff.candidateSutId);
    assert.ok([0, 1].includes(baselineScore) && [0, 1].includes(candidateScore), '评分缺失或非法');
    assert.equal(a.scores[metric], baselineScore);
    assert.equal(b.scores[metric], candidateScore);
    assert.equal(delta, candidateScore - baselineScore);
    counts[delta > 0 ? 'improved' : delta < 0 ? 'regressed' : 'unchanged']++;
  }
  for (const [key, count] of Object.entries(counts)) assert.equal(diff[key], count);
  return counts;
}

// 跨套件仅核对回流血缘和复测链接，禁止跨套件计算分差。
export function verifyFeedback(issue, source, feedback, runs) {
  const progress = issue.feedback;
  assert.equal(issue.sampleId, source.sampleId);
  assert.equal(issue.sutId, source.sutId);
  assert.equal(issue.score, 0);
  assert.equal(progress.sampleId, source.sampleId);
  assert.equal(progress.datasetId, feedback.datasetId);
  assert.equal(progress.versionId, feedback.versionId);
  assert.equal(progress.importStatus, 'SUCCEEDED');
  assert.equal(progress.versionStatus, 'PUBLISHED');
  for (const { evalId, row } of runs) {
    assert.equal(row.sampleId, source.sampleId);
    assert.equal(row.sampleHash, source.sampleHash);
    const link = progress.retests.find(r => r.taskId === evalId && r.sutId === row.sutId);
    assert.equal(link?.suiteId, feedback.suiteId);
    assert.equal(link.score, Math.min(row.scores[schema], row.scores[citation]));
  }
}

export function summarize(rows) {
  const latency = rows.map(row => row.prediction.latencyMs).sort((a, b) => a - b);
  const percentile = p => latency[Math.ceil(latency.length * p) - 1];
  const total = key => rows.reduce((sum, row) => sum + row.prediction.reporting[key], 0);
  const unknown = rows.filter(row => row.prediction.reporting.sutUsageUnknown).length;
  return {
    samples: rows.length,
    structure: rows.filter(row => row.scores[schema] === 1).length,
    citation: rows.filter(row => row.scores[citation] === 1).length,
    citationSamples: rows.filter(row => citation in row.scores).length,
    p50Ms: percentile(0.5), p95Ms: percentile(0.95),
    inputTokens: unknown ? null : total('billedInputTokens'),
    outputTokens: unknown ? null : total('billedOutputTokens'),
    unknown, incomplete: rows.filter(row => !row.prediction.usageComplete).length,
  };
}
