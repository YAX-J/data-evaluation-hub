import { isDeepStrictEqual } from 'node:util';
import { createHash, randomUUID } from 'node:crypto';
import { mkdir, readFile, rename, unlink, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { setTimeout as wait } from 'node:timers/promises';
import { exportResults, parseDetails, exportComparison, verifyUsage } from './verify-report.mjs';

const [action, directory, runtime, hub, fixture, projectArg, credentialArg, build, baselineDir, mode] =
  process.argv.slice(2);
const performanceMode = mode === 'fresh';
const readJson = async (path) => JSON.parse(await readFile(path, 'utf8'));
const writeJson = async (path, data, options) => writeFile(path, JSON.stringify(data, null, 2) + '\n', options);
const runFile = join(directory, 'run.json');
const stellar = action === 'Export' ? null : await readJson(join(runtime, 'stellar-services.json'));
const manifestPath = fixture.replace(/\.json$/, '.sources.json');
// 导出优先复用运行时的题面与来源快照，当前星笺检出变化时仍可复核。
async function input(snapshot, source) {
  try {
    if (action === 'Export') return await readFile(join(directory, snapshot));
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
  }
  return readFile(source);
}
const fixtureBytes = await input('fixture.json', fixture);
const manifestBytes = await input('source-manifest.json', manifestPath);
const cases = JSON.parse(fixtureBytes).cases;
const manifest = JSON.parse(manifestBytes);
const digest = (bytes) => createHash('sha256').update(bytes).digest('hex');
const metric = 'hub.metric.json-schema';
const citationMetric = 'hub.metric.stellar-citation';
const cookies = new Map();

function requireResult(condition, message) {
  if (!condition) throw new Error(message);
}

function requireId(id) {
  requireResult(typeof id === 'string' && /^[a-f0-9-]{36}$/.test(id), '项目、任务或凭证标识无效');
  return id;
}

function localOrigin(value, scheme) {
  const url = new URL(value);
  requireResult(url.protocol === scheme && ['127.0.0.1', 'localhost', '[::1]'].includes(url.hostname) &&
    url.pathname === '/' && !url.username && !url.password && !url.search && !url.hash, '需要本机服务原点');
  return url.origin;
}

async function api(path, method = 'GET', body, idem) {
  const headers = {};
  if (cookies.size) headers.Cookie = [...cookies].map(([name, value]) => name + '=' + value).join('; ');
  if (cookies.has('XSRF-TOKEN') && method !== 'GET') headers['X-XSRF-TOKEN'] = cookies.get('XSRF-TOKEN');
  if (idem) headers['Idempotency-Key'] = idem;
  if (body !== undefined && !(body instanceof FormData)) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(body);
  }
  const response = await fetch(hub + path, { method, headers, body, redirect: 'error', signal: AbortSignal.timeout(30_000) });
  for (const raw of response.headers.getSetCookie()) {
    const pair = raw.split(';', 1)[0];
    const equals = pair.indexOf('=');
    if (equals > 0) cookies.set(pair.slice(0, equals), pair.slice(equals + 1));
  }
  const result = await response.text();
  // NDJSON 需逐行解析，不能按单个 JSON 对象读取。
  const type = response.headers.get('content-type')?.split(';')[0];
  const value = result && (type === 'application/json' || type?.endsWith('+json')) ? JSON.parse(result) : result;
  if (!response.ok) {
    const code = typeof value?.code === 'string' && /^[A-Z_]+$/.test(value.code) ? ' ' + value.code : '';
    const error = new Error(method + ' ' + path + ' HTTP ' + response.status + code);
    error.status = response.status;
    throw error;
  }
  return value;
}

async function login() {
  try {
    await api('/api/v1/auth/me');
  } catch (error) {
    if (error.status !== 401) throw error;
  }
  try {
    await api('/api/v1/auth/login', 'POST', {
      username: process.env.HUB_USERNAME, password: process.env.HUB_PASSWORD,
    });
  } catch (error) {
    if (error.status !== 401) throw error;
    throw new Error('Hub 登录 HTTP 401，请核对 -HubOrigin 和 -MiddlewareEnv 是否对应同一部署及有效账号。');
  }
}

