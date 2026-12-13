// 仅用于隔离的回环测试环境。合成 SUT 自行计数，真实服务负责导入、调度、缓存和结算。
import { randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { createServer } from 'node:http';
import { setTimeout as wait } from 'node:timers/promises';
import { pathToFileURL } from 'node:url';

const usage = { prompt_tokens: 10, completion_tokens: 2 };
const perSample = usage.prompt_tokens + usage.completion_tokens;
const concurrency = 4;
const sampleCount = 24;
const ids = Array.from({ length: sampleCount }, (_, i) => 'sample-' + (i + 1));
const fullBudget = perSample * sampleCount;
const terminal = new Set(['SUCCEEDED', 'PAUSED', 'CANCELLED', 'FAILED']);

// 不向调用方回显 HTTP 正文、Cookie、连接串或包含凭据的异常。
class DrillError extends Error {}
function check(condition, label) {
  if (!condition) throw new DrillError(label);
}

function id(value) {
  check(typeof value === 'string' && /^[a-zA-Z0-9_-]{1,128}$/.test(value), '服务返回的资源标识无效');
  return value;
}

export function localOrigin(value) {
  check(typeof value === 'string' && /^http:\/\/127\.0\.0\.1:\d{1,5}\/?$/.test(value),
    '仅允许带端口的本机 IPv4 回环原点');
  const url = new URL(value);
  check(url.port && Number(url.port) >= 1024, '需要独立的本机测试端口');
  return url.origin;
}

// 所有写操作仅针对本轮新建项目。每次使用同一登录会话的 CSRF 令牌，拒绝重定向。
async function login(gateway, username, password) {
  const cookies = new Map();
  async function request(path, method = 'GET', body, key) {
    const headers = {};
    if (cookies.size) headers.Cookie = [...cookies].map(([k, v]) => k + '=' + v).join('; ');
    if (method === 'POST') headers['X-XSRF-TOKEN'] = cookies.get('XSRF-TOKEN');
    if (key) headers['Idempotency-Key'] = key;
    if (body && !(body instanceof FormData)) {
      headers['Content-Type'] = 'application/json';
      body = JSON.stringify(body);
    }
    const response = await fetch(gateway + path, {
      method, headers, body, redirect: 'error', signal: AbortSignal.timeout(30_000),
    });
    for (const raw of response.headers.getSetCookie()) {
      const pair = raw.split(';', 1)[0];
      const index = pair.indexOf('=');
      if (index > 0) cookies.set(pair.slice(0, index), pair.slice(index + 1));
    }
    if (path === '/api/v1/auth/me' && response.status === 401) {
      await response.body?.cancel();
      return;
    }
    if (!response.ok) {
      const error = await response.json().catch(() => null);
      const code = /^[A-Z_]{1,60}$/.test(error?.code) ? error.code : '';
      throw new DrillError([method, path, response.status, code].join(' '));
    }
    if (response.status !== 204) return response.json();
  }
  await request('/api/v1/auth/me');
  check(cookies.has('XSRF-TOKEN'), '未取得 CSRF 令牌');
  await request('/api/v1/auth/login', 'POST', { username, password });
  const project = await request('/api/v1/projects', 'POST', {
    name: '推理负载演练 ' + randomUUID().slice(0, 8), description: '合成数据，独立结算',
  });
  const prefix = '/api/v1/projects/' + id(project.id);
  return {
    project: project.id,
    get: path => request(prefix + path),
    post: (path, body, key) => request(prefix + path, 'POST', body, key),
  };
}

async function until(label, read) {
  const deadline = performance.now() + 90_000;
  do {
    const ready = await read();
    if (ready) return ready;
    await wait(300);
  } while (performance.now() < deadline);
  throw new DrillError(label + '没有在时限内完成');
}

async function publish(api) {
  const dataset = await api.post('/datasets', { name: '合成算术样本', description: '', modality: 'TEXT' });
  const path = '/datasets/' + id(dataset.id);
  const lines = ids.map((key, i) => JSON.stringify({ id: key, prompt: 'sum:' + (i + 1) })).join('\n');
  const form = new FormData();
  form.set('file', new Blob([lines + '\n'], { type: 'application/x-ndjson' }), 'batch.jsonl');
  form.set('version', 'v1');
  form.set('split', 'EVAL');
  const task = await api.post(path + '/imports', form, randomUUID());
  await until('样本导入', async () => {
    const result = await api.get(path + '/imports/' + id(task.id));
    if (!terminal.has(result.status)) return false;
    check(result.status === 'SUCCEEDED', '样本导入未成功');
    return true;
  });
  const { items } = await api.get(path + '/versions');
  const version = items.find(v => v.version === 'v1' && v.importComplete);
  check(version?.splits?.EVAL === sampleCount && version.sampleCount === sampleCount, '样本分区或数量错误');
  const scope = path + '/versions/' + id(version.id);
  await api.post(scope + '/leakage-scans', {}, randomUUID());
  await until('防泄漏扫描', async () => {
    const scan = await api.get(scope + '/leakage-scans');
    check(scan.status !== 'FAILED', '防泄漏扫描未通过');
    return scan.status === 'PASSED' && scan.scannedCount === sampleCount;
  });
  await api.post(scope + '/review', {
    privacyPassed: true, privacyEvidence: 'MANUAL_ATTESTATION', noSensitiveFieldsConfirmed: true,
    leakagePassed: true, reason: '本次程序生成的整数算术输入，无人员信息或真实业务数据',
  });
  const published = await api.post(scope + '/publish', {});
  check(published.status === 'PUBLISHED', '发布失败');
  return { datasetId: dataset.id, datasetVersionId: version.id };
}

// 只接收本轮模型的合成请求。第三条样本第一次返回不可重试错误，保留其余成功断点。
function createFixture(model) {
  const calls = new Map();
  let active = 0;
  let peak = 0;
  let invalid = 0;
  const server = createServer(async (request, response) => {
    try {
      if (request.method !== 'POST' || request.url !== '/v1/chat/completions' || request.headers.authorization) {
        throw new Error();
      }
      let body = '';
      for await (const chunk of request) {
        body += chunk;
        if (body.length > 4096) throw new Error();
      }
      const input = JSON.parse(body);
      const number = Number(/^sum:(\d+)$/.exec(input.messages[0].content)?.[1]);
      const key = ids[number - 1];
      if (!key || input.model !== model || input.stream) throw new Error();
      calls.set(key, (calls.get(key) ?? 0) + 1);
      active++;
      peak = Math.max(active, peak);
      await wait(60);
      active--;
      response.setHeader('Content-Type', 'application/json');
      if (key === ids[2] && calls.get(key) === 1) {
        response.writeHead(400).end('{}');
      } else {
        // 返回调用序号，使后续复评能够识别性能模式是否污染了原有缓存。
        const content = String(number + 1) + '@' + calls.get(key);
        response.end(JSON.stringify({ choices: [{ message: { role: 'assistant', content } }], usage }));
      }
    } catch {
      invalid++;
      response.writeHead(400).end();
    }
  });
  return {
    server,
    snapshot() {
      check(!active && !invalid, '测试服务存在未完成或无效请求');
      return { calls: new Map(calls), peak };
    },
  };
}

// 只读独立测试库，按项目和任务过滤。只取核对所需字段，FINAL 排除历史重试行。
async function details(analytics, project, task) {
  const query = [
    'SELECT sample_id, dataset_version_id, target_id, revision, error_code, input_tokens, output_tokens,',
    "JSONExtractRaw(prediction_json, 'reporting') AS usage_json,",
    "JSONExtractString(prediction_json, 'output', 'text') AS answer",
    'FROM eval_sample_results FINAL',
    "WHERE project_id='" + id(project) + "' AND eval_task_id='" + id(task) + "'",
    'LIMIT ' + (sampleCount + 1) + ' FORMAT JSONEachRow',
  ].join(' ');
  const response = await fetch(analytics.origin, {
    method: 'POST', headers: { Authorization: 'Basic ' + analytics.auth },
    body: query, redirect: 'error', signal: AbortSignal.timeout(15_000),
  });
  check(response.ok, 'ClickHouse 明细核对失败');
  const lines = (await response.text()).trim();
  return lines ? lines.split('\n').map(line => JSON.parse(line)) : [];
}

// 每个阶段按全部样本逐项检查，防止总量正确但错样本重放、重复计费或命中错误版本。
export function verifyTask(phase, task, rows, binding) {
  const pause = phase === 'pause';
  const exceeded = phase === 'overage';
  const cached = phase === 'warm' || phase === 'afterFresh';
  const fresh = exceeded || phase === 'fresh';
  const expectedStatus = pause ? 'PAUSED' : exceeded ? 'FAILED' : 'SUCCEEDED';
  const samples = exceeded ? 1 : sampleCount;
  const billed = cached ? 0 : (samples - Number(pause)) * perSample;
  const cp = task.checkpoint;
  check(task.status === expectedStatus, phase + ' 终态不符 ' + task.status);
  check(task.tokens === billed && cp?.actualTokens === billed, phase + ' 任务用量错误');
  check(cp.total === sampleCount && cp.completed === samples - Number(pause) &&
    cp.failed === Number(pause) && cp.performanceMode === fresh, phase + ' 断点不符');
  check(cp.tokenBudget === (exceeded ? 1 : fullBudget) &&
    cp.overageTokens === (exceeded ? perSample - 1 : 0), phase + ' 预算或超额错误');
  check(!exceeded || task.error === 'TOKEN_BUDGET_EXCEEDED', '超预算任务缺少明确原因');
  check(rows.length === samples && new Set(rows.map(row => row.sample_id)).size === samples,
    phase + ' 样本缺失或重复');
  let hits = 0;
  let total = 0;
  let unknownHistory = 0;
  for (const row of rows) {
    const index = ids.indexOf(row.sample_id);
    check(index >= 0 && row.dataset_version_id === binding.datasetVersionId &&
      row.target_id === binding.targetId, phase + ' 明细归属错误');
    check(Number(row.revision) === (phase === 'resume' && index === 2 ? 2 : 1), phase + ' 修订号错误');
    if (pause && index === 2) {
      check(row.error_code && !row.usage_json, '失败样本不应计费');
      continue;
    }
    const call = 1 + Number(index === 2) + Number(fresh) + Number(exceeded);
    check(row.error_code === null && row.answer === String(index + 2) + '@' + call, phase + ' 返回内容或缓存版本不符');
    check(Number(row.input_tokens) === usage.prompt_tokens && Number(row.output_tokens) === usage.completion_tokens,
      phase + ' 原始用量不符');
    const meter = JSON.parse(row.usage_json);
    check(meter.cacheHit === Number(cached), phase + ' 缓存命中状态错误');
    if (phase === 'resume' && index === 2) {
      // 首次返回错误时未报告用量。累计成本保持未知，只对账续跑时实际返回的用量。
      check(meter.sutUsageUnknown === true && meter.billedInputTokens === null &&
        meter.billedOutputTokens === null && meter.cost === null, '失败历史未按未知用量记录');
      unknownHistory++;
      total += Number(row.input_tokens) + Number(row.output_tokens);
      continue;
    }
    check(meter.sutUsageUnknown === false &&
      meter.billedInputTokens === (cached ? 0 : usage.prompt_tokens) &&
      meter.billedOutputTokens === (cached ? 0 : usage.completion_tokens), phase + ' 缓存或明细计费不一致');
    hits += meter.cacheHit;
    total += meter.billedInputTokens + meter.billedOutputTokens;
  }
  check(total === billed, phase + ' 明细与任务用量不符');
  return { phase, taskId: task.id, status: task.status, samples, hits, unknownHistory, knownTokens: billed };
}

export function verifyQuota(quota, expectedUsed, expectedReserved, month) {
  check(quota.month === month && quota.monthlyTokensUsed === expectedUsed &&
    quota.monthlyTokensReserved === expectedReserved, '项目月账或预占不符');
}

// 同一故障任务的暂停和续跑共用一个任务号，月账只在终态结算一次。
async function measure(api, analytics, fixture, binding) {
  const baseline = await api.get('/quota');
  check(/^\d{4}-\d{2}$/.test(baseline.month), '项目月账月份缺失');
  verifyQuota(baseline, 0, 0, baseline.month);
  const phases = [];
  const taskIds = new Set();
  // 与任务轮询同时采样，保留实际观测的峰值，不把缺失值伪装成零。
  const observations = { samples: 0, maxQueued: 0, maxPendingAnalytics: 0 };
  async function observe() {
    const snapshot = await api.get('/operations');
    const queued = snapshot.tasks?.queued;
    const pending = snapshot.pendingAnalytics;
    check(Number.isSafeInteger(queued) && queued >= 0 && Number.isSafeInteger(pending) && pending >= 0 &&
      Array.isArray(snapshot.alerts) && !snapshot.alerts.includes('ANALYTICS_UNAVAILABLE'), '运行时监控采集不完整');
    observations.samples++;
    observations.maxQueued = Math.max(observations.maxQueued, queued);
    observations.maxPendingAnalytics = Math.max(observations.maxPendingAnalytics, pending);
    return snapshot;
  }
  const submit = async (name, fresh = false, budget = fullBudget) => {
    const key = randomUUID();
    const body = { ...binding, name, concurrency: budget === 1 ? 1 : concurrency,
      tokenBudget: budget, performanceMode: fresh };
    const send = () => api.post('/evaluations/inference', body, key);
    const receipt = await send();
    const task = id(receipt.id);
    check(!taskIds.has(task), '不同提交意外合并');
    taskIds.add(task);
    check((await send()).id === task, '幂等重提返回了其他任务');
    return task;
  };
  async function inspect(phase, taskId) {
    const task = await until(phase, async () => {
      const [current] = await Promise.all([api.get('/tasks/' + taskId), observe()]);
      check(current.id === taskId, '读取了其他任务');
      return terminal.has(current.status) ? current : null;
    });
    const rows = await details(analytics, api.project, taskId);
    return verifyTask(phase, task, rows, binding);
  }
  async function stage(action, charged, reserved, expectedSamples) {
    const before = fixture.snapshot();
    const start = performance.now();
    const results = await action();
    const elapsedMs = Math.ceil(performance.now() - start);
    const current = fixture.snapshot();
    const counts = ids.map(key => (current.calls.get(key) ?? 0) - (before.calls.get(key) ?? 0));
    const calls = counts.reduce((a, b) => a + b, 0);
    check(calls === expectedSamples && counts.every(n => n === 0 || n === 1), '下游调用缺失或重复执行');
    if (results[0].phase === 'resume') check(counts[2] === 1, '续跑没有只补失败样本');
    const quota = await api.get('/quota');
    verifyQuota(quota, charged, reserved, baseline.month);
    phases.push({ tasks: results, elapsedMs, calls, monthlyTokensUsed: charged, reservedTokens: reserved });
  }
  let paused;
  await stage(async () => {
    paused = await submit('冷缓存与单样本故障');
    return [await inspect('pause', paused)];
  }, 0, fullBudget, sampleCount);
  await stage(async () => {
    await api.post('/tasks/' + paused + '/resume', {});
    return [await inspect('resume', paused)];
  }, fullBudget, 0, 1);
  await stage(async () => {
    // 三次独立提交允许同时在途；不假设服务端一定会同时领取三个任务。
    const tasks = await Promise.all([1, 2, 3].map(i => submit('缓存复评 ' + i)));
    return Promise.all(tasks.map(task => inspect('warm', task)));
  }, fullBudget, 0, 0);
  await stage(async () => [await inspect('fresh', await submit('性能模式', true))],
    2 * fullBudget, 0, sampleCount);
  await stage(async () => [await inspect('afterFresh', await submit('性能模式后的复评'))],
    2 * fullBudget, 0, 0);
  await stage(async () => [await inspect('overage', await submit('单并发超预算', true, 1))],
    2 * fullBudget + perSample, 0, 1);
  const snapshot = fixture.snapshot();
  check(snapshot.peak >= 2 && snapshot.peak <= concurrency, '没有观测到预期范围内的样本并发');
  const ops = await observe();
  check(ops.pendingAnalytics === 0 && ops.tasks.queued === 0 && ops.tasks.overageTokens === perSample - 1 &&
    ops.alerts.includes('TOKEN_OVERAGE'), '监控积压或超额告警未闭环');
  return { phases, observations, distinctTasks: taskIds.size, peakSutConcurrency: snapshot.peak,
    pendingAnalytics: ops.pendingAnalytics, overageTokens: ops.tasks.overageTokens };
}

async function run() {
  const env = process.env;
  const gateway = localOrigin(env.HUB_LOAD_GATEWAY);
  const origin = localOrigin(env.HUB_LOAD_CLICKHOUSE);
  const sut = localOrigin('http://127.0.0.1:' + env.HUB_LOAD_SUT_PORT);
  check(new Set([gateway, origin, sut]).size === 3, '网关、分析库和被测服务端口必须独立');
  check(env.HUB_LOAD_USERNAME && env.HUB_LOAD_PASSWORD && env.HUB_LOAD_CH_USERNAME &&
    env.HUB_LOAD_CH_PASSWORD, '缺少专用测试账号或分析库凭据');
  const database = env.HUB_LOAD_CH_DATABASE ?? 'default';
  check(/^[A-Za-z_][A-Za-z0-9_]*$/.test(database), '无效的隔离分析库名');
  const analytics = { origin: origin + '/?database=' + database,
    auth: Buffer.from(env.HUB_LOAD_CH_USERNAME + ':' + env.HUB_LOAD_CH_PASSWORD).toString('base64') };
  const model = 'drill-' + randomUUID();
  const started = new Date().toISOString();
  const fixture = createFixture(model);
  fixture.server.listen(Number(new URL(sut).port), '127.0.0.1');
  await once(fixture.server, 'listening');
  try {
    const api = await login(gateway, env.HUB_LOAD_USERNAME, env.HUB_LOAD_PASSWORD);
    const dataset = await publish(api);
    const target = await api.post('/suts', {
      name: '合成算术计量服务', version: model, adapterId: 'openai-compatible',
      endpoint: sut + '/v1/chat/completions', config: { model, stream: false, maxTokens: 16 },
    });
    const binding = { ...dataset, targetId: id(target.id) };
    const result = await measure(api, analytics, fixture, binding);
    console.log(JSON.stringify({ status: 'PASS', scope: 'isolated-synthetic-inference',
      started, projectId: api.project, ...binding, sampleCount, concurrency, ...result }, null, 2));
  } finally {
    fixture.server.close();
    fixture.server.closeAllConnections();
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  run().catch(error => {
    console.error(error instanceof DrillError ? error.message : '推理演练运行异常，请检查隔离服务及响应格式');
    process.exitCode = 1;
  });
}
