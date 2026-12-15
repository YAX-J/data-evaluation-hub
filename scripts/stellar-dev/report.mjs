// 只读核验本机 Hub 已完成的任务，不发起推理，不保存复核人员信息。
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFile, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { isDeepStrictEqual } from 'node:util';
import { hubClient } from '../stellar-holdout/hub-client.mjs';
import { schema, citation, verifyRun, verifyPair, verifyFeedback, summarize } from './verify.mjs';

const [directory, manifest, origin] = process.argv.slice(2);
const json = async path => JSON.parse(await readFile(path, 'utf8'));
const run = await json(manifest);
const lock = await json(new URL('./dev-v1.lock.json', import.meta.url));
assert.deepEqual(await json(join(directory, 'proof.json')), lock);
const uuid = value => {
  assert.match(value, /^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/);
  return value;
};
const { api, login } = hubClient(origin);
const get = path => api('/api/v1/projects/' + uuid(run.projectId) + path);
const sides = ['baseline', 'candidate'];
const groups = ['strict', 'open', 'feedback'];
const summary = { groups: {}, full: {}, reviews: {} };
const data = {};
const results = {};
const tasks = new Set();
for (const group of ['strict', 'open']) {
  const bytes = await readFile(join(directory, group + '.jsonl'));
  assert.equal(createHash('sha256').update(bytes).digest('hex'), lock[group]);
  data[group] = bytes.toString().trim().split(/\r?\n/).map(JSON.parse);
}
const selected = new Set(run.feedback.ids);
data.feedback = data.strict.filter(row => selected.has(row.id));
assert.ok(selected.size > 0 && selected.size === run.feedback.ids.length && data.feedback.length === selected.size);
assert.equal(run.feedback.datasetId, run.strict.datasetId);
assert.notEqual(run.feedback.versionId, run.strict.versionId);
assert.notEqual(run.feedback.suiteId, run.strict.suiteId);
assert.notEqual(run.baseline.sutId, run.candidate.sutId);
assert.notEqual(run.baseline.build, run.candidate.build);
for (const side of sides) assert.match(run[side].build, /^[0-9a-f]{64}$/);
await login();
for (const side of sides) {
  const sut = await get('/suts/' + uuid(run[side].sutId));
  assert.equal(sut.version, run[side].sutVersion);
  assert.deepEqual(sut.config.requestTemplate, { question: '$.prompt', topK: '$.topK' });
}

async function checkDataset(group, binding, metrics) {
  const path = '/datasets/' + uuid(binding.datasetId) + '/versions/' + uuid(binding.versionId);
  const version = await get(path);
  assert.equal(version.status, 'PUBLISHED');
  assert.equal(version.contentHash, binding.contentHash);
  assert.equal(version.sampleCount, data[group].length);
  assert.equal(version.splits.EVAL, version.sampleCount);
  if (group === 'feedback') assert.deepEqual(version.parentVersionIds, [run.strict.versionId]);
  const suite = await get('/suites/' + uuid(binding.suiteId));
  assert.equal(suite.datasetVersionId, binding.versionId);
  assert.deepEqual(suite.evaluatorIds, metrics);
  assert.deepEqual(suite.config, group === 'open' ? { benchmark: 'native' } : {
    benchmark: 'native', metrics: { [citation]: { ignoreWhitespace: true, requireSourceVersion: false } },
  });
  const samples = await get(path + '/samples?pageSize=50');
  assert.equal(samples.total, data[group].length);
  for (const { id, ...payload } of data[group]) {
    const sample = samples.items.find(item => item.id === id);
    assert.equal(sample?.split, 'EVAL');
    assert.ok(isDeepStrictEqual(sample.payload, payload) || isDeepStrictEqual(sample.payload, { id, ...payload }),
      id + ' 与冻结开发集不符');
    if (group === 'feedback') assert.ok(sample.tags.includes('eval-task:' + run.strict.baseline));
  }
}