async function until(label, getResult, seconds = 150) {
  const deadline = Date.now() + seconds * 1000;
  do {
    const result = await getResult();
    if (result) return result;
    await wait(1500);
  } while (Date.now() < deadline);
  throw new Error(label + '等待超时');
}

const terminal = new Set(['SUCCEEDED', 'FAILED', 'PAUSED', 'CANCELLED']);

const pathOfProject = (id) => '/api/v1/projects/' + requireId(id);

async function initialize() {
  const origin = localOrigin(stellar.Origin, 'https:');
  const project = projectArg !== '-' ? { id: requireId(projectArg) } : await api('/api/v1/projects', 'POST', {
    name: '星笺本地 SUT ' + randomUUID().slice(0, 8), description: '冻结题集与本机模型回归',
  });
  const suffix = randomUUID().replaceAll('-', '').slice(0, 14);
  const reply = await fetch(origin + '/auth/register', {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, redirect: 'error',
    body: JSON.stringify({ username: 'hub_sut_' + suffix, password: randomUUID(), nickname: 'Hub 本地验收' }),
    signal: AbortSignal.timeout(30_000),
  });
  const registered = await reply.json();
  requireResult(reply.ok && registered.code === 0 && registered.data?.tokenValue, '注册本机星笺测试读者失败');
  const credential = await api(pathOfProject(project.id) + '/credentials', 'POST', {
    name: '星笺测试读者 JWT ' + suffix, description: '用于本机 HTTPS SUT', kind: 'BEARER_TOKEN',
    secret: registered.data.tokenValue,
  });
  const connection = { hubOrigin: hub, origin, projectId: requireId(project.id), credentialId: requireId(credential.id) };
  const saved = { ...connection, middlewareEnv: process.env.HUB_STELLAR_LOGIN_FILE };
  await writeFile(join(runtime, 'hub-connection.json'), JSON.stringify(saved, null, 2) + '\n', { flag: 'wx' });
  console.log('项目凭证引用已保存，请在评测引擎将该引用绑定到星笺原点。');
  console.log(JSON.stringify(connection));
}

// 拒答题可能关联其他问题的原文，不能把该文的其他证据当成这道题的答案。
function goldFor(sample, answerable) {
  const sources = manifest.bindings.filter((item) => item.caseIds.includes(sample.caseId))
    .map(({ kind, id, version, quotes }) => ({ kind, id, version, quotes: answerable ? quotes : [] }));
  const absentTitles = (manifest.absent ?? []).filter((item) => item.caseIds.includes(sample.caseId))
    .map((item) => item.title);
  const ids = new Set(sources.map((item) => String(item.id)));
  requireResult(ids.size === sources.length && sources.every((item) => item.kind === 'post'
    && /^[1-9][0-9]*$/.test(String(item.id)) && typeof item.version === 'string' && item.version.trim())
    && absentTitles.every((title) => typeof title === 'string' && title.trim()), '逐题来源类型、编号或版本无效');
  if (answerable) {
    requireResult(!absentTitles.length && ids.size === sample.expectedPostIds.length &&
      sample.expectedPostIds.every((id) => ids.has(String(id))) && sources.every(({ quotes }) =>
        Array.isArray(quotes) && quotes.length && quotes.every((quote) => typeof quote === 'string' && quote.trim())),
    '可答题来源与冻结证据不匹配');
    return { answerable, expectedAnswer: sample.expectedAnswer, sources };
  }
  const refusal = '文章里没有找到依据。';
  const refusals = [refusal, '这几篇文章里没有找到能回答这个问题的依据。可以换个说法，或者先去写一篇。'];
  if (absentTitles.length) {
    const names = absentTitles.map((title) => '《' + title + '》').join('、');
    refusals.push(refusal + '本次公开语料中没有找到指定来源' + names + '，无法按该来源回答。');
  }
  return { answerable, sources, absentTitles, refusals };
}

