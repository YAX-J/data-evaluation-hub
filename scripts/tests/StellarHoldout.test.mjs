// 使用独立回环端口与合成题集，覆盖实际命令行、HTTP 契约和磁盘归档，测试不访问开发数据库。
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { createHash, randomUUID } from 'node:crypto';
import { mkdir, mkdtemp, readFile, rename, rm, writeFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import { join } from 'node:path';
import { test } from 'node:test';
import { promisify } from 'node:util';
import { fileURLToPath } from 'node:url';
import { exportComparison, parseDetails, verifyUsage } from '../stellar-holdout/verify-report.mjs';

const exec = promisify(execFile);
const script = fileURLToPath(new URL('../stellar-holdout/run.mjs', import.meta.url));
const entry = fileURLToPath(new URL('../Invoke-StellarHoldout.ps1', import.meta.url));
const hash = (bytes) => createHash('sha256').update(bytes).digest('hex');
const json = async (path) => JSON.parse(await readFile(path, 'utf8'));
const metric = 'hub.metric.json-schema';
const citation = 'hub.metric.stellar-citation';
const cases = Array.from({ length: 16 }, (_, i) => ({
  caseId: 'case-' + i, question: '合成提问' + i, expectedPostIds: i < 8 ? [123] : [],
  expectedAnswer: i < 8 ? '合成原句' : null,
}));
const fixture = JSON.stringify({ cases });
const manifest = JSON.stringify({
  bindings: [{ caseIds: cases.slice(0, 9).map((sample) => sample.caseId), kind: 'post', id: 123,
    version: 'test-v1', quotes: ['合成原句'] }],
  absent: [{ caseIds: ['case-9'], title: '不存在的文章' }],
});
const proof = {
  validated: true, fixtureSha256: hash(fixture), manifestFingerprint: hash(manifest),
  corpusFingerprint: hash('语料'), caseIds: cases.map((item) => item.caseId).sort(),
};
const details = (state, cacheHit = 0) => cases.map(({ caseId, expectedAnswer }) => ({
  sampleId: caseId, sampleHash: hash(caseId), sutId: state.sutId, datasetVersionId: state.versionId,
  split: 'EVAL', errorCode: '', scores: { [metric]: 1, [citation]: 1 }, reasons: { [metric]: '正常', [citation]: '正常' },
  prediction: {
    sampleId: caseId, sutVersion: state.sutVersion, usageComplete: true, inputTokens: 10, outputTokens: 2,
    reporting: { cacheHit, sutUsageUnknown: false, billedInputTokens: cacheHit ? 0 : 10, billedOutputTokens: cacheHit ? 0 : 2 },
    output: expectedAnswer ? {
      answer: '合成原句 [1]', citations: [{ kind: 'post', postId: 123, snippet: '合成原句', chunkIndex: 0 }],
      doneReason: 'stop', evidenceSufficient: true, usage: { model: 'chat' },
    } : { answer: '文章里没有找到依据。', doneReason: 'refused', evidenceSufficient: false, citations: [] },
  },
}));
const lines = (rows) => rows.map((row) => JSON.stringify(row)).join('\r\n') + '\r\n';

test('逐行读出全部评分，拒绝不完整、混入其他版本和错误的缓存观测', () => {
  const state = { sutId: randomUUID(), versionId: randomUUID(), sutVersion: 'test' };
  const rows = details(state);
  const parse = (input) => parseDetails(lines(input), state, cases);
  assert.equal(parse(rows).observations.actualSamples, 16);
  assert.throws(() => parse(rows.slice(1)), /缺少/);
  assert.throws(() => parse([...rows, rows[0]]), /重复/);
  for (const patch of [{ sampleId: 'unknown' }, { sutId: randomUUID() }, { datasetVersionId: randomUUID() },
    { split: 'TRAIN' }, { prediction: { sampleId: 'unknown' } }]) {
    assert.throws(() => parse([{ ...rows[0], ...patch }, ...rows.slice(1)]), /题号|版本/);
  }
  assert.throws(() => parseDetails('{"bad":', state, cases), /格式/);
  assert.equal(parse(details(state, 1)).observations.cacheHits, 16);
  state.performanceMode = true;
  assert.throws(() => parse(details(state, 1)), /性能模式/);
  delete rows[0].prediction.reporting;
  assert.throws(() => parse(rows), /缺少调用观测/);
});

test('逐题断点对账区分缓存、续跑、部分上报与未知总量，拒绝虚报用量', () => {
  const rows = details({}, 1);
  const report = { usage: { inputTokens: 7, outputTokens: 2 } };
  Object.assign(rows[0].prediction.reporting, { billedInputTokens: 7, billedOutputTokens: 2 });
  assert.deepEqual(verifyUsage(rows, report), { ...report.usage, incompleteSamples: 0, unmeteredSamples: 0 });
  rows[1].prediction.usageComplete = false;
  assert.equal(verifyUsage(rows, report).incompleteSamples, 1);
  rows[2].prediction.reporting.sutUsageUnknown = true;
  assert.throws(() => verifyUsage(rows, report), /不一致/);
  report.usage = { inputTokens: null, outputTokens: null };
  assert.equal(verifyUsage(rows, report).unmeteredSamples, 1);
  rows[0].prediction.reporting.billedOutputTokens = -1;
  assert.throws(() => verifyUsage(rows, report), /非负/);
  delete rows[0].prediction.usageComplete;
  assert.throws(() => verifyUsage(rows, report), /完整性标记/);
});

function comparison(baselineSutId, candidateSutId) {
  return {
    baselineSutId, candidateSutId, metric, total: 16,
    improved: 0, unchanged: 16, regressed: 0, baselineOnly: 0, candidateOnly: 0, unscored: 0,
    items: cases.map(({ caseId }) => ({ sampleId: caseId, baselineScore: 1, candidateScore: 1, delta: 0 })),
  };
}

test('拒绝跨版本、漏配、重复题号、缺失评分与汇总不一致的对比', async () => {
  const state = { evalId: randomUUID(), sutId: randomUUID(), baseline: { evalId: randomUUID(), sutId: randomUUID() } };
  const diff = comparison(state.baseline.sutId, state.sutId);
  for (const patch of [{ candidateSutId: randomUUID() }, { baselineOnly: 1 }, { candidateOnly: 1 },
    { unscored: 1 }, { items: diff.items.slice(1) }, { items: [...diff.items.slice(1), diff.items[1]] },
    { improved: 1 }]) {
    await assert.rejects(exportComparison({ ...diff, ...patch }, state, details(state), '', metric),
      /配对|重复|汇总/);
  }
});

// 每个用例有自己的目录和服务，明确拒绝脚本意外访问的端点。
async function setup(t) {
  // 和实际运行目录使用同一文件系统，覆盖索引文件的原子重命名。
  const target = fileURLToPath(new URL('../../target/', import.meta.url));
  await mkdir(target, { recursive: true });
  const root = await mkdtemp(join(target, 'stellar-hub-'));
  t.after(() => rm(root, { recursive: true, force: true }));
  const project = randomUUID();
  const credential = randomUUID();
  const models = ['chat', 'embedding'].map((name) => ({ name, digest: hash(name) }));
  const db = { version: '1.0.0', datasets: [], suites: [], suts: [], tasks: [], exports: [], warm: 0 };
  const prefix = '/api/v1/projects/' + project;
  const server = createServer(async (request, response) => {
    const send = (data, type = 'application/json', status = 200) => {
      response.writeHead(status, { 'Content-Type': type });
      response.end(type === 'application/json' ? JSON.stringify(data) : data);
    };
    const url = new URL(request.url, 'http://localhost');
    const path = url.pathname;
    const post = request.method === 'POST';
    const chunks = [];
    for await (const part of request) chunks.push(part);
    const raw = Buffer.concat(chunks).toString();
    const body = raw && request.headers['content-type'] === 'application/json' ? JSON.parse(raw) : {};
    if (path === '/api/v1/auth/me') return send({}, 'application/json', 401);
    if (path === '/api/v1/auth/login' && body.username === 'member' && body.password === 'local-test') {
      response.setHeader('Set-Cookie', ['SESSION=local', 'XSRF-TOKEN=test']);
      return send({});
    }
    if (path === '/api/v1/auth/login') return send({}, 'application/json', 401);
    if (path === '/api/tags') return send({ models });
    if (path === '/api/chat') {
      db.warm++;
      return send({ done: true });
    }
    if (!path.startsWith(prefix + '/') || !request.headers.cookie?.includes('SESSION=local') ||
        (post && request.headers['x-xsrf-token'] !== 'test')) return send({}, 'application/json', 403);
    const route = path.slice(prefix.length);
    if (route === '/plugin-catalog') {
      return send((db.legacy ? [metric] : [metric, citation]).map((pluginId) => ({
        descriptor: { kind: 'EVALUATOR', capability: 'POINTWISE', pluginId,
          version: pluginId === metric ? db.version : db.citationVersion ?? '1.0.0' },
      })));
    }
    if (route === '/datasets' && post) {
      const dataset = { id: randomUUID(), version: { id: randomUUID(), version: 'holdout-v3', contentHash: hash(raw),
        sampleCount: 16, status: 'DRAFT', importComplete: true, splits: { EVAL: 16 } } };
      db.datasets.push(dataset);
      return send(dataset);
    }
    if (route.startsWith('/datasets/')) {
      const dataset = db.datasets.find((item) => route.split('/')[2] === item.id);
      if (!dataset) return send({}, 'application/json', 404);
      if (route.endsWith('/imports')) return send({ id: randomUUID() });
      if (route.includes('/imports/')) return send({ status: 'SUCCEEDED' });
      if (route.endsWith('/versions')) return send({ items: [dataset.version] });
      if (route.endsWith('/leakage-scans')) return send({ status: 'PASSED', scannedCount: 16 });
      if (route.endsWith('/review')) return send({});
      if (route.endsWith('/publish')) dataset.version.status = 'PUBLISHED';
      return send(dataset.version);
    }
    if (route === '/suites' && post) {
      const suite = { ...body, id: randomUUID() };
      db.suites.push(suite);
      return send(suite);
    }
    if (route.startsWith('/suites/')) return send(db.suites.find((item) => route.endsWith(item.id)));
    if (route === '/suts' && post) {
      const sut = { ...body, id: randomUUID(), status: 'ACTIVE' };
      db.suts.push(sut);
      return send(sut);
    }
    if (route === '/suts') return send({ items: db.suts.filter((item) => item.version === url.searchParams.get('query')) });
    if (route === '/evaluations' && post) {
      const task = { ...body, id: randomUUID(), status: 'SUCCEEDED', totalSamples: 16, completedSamples: 16 };
      db.tasks.push(task);
      return send(task);
    }
    const task = db.tasks.find((item) => item.id === route.split('/')[2]);
    if (!task) return send({}, 'application/json', 404);
    const sut = db.suts.find((item) => item.id === task.sutIds[0]);
    if (route.endsWith(task.id)) return send(task);
    if (route.endsWith('/report')) {
      return send({ id: task.id, usage: { inputTokens: task.hit ? 0 : 160, outputTokens: task.hit ? 0 : 32 } });
    }
    if (route.endsWith('/report/export')) return send('报告', 'text/markdown');
    if (route.endsWith('/report/samples/export') && url.searchParams.get('sutId') === sut.id) {
      db.exports.push(task.id);
      const versionId = db.suites.find((item) => item.id === task.suiteId).datasetVersionId;
      const rows = details({ versionId, sutId: sut.id, sutVersion: sut.version }, task.hit ?? 0);
      if (task.regressed) rows[0].scores[metric] = 0;
      if (task.citationFailure) {
        rows[0].scores[citation] = 0;
        rows[0].reasons[citation] = '正文引用编号越界';
      }
      if (task.missingScore) delete rows[0].scores[citation];
      if (task.badCitations) {
        rows[0].prediction.output.answer = '合成原句[1]';
        rows[1].prediction.output.answer = '合成原句';
      }
      return send(lines(rows), 'application/x-ndjson');
    }
    if (route.endsWith('/comparison')) {
      const base = db.tasks.find((item) => item.id === url.searchParams.get('baselineTaskId'));
      const requested = url.searchParams.get('metric');
      if (base?.suiteId !== task.suiteId || base.id === task.id || ![metric, citation].includes(requested) ||
        url.searchParams.get('baselineSutId') !== base.sutIds[0] || url.searchParams.get('candidateSutId') !== sut.id ||
        Number(url.searchParams.get('pageSize')) < 16) return send({}, 'application/json', 400);
      const diff = comparison(base.sutIds[0], sut.id);
      diff.metric = requested;
      if (requested === metric ? task.regressed : task.citationFailure) {
        diff.unchanged--;
        diff.regressed++;
        Object.assign(diff.items[0], { candidateScore: 0, delta: -1 });
      }
      return send(diff);
    }
    return send({}, 'application/json', 404);
  });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  t.after(() => server.close());
  const hub = 'http://127.0.0.1:' + server.address().port;
  await writeFile(join(root, 'stellar-services.json'), JSON.stringify({
    Origin: 'https://localhost:18443', OllamaOrigin: hub, Models: models, ChatModel: 'chat', EmbeddingModel: 'embedding',
  }));
  const input = join(root, 'holdout_v3.json');
  await writeFile(input, fixture);
  await writeFile(join(root, 'holdout_v3.sources.json'), manifest);
  async function invoke(action, { build = 'alpha', baseline = '-', mode = 'normal', source = proof,
    dir = join(root, randomUUID()), projectId = project } = {}) {
    if (action !== 'Export') {
      await mkdir(dir);
      await writeFile(join(dir, 'sources.json'), JSON.stringify(source));
    }
    await exec(process.execPath, [script, action, dir, root, hub, input, projectId, credential, build, baseline, mode],
      { env: { ...process.env, HUB_USERNAME: 'member', HUB_PASSWORD: 'local-test' }, timeout: 15000 });
    return dir;
  }
  return { root, db, hub, project, invoke };
}

test('正文引用编号格式不符与缺少编号分开报告，均不能通过验收', async (t) => {
  const { invoke, db } = await setup(t);
  const dir = await invoke('Run');
  db.tasks[0].badCitations = true;
  await assert.rejects(invoke('Export', { dir }), /验收未全部通过/);
  const result = await json(join(dir, 'citations.json'));
  assert.equal(result.passed, 14);
  assert.match(result.checks[0].reason, /格式不符/);
  assert.match(result.checks[1].reason, /缺少段落引用编号/);
});

test('重导复用同源部署的配置路径，显式账号失败不回退、不泄露口令', async (t) => {
  const { root, invoke, hub, db } = await setup(t);
  const dir = await invoke('Run');
  const middlewareEnv = join(root, 'current.env');
  const other = join(root, 'other.env');
  await writeFile(middlewareEnv, 'HUB_USERNAME=member\nHUB_PASSWORD=local-test\n');
  await writeFile(other, 'HUB_USERNAME=member\nHUB_PASSWORD=unused-private-value\n');
  const connection = join(root, 'hub-connection.json');
  await writeFile(connection, JSON.stringify({ hubOrigin: hub, middlewareEnv }));
  const run = (...args) => exec('pwsh', ['-NoProfile', '-File', entry, '-Action', 'Export',
    '-RunDirectory', dir, '-RuntimeDirectory', root, '-HubOrigin', hub, ...args], { timeout: 20000 });
  await run();
  await assert.rejects(run('-MiddlewareEnv', other), (error) => {
    assert.match(error.stderr, /HTTP 401/);
    assert.doesNotMatch(error.stderr + error.stdout, /unused-private-value/);
    return true;
  });
  await writeFile(connection, JSON.stringify({ hubOrigin: 'http://localhost:1', middlewareEnv }));
  await assert.rejects(run(), /Hub 原点不同/);
  assert.equal(db.tasks.length, 1);
});

test('首次建集、同套件双构建比较、同 SUT 复跑及按任务独立重导', async (t) => {
  const { invoke, db, root, hub } = await setup(t);
  const prepared = await invoke('Prepare');
  assert.equal(db.warm + db.tasks.length + db.suts.length, 0);
  const baseline = await invoke('Run');
  const candidate = await invoke('Run', { build: 'beta', baseline });
  const fresh = await invoke('Run', { build: 'beta', mode: 'fresh' });
  const state = await json(join(candidate, 'run.json'));
  assert.equal(state.suiteId, (await json(join(prepared, 'assets.json'))).suiteId);
  assert.equal(state.rule.version, db.version);
  assert.equal(state.models.length, 2);
  assert.equal(state.stellarBuild, 'beta');
  assert.equal(state.retrieval.topK, 5);
  assert.equal(state.baseline.evalId, db.tasks[0].id);
  assert.equal(db.datasets.length, 1);
  assert.equal(db.suites.length, 1);
  assert.deepEqual(db.suites[0].evaluatorIds, [metric, citation]);
  assert.deepEqual(state.rule.citation, { id: citation, version: '1.0.0' });
  const samples = (await readFile(join(prepared, 'dataset.jsonl'), 'utf8')).trim().split('\n').map(JSON.parse);
  assert.deepEqual(Object.keys(samples[0]).sort(), ['gold', 'id', 'prompt', 'reference', 'topK']);
  assert.deepEqual(samples[0].gold.sources, [{ kind: 'post', id: 123, version: 'test-v1', quotes: ['合成原句'] }]);
  assert.equal(samples[0].gold.expectedAnswer, '合成原句');
  assert.equal(samples[8].gold.answerable, false);
  assert.deepEqual(samples[8].gold.sources[0].quotes, []);
  assert.deepEqual(samples[9].gold.absentTitles, ['不存在的文章']);
  assert.equal((await json(join(candidate, 'citation-comparison.json'))).metric, citation);
  assert.equal(db.suts.length, 2);
  assert.deepEqual(db.suts[0].config.requestTemplate, { question: '$.prompt', topK: '$.topK' });
  assert.deepEqual(db.suts[0].config.usageMapping, {
    inputTokens: '$.usage.promptTokens', outputTokens: '$.usage.completionTokens',
    totalTokens: '$.usage.totalTokens', usageComplete: '$.usage.usageComplete',
  });
  assert.deepEqual(state.usageMapping, db.suts[1].config.usageMapping);
  assert.ok(db.tasks.every((item) => item.samplingRate === 1 && item.suiteId === state.suiteId));
  assert.equal(db.tasks[2].performanceMode, true);
  assert.equal((await json(join(fresh, 'observations.json'))).actualSamples, 16);
  assert.equal((await json(join(fresh, 'observations.json'))).usage.inputTokens, 160);
  assert.equal((await json(join(candidate, 'comparison.json'))).unchanged, 16);
  assert.equal((await json(join(candidate, 'citations.json'))).passed, 16);
  db.tasks[1].hit = 1;
  // 单独通过 PowerShell 的 Export 入口验证项目账号、无 ClickHouse 凭证、无星笺进程记录。
  const credentials = join(root, 'hub.env');
  await writeFile(credentials, 'HUB_USERNAME=member\nHUB_PASSWORD=local-test\n');
  await exec('pwsh', ['-NoProfile', '-File', entry, '-Action', 'Export', '-RunDirectory', candidate,
    '-RuntimeDirectory', candidate, '-MiddlewareEnv', credentials, '-HubOrigin', hub], { timeout: 20000 });
  assert.equal((await json(join(candidate, 'observations.json'))).cacheHits, 16);
  assert.equal((await json(join(candidate, 'observations.json'))).usage.inputTokens, 0);
  await invoke('Export', { dir: fresh });
  assert.deepEqual(db.exports, [0, 1, 2, 1, 2].map((index) => db.tasks[index].id));
  assert.equal(db.tasks.length, 3);
  assert.equal(db.warm, 3);
  db.tasks[1].regressed = true;
  await assert.rejects(invoke('Export', { dir: candidate }), /未全部通过/);
  assert.equal((await json(join(candidate, 'comparison.json'))).regressed, 1);
  assert.equal((await json(join(candidate, 'citations.json'))).passed, 15);
});

test('正文分数独立导出、缺失时拒绝验收，历史单指标任务仍可重导', async (t) => {
  const { invoke, db } = await setup(t);
  db.legacy = true;
  await assert.rejects(invoke('Run'), /评判器缺失/);
  assert.equal(db.datasets.length, 0);
  db.legacy = false;
  const baseline = await invoke('Run');
  db.citationVersion = '2.0.0';
  await assert.rejects(invoke('Run', { baseline }), /重新建立基线/);
  db.citationVersion = '1.0.0';
  const dir = await invoke('Run', { baseline, build: 'beta' });
  db.tasks[1].citationFailure = true;
  await assert.rejects(invoke('Export', { dir }), /未全部通过/);
  assert.equal((await json(join(dir, 'comparison.json'))).unchanged, 16);
  assert.equal((await json(join(dir, 'citation-comparison.json'))).regressed, 1);
  assert.match((await json(join(dir, 'citations.json'))).checks[0].reason, /编号越界/);
  db.tasks[0].missingScore = true;
  await assert.rejects(invoke('Export', { dir: baseline }), /未全部通过/);
  const path = join(baseline, 'run.json');
  const old = await json(path);
  delete old.rule.citation;
  await writeFile(path, JSON.stringify(old));
  await invoke('Export', { dir: baseline });
  assert.equal(db.tasks.length, 2);
});

test('来源证明、评分版本及套件变化在预热和提交前被隔离，变更需新基线', async (t) => {
  const { invoke, db } = await setup(t);
  const baseline = await invoke('Run');
  await assert.rejects(invoke('Run', { source: { ...proof, fixtureSha256: hash('other') } }), /语料证明/);
  await assert.rejects(invoke('Run', { baseline, source: { ...proof, corpusFingerprint: hash('new') } }), /重新建立基线/);
  db.suites[0].datasetVersionId = randomUUID();
  await assert.rejects(invoke('Run'), /冻结记录/);
  db.version = '2.0.0';
  await assert.rejects(invoke('Run', { baseline }), /重新建立基线/);
  assert.equal(db.warm, 1);
  assert.equal(db.tasks.length, 1);
  const second = await invoke('Run');
  assert.equal(db.suites.length, 2);
  assert.notEqual((await json(join(second, 'run.json'))).snapshot, (await json(join(baseline, 'run.json'))).snapshot);
});

test('本机索引缺失时复用已验证的基线，其他项目或过期登记不能借此派发', async (t) => {
  const { root, invoke, db } = await setup(t);
  const baseline = await invoke('Run');
  await rename(join(root, 'assets'), join(root, 'prior-assets'));
  await invoke('Run', { baseline, build: 'beta' });
  assert.equal(db.datasets.length, 1);
  assert.equal(db.suites.length, 1);
  db.suts[1].status = 'DISABLED';
  await assert.rejects(invoke('Run', { baseline, build: 'beta' }), /已停用/);
  const path = join(baseline, 'run.json');
  await writeFile(path, JSON.stringify({ ...await json(path), projectId: randomUUID() }));
  await assert.rejects(invoke('Run', { baseline }), /重新建立基线/);
  assert.equal(db.tasks.length, 2);
  assert.equal(db.warm, 2);
});

test('同一项目并发准备只创建一份资产，出现竞争后可以复用', async (t) => {
  const { invoke, db } = await setup(t);
  const attempts = await Promise.allSettled([invoke('Prepare'), invoke('Prepare')]);
  assert.ok(attempts.some((item) => item.status === 'fulfilled'));
  for (const item of attempts) {
    if (item.status === 'rejected') assert.match(item.reason.message, /EEXIST/);
  }
  await invoke('Prepare');
  assert.equal(db.datasets.length, 1);
  assert.equal(db.suites.length, 1);
  assert.equal(db.tasks.length, 0);
});

test('重导拒绝项目错配、跨项目请求、未完成或错误绑定的任务', async (t) => {
  const { invoke, db } = await setup(t);
  const dir = await invoke('Run');
  await assert.rejects(invoke('Export', { dir, projectId: randomUUID() }), /项目不符/);
  db.tasks[0].status = 'PAUSED';
  await assert.rejects(invoke('Export', { dir }), /PAUSED/);
  db.tasks[0].sutIds = [randomUUID()];
  await assert.rejects(invoke('Export', { dir }), /被测版本不匹配/);
  const path = join(dir, 'run.json');
  await writeFile(path, JSON.stringify({ ...await json(path), projectId: randomUUID() }));
  await assert.rejects(invoke('Export', { dir, projectId: '-' }), /403/);
  assert.equal(db.tasks.length, 1);
  assert.equal(db.exports.length, 1);
});