for (const group of groups) {
  const binding = run[group];
  const metrics = group === 'open' ? [schema] : [schema, citation];
  await checkDataset(group, binding, metrics);
  const result = results[group] = {};
  const counts = summary.groups[group] = {};
  for (const side of sides) {
    const evalId = uuid(binding[side]);
    assert.ok(!tasks.has(evalId), '重复使用任务');
    tasks.add(evalId);
    const base = '/evaluations/' + evalId;
    const task = await get(base);
    const report = await get(base + '/report');
    const details = await get(base + '/report/samples/export?sutId=' + run[side].sutId);
    const { rows } = verifyRun({ task, report, details }, { ...binding, ...run[side], evalId },
      data[group].map(({ id }) => ({ caseId: id })));
    for (const row of rows) {
      const usage = row.prediction.output.usage;
      assert.deepEqual(usage.modelFingerprints, run.modelFingerprints);
      assert.deepEqual(Object.keys(row.scores).sort(), [...metrics].sort());
      if (row.prediction.usageComplete) {
        assert.equal(usage.totalTokens, row.prediction.inputTokens + row.prediction.outputTokens);
      }
    }
    result[side] = rows;
    counts[side] = summarize(rows);
  }
  for (const metric of metrics) {
    const params = new URLSearchParams({ metric, pageSize: '50', baselineTaskId: binding.baseline,
      baselineSutId: run.baseline.sutId, candidateSutId: run.candidate.sutId });
    const diff = await get('/evaluations/' + binding.candidate + '/comparison?' + params);
    counts[metric] = verifyPair(diff, result.baseline, result.candidate, metric);
  }
}

const base = '/evaluations/' + run.strict.baseline;
const issues = await get(base + '/badcases?pageSize=50');
for (const id of selected) {
  const issue = issues.items.find(r => r.sampleId === id);
  const source = results.strict.baseline.find(r => r.sampleId === id);
  verifyFeedback(issue, source, run.feedback, sides.map(side => ({
    evalId: run.feedback[side], row: results.feedback[side].find(r => r.sampleId === id),
  })));
}
// 复核可以追加，单列最新结论，自动指标保持初次评测值。
for (const group of ['strict', 'open']) {
  for (const side of sides) {
    const transfer = group === 'strict' && side === 'baseline';
    const ids = new Set(run.additionalReviews?.[group]?.[side] ?? []);
    if (transfer) for (const id of selected) ids.add(id);
    const reviews = summary.reviews[group + '-' + side] = {};
    for (const id of ids) {
      const source = results[group][side].find(row => row.sampleId === id);
      assert.ok(source, '复核题号不在当前任务中');
      const params = new URLSearchParams({ sampleId: id, sutId: run[side].sutId });
      const evidence = await get('/evaluations/' + run[group][side] + '/evidence?' + params);
      assert.ok(evidence.answer === source.prediction.output.answer, id + ' 复核答案不符');
      assert.deepEqual(evidence.scores, source.scores);
      assert.ok(evidence.reviews.length, id + ' 缺少复核');
      if (transfer && selected.has(id)) {
        assert.ok(evidence.reviews.some(r => r.verdict === 'INCORRECT'), id + ' 缺少实错复核');
      }
      reviews[id] = evidence.reviews[0].verdict;
    }
  }
}
for (const side of sides) summary.full[side] = summarize([...results.strict[side], ...results.open[side]]);
// 逐题只导出编号、评分、作答状态与耗时，复核时回到有项目权限保护的证据页。
const pairs = groups.flatMap(group => data[group].map(({ id, category }) => {
  const pair = { group, id, category };
  for (const side of sides) {
    const { prediction, scores } = results[group][side].find(row => row.sampleId === id);
    pair[side] = { scores, doneReason: prediction.output.doneReason, latencyMs: prediction.latencyMs };
  }
  return pair;
}));
await writeFile(join(directory, 'comparison.json'), JSON.stringify({ ...summary, pairs }, null, 2) + '\n');
console.log(JSON.stringify(summary, null, 2));