function datasetJsonl() {
  return cases.map((sample) => {
    const answerable = sample.expectedPostIds.length > 0;
    const citations = answerable ? { type: 'array', contains: {
      type: 'object', required: ['kind', 'postId'],
      properties: { kind: { const: 'post' }, postId: { enum: sample.expectedPostIds.flatMap((id) => [id, String(id)]) } },
    } } : { type: 'array' };
    return JSON.stringify({
      id: sample.caseId, prompt: sample.question, topK: retrieval.topK,
      gold: goldFor(sample, answerable),
      reference: {
        type: 'object', required: ['answer', 'doneReason', 'evidenceSufficient', 'citations'],
        properties: {
          answer: { type: 'string', minLength: 1 }, doneReason: { const: answerable ? 'stop' : 'refused' },
          evidenceSufficient: { const: answerable }, citations,
        },
      },
    });
  }).join('\n') + '\n';
}

async function importDataset(prefix, runName, samples) {
  const dataset = await api(prefix + '/datasets', 'POST', {
    name: 'stellar-ink holdout_v3 ' + runName, description: '冻结问答题、结构条件与逐题引用证据', modality: 'TEXT',
  });
  const path = prefix + '/datasets/' + requireId(dataset.id);
  const upload = new FormData();
  upload.set('file', new Blob([samples], { type: 'application/x-ndjson' }), 'holdout_v3.jsonl');
  upload.set('version', 'holdout-v3');
  upload.set('split', 'EVAL');
  const task = await api(path + '/imports', 'POST', upload, randomUUID());
  const version = await until('数据导入', async () => {
    const current = await api(path + '/imports/' + requireId(task.id));
    if (!terminal.has(current.status)) return null;
    requireResult(current.status === 'SUCCEEDED', '数据导入终止：' + current.status);
    const result = await api(path + '/versions');
    return result.items.find((item) => item.version === 'holdout-v3' && item.importComplete);
  });
  requireResult(version.sampleCount === cases.length && version.splits.EVAL === cases.length, '导入样本或分区不符');
  const scope = path + '/versions/' + requireId(version.id);
  await api(scope + '/leakage-scans', 'POST', {}, randomUUID());
  await until('防泄漏扫描', async () => {
    const report = await api(scope + '/leakage-scans');
    return report.status === 'PASSED' && report.scannedCount === cases.length;
  });
  await api(scope + '/review', 'POST', {
    privacyPassed: true, privacyEvidence: 'MANUAL_ATTESTATION', noSensitiveFieldsConfirmed: true,
    leakagePassed: true, reason: '冻结题集仅含已校验的公开问题、来源版本、证据原句、拒答模板及结构条件',
  });
  const published = await api(scope + '/publish', 'POST', {});
  requireResult(published.status === 'PUBLISHED', '数据版本尚未发布');
  return { datasetId: dataset.id, versionId: version.id, contentHash: published.contentHash };
}

// 指纹包含题集、原文清单、实际导入内容和评分口径。模型或构建变化只影响 SUT。
const retrieval = { topK: 5, store: 'memory' };
const suiteConfig = { benchmark: 'native', metrics: {
  [citationMetric]: { ignoreWhitespace: true, requireSourceVersion: false },
} };
const hashObject = (value) => digest(JSON.stringify(value));

function checkProof(proof) {
  requireResult(proof?.validated === true && proof.fixtureSha256 === digest(fixtureBytes) &&
    proof.manifestFingerprint === digest(manifestBytes) && /^[a-f0-9]{64}$/.test(proof.corpusFingerprint) &&
    JSON.stringify(proof.caseIds) === JSON.stringify(cases.map((sample) => sample.caseId).sort()),
  '冻结题集、来源清单或语料证明不匹配');
}

