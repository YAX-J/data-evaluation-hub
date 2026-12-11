import { createHash, randomUUID } from 'node:crypto';
import { readFile, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { setTimeout as wait } from 'node:timers/promises';
import { exportResults } from './verify-report.mjs';

const [action, directory, runtime, hub, fixture, projectArg, credentialArg] = process.argv.slice(2);
const runFile = join(directory, 'run.json');
const stellar = JSON.parse(await readFile(join(runtime, 'stellar-services.json'), 'utf8'));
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
  const value = result && response.headers.get('content-type')?.includes('json') ? JSON.parse(result) : result;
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
  await api('/api/v1/auth/login', 'POST', {
    username: process.env.HUB_BOOTSTRAP_USERNAME, password: process.env.HUB_BOOTSTRAP_PASSWORD,
  });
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
const saveRun = (state) => writeFile(runFile, JSON.stringify(state, null, 2) + '\n');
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
  await writeFile(join(runtime, 'hub-connection.json'), JSON.stringify(connection, null, 2) + '\n', { flag: 'wx' });
  console.log('项目凭证引用已保存，请在评测引擎将该引用绑定到星笺原点。');
  console.log(JSON.stringify(connection));
}

function datasetJsonl() {
  return cases.map((sample) => {
    const answerable = sample.expectedPostIds.length > 0;
    const citations = answerable ? { type: 'array', contains: {
      type: 'object', required: ['kind', 'postId'],
      properties: { kind: { const: 'post' }, postId: { enum: sample.expectedPostIds.flatMap((id) => [id, String(id)]) } },
    } } : { type: 'array' };
    return JSON.stringify({
      id: sample.caseId, prompt: sample.question, topK: 5,
      expectedPostIds: sample.expectedPostIds, expectedAnswer: sample.expectedAnswer,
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

async function importDataset(prefix, runName) {
  const dataset = await api(prefix + '/datasets', 'POST', {
    name: 'stellar-ink holdout_v3 ' + runName, description: '冻结问答题与结构评判条件', modality: 'TEXT',
  });
  const path = prefix + '/datasets/' + requireId(dataset.id);
  const samples = datasetJsonl();
  await writeFile(join(directory, 'dataset.jsonl'), samples);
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
    leakagePassed: true, reason: '冻结题集仅含已校验的公开问题、来源标识、参考事实及结构评判条件',
  });
  const published = await api(scope + '/publish', 'POST', {});
  requireResult(published.status === 'PUBLISHED', '数据版本尚未发布');
  return { datasetId: dataset.id, versionId: version.id };
}

async function run() {
  const proof = JSON.parse(await readFile(join(directory, 'sources.json'), 'utf8'));
  requireResult(proof.validated && proof.fixtureSha256 === digest(fixtureBytes) &&
    proof.manifestFingerprint === digest(manifestBytes) &&
    JSON.stringify(proof.caseIds) === JSON.stringify(cases.map((sample) => sample.caseId).sort()), '冻结题集或来源证明有变化');
  const origin = localOrigin(stellar.Origin, 'https:');
  const state = { hubOrigin: hub, origin, projectId: requireId(projectArg), credentialId: requireId(credentialArg),
    chatModel: stellar.ChatModel, embeddingModel: stellar.EmbeddingModel, models: stellar.Models, sourceProof: proof };
  // 预热本地模型权重，避免把冷加载耗时计入第一道题的 Hub 请求。
  const ollama = localOrigin(stellar.OllamaOrigin, 'http:');
  const warm = await fetch(ollama + '/api/chat', {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, redirect: 'error',
    body: JSON.stringify({ model: state.chatModel, messages: [{ role: 'user', content: '只答：就绪' }],
      stream: false, options: { num_predict: 8 } }),
    signal: AbortSignal.timeout(90_000),
  });
  requireResult(warm.ok && (await warm.json()).done, '本地生成模型预热失败');
  const prefix = pathOfProject(state.projectId);
  const runName = randomUUID();
  await writeFile(join(directory, 'fixture.json'), fixtureBytes);
  await writeFile(join(directory, 'source-manifest.json'), manifestBytes);
  Object.assign(state, await importDataset(prefix, runName.slice(0, 12)));
  await saveRun(state);
  const sut = await api(prefix + '/suts', 'POST', {
    name: '星笺星海问答', version: 'holdout-v3-' + runName, adapterId: 'http-rest', endpoint: origin + '/ai/qa',
    credentialRef: state.credentialId, config: {
      authorizationMode: 'RAW', requestTemplate: { question: '$.prompt', topK: '$.topK' }, responsePath: '$.data',
    },
  });
  state.sutId = requireId(sut.id);
  const suite = await api(prefix + '/suites', 'POST', {
    name: '星笺 holdout_v3', datasetId: state.datasetId, datasetVersionId: state.versionId,
    evaluatorIds: [metric], config: {},
  });
  const task = await api(prefix + '/evaluations', 'POST', {
    name: '星笺本地 holdout_v3 ' + runName.slice(0, 12), suiteId: requireId(suite.id), sutIds: [state.sutId],
    concurrency: 2, samplingRate: 1, tokenBudget: 100000,
  }, randomUUID());
  state.evalId = requireId(task.id);
  await saveRun(state);
  console.log('开始全量真实评测：' + state.evalId);
  await saveReport(state);
}

async function saveReport(state) {
  requireResult(state.hubOrigin === hub, '运行记录与当前 Hub 原点不符');
  requireResult(state.sourceProof?.fixtureSha256 === digest(fixtureBytes) &&
    state.sourceProof?.manifestFingerprint === digest(manifestBytes), '题集或来源清单与原运行不符');
  const base = pathOfProject(state.projectId) + '/evaluations/' + requireId(state.evalId);
  const task = await until('真实评测', async () => {
    const current = await api(base);
    return terminal.has(current.status) ? current : null;
  }, 360);
  const scores = await api(base + '/scores?page=1&pageSize=50');
  await writeFile(join(directory, 'evaluation.json'), JSON.stringify(task, null, 2));
  await writeFile(join(directory, 'scores.json'), JSON.stringify(scores, null, 2));
  const report = await api(base + '/report');
  await writeFile(join(directory, 'report.json'), JSON.stringify(report, null, 2));
  await writeFile(join(directory, 'report.md'), await api(base + '/report/export?format=md'));
  console.log('已导出 Hub 报告：' + directory);
  requireResult(task.status === 'SUCCEEDED' && task.completedSamples === cases.length, '运行未完成，已保留当前报告与评分');
  await exportResults({ cases, manifest, scores, directory, state, metric });
}

localOrigin(hub, 'http:');
requireResult(cases.length === 16 && new Set(cases.map((sample) => sample.caseId)).size === 16, 'holdout_v3 必须包含 16 道不同题目');
await login();
if (action === 'Initialize') await initialize();
else if (action === 'Run') await run();
else if (action === 'Export') await saveReport(JSON.parse(await readFile(runFile, 'utf8')));
else throw new Error('需要 Initialize、Run 或 Export');
