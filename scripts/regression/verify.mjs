import { createHash } from 'node:crypto';
import { readFile, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { hubClient } from '../stellar-holdout/hub-client.mjs';
import { parseDetails } from '../stellar-holdout/verify-report.mjs';
import { check, digest, id, RegressionError } from './monitor.mjs';
import { rankingMetrics } from './retrieval.mjs';

// 独立复算接入模板的线性增益分值，防止汇总一致掩盖单题错误。
export function recalculate(raw, reference, parameters, topK = 1000) {
  check(Array.isArray(raw) && reference && typeof reference === 'object' && !Array.isArray(reference),
    '导出排名或标注异常');
  const normalize = value => {
    check(Number.isSafeInteger(value) || (typeof value === 'string' && value.length <= 256), '文档标识无效');
    const key = String(value).normalize('NFKC').trim();
    check(key, '文档标识为空');
    return key;
  };
  const ranked = [...new Set(raw.map(normalize))];
  const labels = new Map();
  for (const [key, grade] of Object.entries(reference)) {
    const document = normalize(key);
    check(Number.isFinite(grade) && grade >= 0 && grade <= 32 && !labels.has(document), '相关度无效或文档重复');
    labels.set(document, grade);
  }
  const grades = [...labels.values()].filter(value => value > 0).sort((a, b) => b - a);
  check(grades.length > 0 && parameters[rankingMetrics[2]].gain === 'linear', '需要正例与线性增益');
  const dcg = values => values.reduce((sum, grade, index) => sum + grade / Math.log2(index + 2), 0);
  const values = ranked.map(key => labels.get(key) ?? 0);
  const cutoffs = rankingMetrics.map(metric => parameters[metric].k ?? 10);
  check(Number.isInteger(topK) && topK > 0 && topK <= 1000 && ranked.length <= topK &&
    cutoffs.every(k => Number.isInteger(k) && k > 0 && k <= topK), '截断值或去重后排名超出检索深度');
  const [recallK, mrrK, ndcgK] = cutoffs;
  const hit = values.slice(0, mrrK).findIndex(value => value > 0);
  return {
    [rankingMetrics[0]]: values.slice(0, recallK).filter(value => value > 0).length / grades.length,
    [rankingMetrics[1]]: hit < 0 ? 0 : 1 / (hit + 1),
    [rankingMetrics[2]]: dcg(values.slice(0, ndcgK)) / dcg(grades.slice(0, ndcgK)),
  };
}

// 只返回核对所需的题号、指纹、排名和分数，不把导出的其他字段写进归档。
export async function verifyRun(api, plan, taskId, sutId, samples) {
  const prefix = '/api/v1/projects/' + id(plan.projectId);
  const suite = await api(prefix + '/suites/' + id(plan.suiteId));
  const sut = await api(prefix + '/suts/' + id(sutId));
  const path = prefix + '/evaluations/' + id(taskId);
  const task = await api(path);
  check(task.id === taskId && task.status === 'SUCCEEDED' && task.suiteId === plan.suiteId &&
    suite.id === plan.suiteId && suite.config.benchmark === 'retrieval' &&
    sut.id === sutId && task.sutIds.length === 1 && task.sutIds[0] === sutId &&
    task.performanceMode && task.totalSamples === samples.length && task.completedSamples === samples.length,
  '任务、套件或实调数量不符');
  const details = await api(path + '/report/samples/export?sutId=' + sutId);
  const expected = new Map(samples.map(sample => [sample.id, sample]));
  const { rows, observations } = parseDetails(details, {
    sutId, sutVersion: sut.version, versionId: suite.datasetVersionId, performanceMode: true,
  }, samples.map(sample => ({ caseId: sample.id })));
  check(expected.size === samples.length && observations.actualSamples === samples.length, '题号或实调观测不符');
  return rows.map(row => {
    const output = row.prediction?.output;
    check(!row.errorCode && row.sampleHash && output && Object.keys(output).length === 1 &&
      Array.isArray(output.value), '存在调用失败或未裁剪的响应');
    const sample = expected.get(row.sampleId);
    const scores = recalculate(output.value, sample.reference, suite.config.metrics, sample.topK);
    for (const metric of rankingMetrics) {
      const observed = row.scores[metric];
      check(Number.isFinite(observed) && Math.abs(scores[metric] - observed) < 1e-8, '逐题复算与实际评分不同');
    }
    return { id: row.sampleId, hash: row.sampleHash, ranked: output.value, scores };
  }).sort((a, b) => a.id.localeCompare(b.id));
}

const lines = text => text.trim().split(/\r?\n/).map(line => JSON.parse(line));
const local = name => readFile(new URL(name, import.meta.url), 'utf8');

// 只从核过来源和留出隔离的 S7 文件投影，不从检索结果反推标注。
export async function developmentSamples(directory) {
  const lock = JSON.parse(await local('../stellar-dev/dev-v1.lock.json'));
  const samples = [];
  for (const group of ['strict', 'open']) {
    const bytes = await readFile(join(directory, group + '.jsonl'));
    check(createHash('sha256').update(bytes).digest('hex') === lock[group], '开发题指纹不匹配');
    for (const { id, prompt, topK, gold } of lines(bytes.toString('utf8'))) {
      if (!gold.answerable) continue;
      const reference = Object.fromEntries(gold.sources.map(source => [source.id, 1]));
      samples.push({ id, prompt, topK, reference });
    }
  }
  return samples;
}

async function main([action, directory, hub = 'http://127.0.0.1:8080']) {
  check(['prepare', 'audit'].includes(action) && directory, '需要 prepare 或 audit 及 S7 目录');
  const stellar = await developmentSamples(directory);
  if (action === 'prepare') {
    await writeFile(join(directory, 'retrieval.jsonl'), stellar.map(row => JSON.stringify(row)).join('\n') + '\n',
      { flag: 'wx' });
    return;
  }
  const blog = lines(await local('myblog-search-v1.jsonl'));
  const manifest = JSON.parse(await local('acceptance-20261216.json'));
  check(process.env.HUB_USERNAME && process.env.HUB_PASSWORD, '缺少本机 Hub 账号');
  const { login, api } = hubClient(hub);
  await login();
  for (const [name, samples] of Object.entries({ stellar, blog })) {
    const plan = manifest[name];
    const prefix = '/api/v1/projects/' + id(plan.projectId);
    const suite = await api(prefix + '/suites/' + id(plan.suiteId));
    const version = await api(prefix + '/datasets/' + id(suite.datasetId) + '/versions/' + id(suite.datasetVersionId));
    check(version.status === 'PUBLISHED' && version.id === plan.datasetVersionId &&
      version.contentHash === plan.contentHash && version.sampleCount === samples.length, '冻结版本不符');
    for (const run of plan.runs) {
      const rows = await verifyRun(api, plan, run.taskId, run.sutId, samples);
      check(digest(rows) === run.digest, '题号、输入指纹、排名或分值与验收记录不符');
      const means = rankingMetrics.map(metric =>
        rows.reduce((sum, row) => sum + row.scores[metric], 0) / rows.length);
      console.log(JSON.stringify({ name, taskId: run.taskId, count: rows.length, means }));
    }
  }
}

if (import.meta.main) {
  main(process.argv.slice(2)).catch(error => {
    console.error(error instanceof RegressionError ? error.message : '读取验收数据或访问本机 Hub 失败');
    process.exitCode = 2;
  });
}