async function scoringRule(prefix) {
  const catalog = await api(prefix + '/plugin-catalog');
  function resolve(id) {
    const matches = catalog.filter(({ descriptor }) =>
      descriptor.kind === 'EVALUATOR' && descriptor.pluginId === id && descriptor.capability === 'POINTWISE');
    requireResult(matches.length === 1 && matches[0].descriptor.version, id + ' 评判器缺失或版本不唯一');
    return { id, version: matches[0].descriptor.version };
  }
  return { ...resolve(metric), citation: resolve(citationMetric), config: suiteConfig };
}

// 本地索引只用于定位。每次使用前仍通过项目 API 检查发布状态和不可变绑定。
async function verifyAssets(prefix, assets) {
  const version = await api(prefix + '/datasets/' + requireId(assets.datasetId) +
    '/versions/' + requireId(assets.versionId));
  const suite = await api(prefix + '/suites/' + requireId(assets.suiteId));
  requireResult(version.id === assets.versionId && version.status === 'PUBLISHED' &&
    version.sampleCount === cases.length && version.splits.EVAL === cases.length &&
    version.contentHash && version.contentHash === assets.contentHash &&
    suite.id === assets.suiteId && suite.datasetId === assets.datasetId &&
    suite.datasetVersionId === version.id && isDeepStrictEqual(suite.evaluatorIds, [metric, citationMetric]) &&
    isDeepStrictEqual(suite.config, suiteConfig),
  '项目数据版本或套件与冻结记录不符');
}

async function prepare(prefix, proof, baseline) {
  const rule = await scoringRule(prefix);
  const samples = datasetJsonl();
  const snapshot = hashObject([proof.fixtureSha256, proof.manifestFingerprint, proof.corpusFingerprint,
    digest(samples), rule]);
  // 合并为一个文件名，避免 Windows 深层临时目录超出路径长度限制。
  const folder = join(runtime, 'assets');
  const index = join(folder, hashObject([hub, projectArg, snapshot]) + '.json');
  await mkdir(folder, { recursive: true });
  await writeFile(join(directory, 'fixture.json'), fixtureBytes);
  await writeFile(join(directory, 'source-manifest.json'), manifestBytes);
  await writeFile(join(directory, 'dataset.jsonl'), samples);

  if (baseline) {
    requireResult(baseline.projectId === projectArg && baseline.hubOrigin === hub &&
      baseline.snapshot === snapshot, '基线项目、来源或评分口径变化，请重新建立基线');
  }
  const identity = { hubOrigin: hub, projectId: projectArg, snapshot, rule, retrieval, sourceProof: proof };
  const cached = await readIndex(index);
  if (cached) return validateBinding(prefix, identity, cached);

  // 文件锁仅保护本机首次建集。核验通过才原子发布，避免并发读到半份 JSON。
  const lock = index + '.lock';
  await writeFile(lock, String(process.pid), { flag: 'wx' });
  let published = false;
  try {
    const installed = await readIndex(index);
    if (installed) return await validateBinding(prefix, identity, installed);
    const binding = baseline ?? await createBinding(prefix, identity, samples);
    const assets = await validateBinding(prefix, identity, binding);
    await writeJson(lock, assets);
    await rename(lock, index);
    published = true;
    return assets;
  } finally {
    if (!published) await unlink(lock);
  }
}

// 换运行目录时可以使用同项目基线的绑定，不从外部清单复制凭证、任务或模型设置。
async function validateBinding(prefix, identity, saved) {
  const { datasetId, versionId, contentHash, suiteId } = saved;
  for (const key of Object.keys(identity)) {
    requireResult(isDeepStrictEqual(saved[key], identity[key]), '项目资产索引与当前环境不符');
  }
  const assets = { ...identity, datasetId, versionId, contentHash, suiteId };
  await verifyAssets(prefix, assets);
  return assets;
}

