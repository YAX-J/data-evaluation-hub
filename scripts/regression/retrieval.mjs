import { isDeepStrictEqual } from 'node:util';
import { check, digest, id, validate, validateSchedule } from './monitor.mjs';

// 仅提取已标注的检索正例。拒答由独立问答套件评测。
export function stellarSamples(dataset, topK) {
  check(Number.isInteger(topK) && topK > 0 && topK <= 1000, '检索深度无效');
  const seen = new Set();
  const samples = [];
  for (const { caseId, question, expectedPostIds, gradedRelevance } of dataset.cases) {
    check(!seen.has(id(caseId)) && typeof question === 'string' && question.trim() &&
      Array.isArray(expectedPostIds) && expectedPostIds.every(Number.isSafeInteger) &&
      new Set(expectedPostIds).size === expectedPostIds.length, '题面、题号或来源标识异常');
    seen.add(caseId);
    const reference = gradedRelevance ?? Object.fromEntries(expectedPostIds.map(key => [key, 1]));
    check(!Array.isArray(reference) && Object.keys(reference).length === expectedPostIds.length &&
      expectedPostIds.every(key => Number.isFinite(reference[key]) && reference[key] > 0 && reference[key] <= 32),
    '分级标注与相关文档不一致');
    if (expectedPostIds.length) samples.push({ id: caseId, prompt: question, topK, reference });
  }
  check(samples.length, '没有可评测的检索正例');
  return samples;
}

export const rankingMetrics = ['recall-at-k', 'mrr-at-k', 'ndcg-at-k'].map(name => 'hub.metric.' + name);

function registration(template, target) {
  const { build, endpoint, credentialRef = null } = target;
  check(typeof build === 'string' && /^[a-zA-Z0-9._+-]{1,128}$/.test(build), '需要可追溯的构建标识');
  if (credentialRef !== null) id(credentialRef);
  const url = new URL(endpoint);
  check(!url.username && !url.password && !url.search && !url.hash &&
    (url.protocol === 'https:' || (url.protocol === 'http:' && !credentialRef &&
      ['127.0.0.1', 'localhost', '[::1]'].includes(url.hostname))), '端点或凭证传输方式无效');
  const config = template.mapping;
  check(config && Object.keys(config).every(key =>
    ['requestTemplate', 'responsePath', 'responseIdField', 'authorizationMode'].includes(key)) &&
    typeof config.responsePath === 'string' && Object.values(config.requestTemplate).includes('$.prompt') &&
    Object.values(config.requestTemplate).every(value => ['$.prompt', '$.topK'].includes(value)),
  '检索请求只允许题面和深度映射');
  const version = 'retrieval-' + digest([build, template.corpus, endpoint, credentialRef, config]);
  return { name: template.name, version, endpoint, credentialRef, adapterId: 'http-rest', config };
}

async function register(api, prefix, request) {
  const list = await api(prefix + '/suts?query=' + request.version);
  const existing = list.items.find(item => item.version === request.version && item.name === request.name);
  const sut = existing ?? await api(prefix + '/suts', 'POST', request);
  check(sut.status === 'ACTIVE' && Object.keys(request).every(key =>
    isDeepStrictEqual(sut[key] ?? null, request[key])), '登记与预期不符或已停用');
  return id(sut.id);
}

// 模板仅绑定已经过项目审核发布的版本，不代签隐私审核。
export async function bind(api, template) {
  const { hub, projectId, datasetId, datasetVersionId, contentHash, name, k, cutoffs = {}, limits,
    intervalMinutes, tokenBudget, corpus } = template;
  const prefix = '/api/v1/projects/' + id(projectId);
  const base = { hub, projectId, limits, intervalMinutes, tokenBudget };
  validateSchedule(base);
  check(name?.trim() && name.length <= 175 && corpus?.trim() && Number.isInteger(k) && k > 0 && k <= 1000 &&
    Object.entries(cutoffs).every(([metric, depth]) => rankingMetrics.includes(metric) &&
      Number.isInteger(depth) && depth > 0 && depth <= 1000) &&
    /^[0-9a-f]{64}$/.test(contentHash) && Object.keys(limits).every(key => rankingMetrics.includes(key)),
  '需要固定的语料版本、内容指纹、截断值和检索指标');
  const baseline = registration(template, template.baseline);
  const candidate = registration(template, template.candidate);
  check(baseline.version !== candidate.version, '双版本接入需要不同构建或端点');
  const version = await api(prefix + '/datasets/' + id(datasetId) + '/versions/' + id(datasetVersionId));
  check(version.id === datasetVersionId && version.status === 'PUBLISHED' && version.contentHash === contentHash &&
    version.sampleCount > 0 && version.splits.EVAL === version.sampleCount, '发布版本、分区或指纹不符');
  const metrics = Object.fromEntries(rankingMetrics.map(metric => {
    const parameters = { k: cutoffs[metric] ?? k };
    if (metric.endsWith('ndcg-at-k')) parameters.gain = 'linear';
    return [metric, parameters];
  }));
  const config = { benchmark: 'retrieval', metrics };
  const suffix = digest([datasetId, datasetVersionId, contentHash, corpus, config]).slice(0, 20);
  const request = { name: name + ' ' + suffix, datasetId, datasetVersionId, evaluatorIds: rankingMetrics, config };
  const matches = suite => Object.keys(request).every(key => isDeepStrictEqual(suite[key], request[key]));
  const existing = template.suiteId ? await api(prefix + '/suites/' + id(template.suiteId)) :
    (await api(prefix + '/suites?query=' + suffix)).items.find(matches);
  const suite = existing ?? await api(prefix + '/suites', 'POST', request);
  check(matches(suite), '套件冻结口径不一致');
  const suiteId = id(suite.id);
  const baselineSutId = await register(api, prefix, baseline);
  const candidateSutId = await register(api, prefix, candidate);
  const taskRequest = { name: name + ' 基线', suiteId, sutIds: [baselineSutId], tokenBudget,
    concurrency: 2, samplingRate: 1, performanceMode: true };
  const task = await api(prefix + '/evaluations', 'POST', taskRequest, digest(['baseline', projectId, taskRequest]));
  const plan = { ...base, suiteId, baselineSutId, candidateSutId, baselineTaskId: id(task.id) };
  validate(plan);
  return plan;
}
