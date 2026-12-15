import assert from 'node:assert/strict';
import { test } from 'node:test';
import { hubClient } from '../stellar-holdout/hub-client.mjs';
import { schema, citation, verifyRun, verifyPair, verifyFeedback, summarize } from '../stellar-dev/verify.mjs';

function row(id, side, score, latencyMs = 1) {
  return {
    sampleId: id, sampleHash: 'hash-' + id, sutId: side, datasetVersionId: 'dev', split: 'EVAL',
    scores: { [schema]: 1, [citation]: score },
    prediction: {
      latencyMs, sampleId: id, sutVersion: 'v1', usageComplete: true,
      reporting: { cacheHit: 0, sutUsageUnknown: false, billedInputTokens: 10, billedOutputTokens: 2 },
    },
  };
}

test('星笺开发报告仅向本机原点登录', () => {
  for (const url of ['https://example.org', 'http://127.0.0.1@other.test', 'http://localhost/path']) {
    assert.throws(() => hubClient(url));
  }
});

test('核对实调、账目、套件和题号，拒绝未完成任务、空耗时及命中缓存', () => {
  const binding = { evalId: 'a', sutId: 'base', sutVersion: 'v1', suiteId: 'suite', versionId: 'dev' };
  const task = { id: 'a', suiteId: 'suite', sutIds: ['base'], status: 'SUCCEEDED', performanceMode: true,
    totalSamples: 1, completedSamples: 1, actualTokens: 12 };
  const report = { taskId: 'a', usage: { inputTokens: 10, outputTokens: 2 } };
  const item = row('q1', 'base', 0);
  const check = (overrides = {}) => verifyRun({ task: { ...task, ...overrides }, report,
    details: JSON.stringify(item) }, binding, [{ caseId: 'q1' }]);
  assert.equal(check().usage.inputTokens, 10);
  for (const invalid of [{ status: 'FAILED' }, { suiteId: 'other' }, { actualTokens: 13 }, { performanceMode: false }]) {
    assert.throws(() => check(invalid));
  }
  item.prediction.latencyMs = null;
  assert.throws(() => check());
  item.prediction.latencyMs = 1;
  item.prediction.reporting.cacheHit = 1;
  assert.throws(() => check());
});

test('逐题对齐两版原始评分，重复、错配、漏评和虚假汇总均失败', () => {
  const left = [row('a', 'base', 0), row('b', 'base', 1)];
  const right = [row('b', 'next', 0), row('a', 'next', 1)];
  const counts = { improved: 1, unchanged: 0, regressed: 1 };
  const diff = { ...counts, total: 2, baselineSutId: 'base', candidateSutId: 'next', metric: citation,
    baselineOnly: 0, candidateOnly: 0, unscored: 0, items: [
      { sampleId: 'a', baselineScore: 0, candidateScore: 1, delta: 1 },
      { sampleId: 'b', baselineScore: 1, candidateScore: 0, delta: -1 },
    ] };
  const check = overrides => verifyPair({ ...diff, ...overrides }, left, right, citation);
  assert.deepEqual(check(), counts);
  for (const invalid of [{ unscored: 1 }, { improved: 2 }, { items: [diff.items[0], diff.items[0]] }]) {
    assert.throws(() => check(invalid));
  }
  left[0].scores[citation] = 1;
  assert.throws(() => check());
  left[0].scores[citation] = 0;
  right[0].sampleHash = 'other';
  assert.throws(() => check());
});

test('回流核验要求父题指纹一致且每个复测任务链接真实得分', () => {
  const source = row('q', 'base', 0);
  const feedback = { datasetId: 'd', versionId: 'child', suiteId: 'new' };
  const runs = ['base', 'next'].map((side, i) => ({
    evalId: side + '-task', row: { ...row('q', side, i), datasetVersionId: 'child' },
  }));
  const retests = runs.map(({ evalId, row }) => ({
    taskId: evalId, suiteId: 'new', sutId: row.sutId, score: row.scores[citation],
  }));
  const issue = { sampleId: 'q', sutId: 'base', score: 0, feedback: { ...feedback, sampleId: 'q',
    importStatus: 'SUCCEEDED', versionStatus: 'PUBLISHED', retests } };
  const check = () => verifyFeedback(issue, source, feedback, runs);
  check();
  retests[1].score = 0;
  assert.throws(check);
  retests[1].score = 1;
  runs[0].row.sampleHash = 'changed';
  assert.throws(check);
  runs[0].row.sampleHash = source.sampleHash;
  retests.pop();
  assert.throws(check);
});

test('按全体样本取最近秩分位数，开放题不进入正文分母，用量未知不补零', () => {
  const rows = [row('a', 'next', 0, 100), row('b', 'next', 1, 10)];
  delete rows[0].scores[citation];
  assert.deepEqual(summarize(rows), { samples: 2, structure: 2, citation: 1, citationSamples: 1,
    p50Ms: 10, p95Ms: 100, inputTokens: 20, outputTokens: 4, unknown: 0, incomplete: 0 });
  rows[1].prediction.reporting.sutUsageUnknown = true;
  assert.equal(summarize(rows).inputTokens, null);
  assert.equal(summarize(rows).outputTokens, null);
});