async function readIndex(index) {
  try {
    return await readJson(index);
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
    return null;
  }
}

async function createBinding(prefix, identity, samples) {
  const dataset = await importDataset(prefix, identity.snapshot.slice(0, 12), samples);
  const suite = await api(prefix + '/suites', 'POST', {
    name: '星笺 holdout_v3', datasetId: dataset.datasetId, datasetVersionId: dataset.versionId,
    evaluatorIds: [metric, citationMetric], config: suiteConfig,
  });
  requireResult(isDeepStrictEqual(await scoringRule(prefix), identity.rule), '建套件期间评判器版本变化');
  return { ...identity, ...dataset, suiteId: requireId(suite.id) };
}

async function resolveSut(prefix, state) {
  const config = {
    authorizationMode: 'RAW', requestTemplate: { question: '$.prompt', topK: '$.topK' }, responsePath: '$.data',
    usageMapping: {
      inputTokens: '$.usage.promptTokens', outputTokens: '$.usage.completionTokens',
      totalTokens: '$.usage.totalTokens', usageComplete: '$.usage.usageComplete',
    },
  };
  const endpoint = state.origin + '/ai/qa';
  // 相同构建及模型可复用登记，语料或调用参数变化必须隔离旧推理缓存。
  const version = 'stellar-' + hashObject([state.stellarBuild, state.models, state.retrieval,
    state.sourceProof.corpusFingerprint, endpoint, state.credentialId, config]);
  const name = '星笺星海问答';
  const found = await api(prefix + '/suts?query=' + version);
  const existing = found.items.find((item) => item.name === name && item.version === version);
  const sut = existing ?? await api(prefix + '/suts', 'POST', {
    name, version, adapterId: 'http-rest', endpoint, credentialRef: state.credentialId, config,
  });
  requireResult(sut.status === 'ACTIVE' && sut.version === version && sut.endpoint === endpoint &&
    sut.adapterId === 'http-rest' && sut.credentialRef === state.credentialId &&
    isDeepStrictEqual(sut.config, config), '星笺 SUT 登记已停用或与配置不符');
  return { sutId: requireId(sut.id), sutVersion: version, usageMapping: config.usageMapping };
}

async function checkTask(state, waitForFinish) {
  const base = pathOfProject(state.projectId) + '/evaluations/' + requireId(state.evalId);
  const task = await until('真实评测', async () => {
    const current = await api(base);
    return !waitForFinish || terminal.has(current.status) ? current : null;
  }, 360);
  requireResult(task.id === state.evalId && task.sutIds.length === 1 && task.sutIds[0] === requireId(state.sutId)
    && (!state.suiteId || task.suiteId === state.suiteId), '任务、套件或被测版本不匹配');
  requireResult(task.status === 'SUCCEEDED' && task.completedSamples === cases.length &&
    task.totalSamples === cases.length, '评测未全量成功，当前状态 ' + task.status + '，请完成任务后再 Export');
  return { base, task };
}

async function run() {
  const proof = await readJson(join(directory, 'sources.json'));
  checkProof(proof);
  const prefix = pathOfProject(projectArg);
  const baseline = baselineDir !== '-' ? await readJson(join(baselineDir, 'run.json')) : null;
  const assets = await prepare(prefix, proof, baseline);
  if (action === 'Prepare') {
    await writeJson(join(directory, 'assets.json'), assets);
    console.log('已准备星笺套件：' + assets.suiteId);
    return;
  }
  const state = { ...assets, origin: localOrigin(stellar.Origin, 'https:'), credentialId: requireId(credentialArg),
    stellarBuild: build, chatModel: stellar.ChatModel, embeddingModel: stellar.EmbeddingModel,
    models: stellar.Models, performanceMode };
  requireResult(build && build !== '-' && /^[a-zA-Z0-9._+-]{1,128}$/.test(build), '缺少有效的星笺构建标识');
  if (baseline) {
    requireResult(baseline.suiteId === state.suiteId && baseline.versionId === state.versionId,
      '基线与当前套件不一致');
    await checkTask(baseline, false);
    state.baseline = { evalId: baseline.evalId, sutId: baseline.sutId, stellarBuild: baseline.stellarBuild };
  }
  const ollama = localOrigin(stellar.OllamaOrigin, 'http:');
  const tags = await fetch(ollama + '/api/tags', { redirect: 'error', signal: AbortSignal.timeout(10_000) });
  const installed = (await tags.json()).models;
  state.models = [state.chatModel, state.embeddingModel].map((name) => {
    const hash = state.models.find((model) => model.name === name)?.digest;
    requireResult(tags.ok && hash && installed.some((model) => model.name === name && model.digest === hash),
      '模型摘要与星笺启动记录不符');
    return { name, digest: hash };
  });
  Object.assign(state, await resolveSut(prefix, state));
  // 预热在完成来源、基线和部署核对之后执行。
  const warm = await fetch(ollama + '/api/chat', {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, redirect: 'error',
    body: JSON.stringify({ model: state.chatModel, messages: [{ role: 'user', content: '只答：就绪' }],
      stream: false, options: { num_predict: 8 } }),
    signal: AbortSignal.timeout(90_000),
  });
  requireResult(warm.ok && (await warm.json()).done, '本地生成模型预热失败');
  const key = randomUUID();
  const task = await api(prefix + '/evaluations', 'POST', {
    name: '星笺本地 holdout_v3 ' + key.slice(0, 12), suiteId: state.suiteId, sutIds: [state.sutId],
    concurrency: 2, samplingRate: 1, tokenBudget: 100000, performanceMode,
  }, key);
  state.evalId = requireId(task.id);
  await writeJson(runFile, state, { flag: 'wx' });
  console.log('开始全量真实评测：' + state.evalId);
  await saveReport(state);
}

async function saveReport(state) {
  requireResult(state.hubOrigin === hub && (projectArg === '-' || state.projectId === projectArg),
    '运行记录与当前 Hub 或项目不符');
  checkProof(state.sourceProof);
  const { base, task } = await checkTask(state, action === 'Run');
  const details = await api(base + '/report/samples/export?sutId=' + state.sutId);
  const { rows, observations } = parseDetails(details, state, cases);
  await writeJson(join(directory, 'evaluation.json'), task);
  const report = await api(base + '/report');
  await writeJson(join(directory, 'report.json'), report);
  await writeFile(join(directory, 'report.md'), await api(base + '/report/export?format=md'));
  const passed = await exportResults({ cases, manifest, rows, directory, state, metric });
  // 旧任务从未配置标准计量，不用响应自报值补写历史账目。
  if (state.usageMapping) observations.usage = verifyUsage(rows, report);
  await writeJson(join(directory, 'observations.json'), { taskId: state.evalId, ...observations });
  if (state.baseline) {
    for (const id of state.rule?.citation ? [metric, citationMetric] : [metric]) {
      const query = new URLSearchParams({ baselineTaskId: requireId(state.baseline.evalId),
        baselineSutId: requireId(state.baseline.sutId), candidateSutId: state.sutId, metric: id, pageSize: '50' });
      const diff = await api(base + '/comparison?' + query);
      await exportComparison(diff, state, rows, directory, id);
    }
  }
  console.log('已导出 Hub 报告：' + directory);
  requireResult(passed, '正文引用或结构验收未全部通过，已保存核验明细');
}

localOrigin(hub, 'http:');
requireResult(cases.length === 16 && new Set(cases.map((sample) => sample.caseId)).size === 16,
  'holdout_v3 必须包含 16 道不同题目');
await login();
if (action === 'Initialize') await initialize();
else if (action === 'Run' || action === 'Prepare') await run();
else if (action === 'Export') await saveReport(await readJson(runFile));
else throw new Error('需要 Initialize、Prepare、Run 或 Export');
