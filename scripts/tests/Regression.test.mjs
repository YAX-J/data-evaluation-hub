import assert from 'node:assert/strict';
import { readFile, mkdtemp, writeFile } from 'node:fs/promises';
import { execFile } from 'node:child_process';
import { createServer } from 'node:http';
import { fileURLToPath } from 'node:url';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { once } from 'node:events';
import { archivedPair, blogResponse, replayServer, stellarResponse } from '../regression/replay.mjs';
import { history, openHistory, tick, validate } from '../regression/monitor.mjs';
import { bind, stellarSamples, rankingMetrics } from '../regression/retrieval.mjs';
import { developmentSamples, recalculate, verifyRun } from '../regression/verify.mjs';

const metric = rankingMetrics[0];

test('验收复算按文档去重、独立截断并区分空榜、缺失排名和无正例', () => {
  const params = { [rankingMetrics[0]]: { k: 2 }, [rankingMetrics[1]]: { k: 1 },
    [rankingMetrics[2]]: { k: 3, gain: 'linear' } };
  const reference = { 1: 1, 9: 2 };
  const scores = recalculate([5, '５', 1, 9], reference, params);
  assert.equal(scores[metric], 0.5);
  assert.equal(scores[rankingMetrics[1]], 0);
  const discount = 1 / Math.log2(3);
  assert.equal(scores[rankingMetrics[2]], (discount + 1) / (2 + discount));
  assert.deepEqual(Object.values(recalculate([], reference, params)), [0, 0, 0]);
  assert.throws(() => recalculate(null, reference, params));
  assert.throws(() => recalculate([1], {}, params));
  assert.throws(() => recalculate([1], { 1: 1, '\u00a01': 2 }, params));
  assert.throws(() => recalculate([1], { 1: 33 }, params));
  assert.throws(() => recalculate(['\u00a0'], reference, params));
});

test('只读验收拒绝开发题漂移、额外响应字段、缓存和单题评分偏差', async () => {
  const dir = await mkdtemp(join(tmpdir(), 'hub-verify-'));
  await writeFile(join(dir, 'strict.jsonl'), '{}\n');
  await assert.rejects(developmentSamples(dir), /指纹/);
  const sample = { id: 'q', topK: 5, reference: { 1: 1 } };
  const metrics = Object.fromEntries(rankingMetrics.map(key => [key, { k: 5, gain: 'linear' }]));
  const row = { sampleId: 'q', sampleHash: 'hash', datasetVersionId: 'v', split: 'EVAL', sutId: 'sut',
    prediction: { sampleId: 'q', sutVersion: '1', reporting: { cacheHit: 0 }, output: { value: [1] } },
    scores: Object.fromEntries(rankingMetrics.map(key => [key, 1])) };
  const api = async path => {
    if (path.endsWith('/suites/suite')) return { id: 'suite', datasetVersionId: 'v',
      config: { benchmark: 'retrieval', metrics } };
    if (path.endsWith('/suts/sut')) return { id: 'sut', version: '1' };
    if (path.endsWith('/evaluations/job')) return { id: 'job', status: 'SUCCEEDED', suiteId: 'suite',
      sutIds: ['sut'], performanceMode: true, totalSamples: 1, completedSamples: 1 };
    return JSON.stringify(row);
  };
  const audit = () => verifyRun(api, plan, 'job', 'sut', [sample]);
  assert.equal((await audit())[0].scores[metric], 1);
  row.prediction.output.value = [1, '１', 1, '1', 1, 1];
  assert.equal((await audit())[0].scores[metric], 1);
  sample.topK = 4;
  await assert.rejects(audit(), /深度/);
  sample.topK = 5;
  row.prediction.output.title = '不应留存';
  await assert.rejects(audit(), /未裁剪/);
  delete row.prediction.output.title;
  row.prediction.reporting.cacheHit = 1;
  await assert.rejects(audit(), /缓存/);
  row.prediction.reporting.cacheHit = 0;
  row.scores[metric] = 0;
  await assert.rejects(audit(), /逐题复算/);
});
const plan = { hub: 'http://127.0.0.1:8080', projectId: 'demo', suiteId: 'suite',
  baselineTaskId: 'before', baselineSutId: 'v1', candidateSutId: 'v2',
  intervalMinutes: 5, limits: { [metric]: 0.02 }, tokenBudget: 1000 };
const version = { id: 'data', status: 'PUBLISHED', sampleCount: 51, splits: { EVAL: 51 },
  contentHash: 'a'.repeat(64) };

function fixture() {
  const baseline = { id: 'before', sutIds: ['v1'], suiteId: 'suite', totalSamples: 51, completedSamples: 51,
    status: 'SUCCEEDED' };
  const state = { baseline, task: { ...baseline, id: 'after', performanceMode: true, sutIds: ['v2'] },
    requests: [], notifications: [], score: 0.95, pages: [], modify() {} };
  const api = async (path, method, body, key) => {
    const prefix = '/api/v1/projects/demo';
    assert.ok(path.startsWith(prefix));
    const route = path.slice(prefix.length);
    if (route === '/suites/suite') {
      return { id: 'suite', datasetId: 'ds', datasetVersionId: 'data', evaluatorIds: rankingMetrics };
    }
    if (route === '/datasets/ds/versions/data') return version;
    if (route === '/evaluations/before') return baseline;
    if (route === '/evaluations') {
      assert.equal(method, 'POST');
      assert.equal(body.performanceMode, true);
      assert.equal(body.samplingRate, 1);
      assert.deepEqual(body.sutIds, ['v2']);
      state.requests.push(key);
      if (state.disconnect) throw new Error('超时');
      return { id: state.task.id };
    }
    if (route === '/evaluations/' + state.task.id) return state.task;
    const url = new URL(path, plan.hub);
    assert.equal(url.pathname, prefix + '/evaluations/' + state.task.id + '/comparison');
    const query = url.searchParams;
    assert.equal(query.get('baselineTaskId'), 'before');
    const page = Number(query.get('page'));
    state.pages.push(page);
    const count = state.score < 1 ? 51 : 0;
    const diff = { metric: query.get('metric'), pageSize: 50, page, total: 51, improved: 0,
      unchanged: 51 - count, regressed: count, baselineOnly: 0, candidateOnly: 0, unscored: 0,
      baselineSutId: 'v1', candidateSutId: 'v2', items: Array.from({ length: page === 1 ? 50 : 1 },
        (_, index) => ({ sampleId: 'private-' + page + '-' + index, baseline: '私有正文',
          candidateScore: state.score, baselineScore: 1, delta: state.score - 1 })) };
    state.modify(diff);
    return diff;
  };
  state.run = (db, time, notify = event => state.notifications.push(event)) => tick(db, plan, api, notify, time);
  state.api = api;
  return state;
}

test('实际命令行登录回环 Hub，退化退出 1，跨进程复查和 Markdown 趋势不重复投递', async t => {
  const state = fixture();
  const directory = await mkdtemp(join(tmpdir(), 'hub-monitor-'));
  const server = createServer(async (req, res) => {
    try {
      let raw = '';
      for await (const chunk of req) raw += chunk;
      res.setHeader('Content-Type', 'application/json');
      if (req.url === '/api/v1/auth/me') {
        res.setHeader('Set-Cookie', 'XSRF-TOKEN=fixture; Path=/');
        res.writeHead(401).end('{}');
      } else if (req.url === '/api/v1/auth/login') {
        assert.equal(req.headers['x-xsrf-token'], 'fixture');
        res.setHeader('Set-Cookie', 'HUB_SESSION=fixture; Path=/');
        res.end('{}');
      } else {
        assert.match(req.headers.cookie, /HUB_SESSION=fixture/);
        const result = await state.api(req.url, req.method, raw && JSON.parse(raw), req.headers['idempotency-key']);
        res.end(JSON.stringify(result));
      }
    } catch {
      res.writeHead(500).end('{}');
    }
  });
  t.after(() => server.close());
  await once(server.listen(0, '127.0.0.1'), 'listening');
  const file = join(directory, 'plan.json');
  const hub = 'http://127.0.0.1:' + server.address().port;
  await writeFile(file, JSON.stringify({ ...plan, hub, intervalMinutes: 10080 }));
  const script = fileURLToPath(new URL('../regression/run.mjs', import.meta.url));
  const run = action => new Promise(resolve => {
    execFile(process.execPath, [script, action, file, directory], {
      timeout: 15000, env: { ...process.env, HUB_USERNAME: 'test', HUB_PASSWORD: 'test', HUB_REGRESSION_WEBHOOK: '' },
    }, (error, stdout, stderr) => resolve({ code: error?.code ?? 0, stdout, stderr }));
  });
  const first = await run('once');
  assert.equal(first.code, 1, first.stderr);
  assert.equal(JSON.parse(first.stdout).status, 'REGRESSION');
  assert.match(first.stderr, /REGRESSION/);
  const next = await run('once');
  assert.equal(next.stdout, first.stdout);
  assert.doesNotMatch(next.stderr, /REGRESSION/);
  assert.equal(state.requests.length, 1);
  const report = await run('trend');
  assert.equal(report.code, 0);
  assert.match(report.stdout, /-0\.0500 \| 51\/51 \| 退化/);
  assert.doesNotMatch(report.stdout, /private|私有正文/);
});

test('跨周期重启续跑，退化和通知仅一次，同基线趋势保留两轮且不保存正文', async () => {
  const path = join(await mkdtemp(join(tmpdir(), 'hub-regression-')), 'history.sqlite');
  const state = fixture();
  let db = openHistory(path);
  state.task.status = 'RUNNING';
  assert.equal((await state.run(db, 123)).status, 'RUNNING');
  assert.deepEqual(history(db, plan), []);
  db.close();
  db = openHistory(path);
  state.task.status = 'SUCCEEDED';
  const first = await state.run(db, 301000);
  assert.equal(first.status, 'REGRESSION');
  assert.equal(first.metrics[0].regressed, 51);
  assert.deepEqual(state.pages, [1, 2]);
  assert.equal(state.requests.length, 1);
  assert.deepEqual(state.notifications, [first]);
  assert.doesNotMatch(JSON.stringify(first), /private|私有正文/);
  state.task.id = 'next';
  state.score = 0.98;
  const second = await state.run(db, 302000);
  assert.equal(second.status, 'PASS');
  assert.deepEqual(await state.run(db, 303000), second);
  assert.equal(state.notifications.length, 1);
  assert.equal(new Set(state.requests).size, 2);
  assert.deepEqual(history(db, plan), [first, second]);
  for (const key of ['projectId', 'suiteId', 'baselineTaskId', 'baselineSutId']) {
    assert.deepEqual(history(db, { ...plan, [key]: 'other' }), []);
  }
  db.close();
});

test('提交响应丢失沿用原键，通知失败重发同一事件且不再提交推理', async () => {
  const db = openHistory(':memory:');
  const state = fixture();
  state.disconnect = true;
  await assert.rejects(state.run(db, 10), /超时/);
  state.disconnect = false;
  await assert.rejects(state.run(db, 20, () => { throw new Error('通知失败'); }), /通知失败/);
  const event = await state.run(db, 30);
  assert.deepEqual(state.requests, [event.eventId, event.eventId]);
  assert.equal(history(db, plan).length, 1);
  assert.deepEqual(state.notifications, [event]);
  db.close();
});

test('重启后缺少或更改通知地址时保留待发事件，恢复原地址后只投递一次', async () => {
  const path = join(await mkdtemp(join(tmpdir(), 'hub-retry-')), 'history.sqlite');
  const state = fixture();
  const target = 'https://localhost/test-token';
  let db = openHistory(path);
  await assert.rejects(tick(db, plan, state.api, () => { throw new Error('503'); }, 1, target), /503/);
  db.close();
  assert.equal((await readFile(path)).includes('test-token'), false);
  db = openHistory(path);
  const retry = url => tick(db, plan, state.api, event => state.notifications.push(event), 2, url);
  await assert.rejects(retry(), /通知地址/);
  await assert.rejects(retry('https://localhost/other'), /通知地址/);
  assert.deepEqual(state.notifications, []);
  const event = await retry(target);
  await retry(target);
  assert.deepEqual(state.notifications, [event]);
  assert.equal(state.requests.length, 1);
  db.close();
});

test('失败或取消可追溯并通知，不参与均值，失败基线拦在推理前', async () => {
  const db = openHistory(':memory:');
  const state = fixture();
  state.baseline.status = 'FAILED';
  await assert.rejects(state.run(db, 1), /基线/);
  assert.equal(state.requests.length, 0);
  state.baseline.status = 'SUCCEEDED';
  state.task.status = 'FAILED';
  assert.equal((await state.run(db, 2)).metrics, undefined);
  state.task.status = 'CANCELLED';
  await state.run(db, 300002);
  assert.deepEqual(state.notifications.map(item => item.status), ['FAILED', 'CANCELLED']);
  assert.deepEqual(state.pages, []);
  db.close();
});

test('拒绝错套件、缺页、漏配、无分、重复、缓存任务及不一致计数', async () => {
  for (const modify of [
    diff => { diff.items.pop(); }, diff => { diff.candidateOnly = 1; }, diff => { diff.unscored = 1; },
    diff => { diff.items[0].sampleId = 'private-1-1'; }, diff => { diff.items[0].candidateScore = null; },
    diff => { diff.items[0].delta = 0; }, diff => { diff.regressed = 0; }, diff => { diff.metric = 'other'; },
    diff => { if (diff.page === 1) { diff.regressed--; diff.unchanged++; } },
  ]) {
    const db = openHistory(':memory:');
    const state = fixture();
    state.modify = modify;
    await assert.rejects(state.run(db, 0));
    assert.deepEqual(history(db, plan), []);
    db.close();
  }
  for (const invalid of [{ suiteId: 'other' }, { performanceMode: false }, { totalSamples: 50 }]) {
    const db = openHistory(':memory:');
    const state = fixture();
    Object.assign(state.task, invalid);
    await assert.rejects(state.run(db, 0));
    db.close();
  }
  for (const invalid of [{ limits: {} }, { limits: { score: -1 } }, { intervalMinutes: 0 },
    { hub: 'http://example.org' }, { candidateSutId: '../other' }]) {
    assert.throws(() => validate({ ...plan, ...invalid }));
  }
});

test('星笺转换只保留题面、深度和检索金标，拒绝错配或重复标签', () => {
  const sample = { caseId: 'q1', question: '问题', expectedPostIds: [1, 8], expectedAnswer: '答案',
    gradedRelevance: { 1: 2, 8: 1 } };
  const empty = { caseId: 'q2', question: '应拒', expectedPostIds: [] };
  assert.deepEqual(stellarSamples({ cases: [sample, empty] }, 5),
    [{ id: 'q1', prompt: '问题', topK: 5, reference: { 1: 2, 8: 1 } }]);
  for (const cases of [[empty], [sample, sample], [{ ...sample, gradedRelevance: { 1: 1 } }],
    [{ ...sample, expectedPostIds: [1, 1] }]]) {
    assert.throws(() => stellarSamples({ cases }, 5));
  }
});

test('通用模板和 myblog 接入均绑定已发布版本并复用 SUT 和基线，不自动审批', async () => {
  for (const name of ['template', 'myblog']) {
    const template = JSON.parse(await readFile(new URL('../regression/' + name + '.json', import.meta.url)));
    Object.assign(template, { contentHash: version.contentHash, datasetVersionId: version.id, datasetId: 'ds' });
    if (name === 'template') template.cutoffs = { [rankingMetrics[1]]: 10 };
    const targets = [];
    const keys = [];
    let suite;
    const api = async (path, method, body, key) => {
      if (path.endsWith('/versions/data')) return version;
      if (path.includes('/suites?query=')) return { items: suite ? [suite] : [] };
      if (path.endsWith('/suites')) {
        assert.equal(body.config.benchmark, 'retrieval');
        assert.equal(body.config.metrics[rankingMetrics[2]].gain, 'linear');
        assert.equal(body.config.metrics[rankingMetrics[1]].k, name === 'template' ? 10 : 5);
        assert.equal(body.config.metrics[rankingMetrics[0]].k, 5);
        suite = { ...body, id: 'suite' };
        return suite;
      }
      if (path.endsWith('/suites/suite')) return suite;
      if (path.includes('/suts?query=')) return { items: targets };
      if (path.endsWith('/suts')) {
        assert.deepEqual(body.config, template.mapping);
        const target = { ...body, id: 'sut' + targets.length, status: 'ACTIVE' };
        targets.push(target);
        return target;
      }
      assert.ok(path.endsWith('/evaluations'));
      assert.equal(body.performanceMode, true);
      assert.deepEqual(body.sutIds, ['sut0']);
      keys.push(key);
      return { id: 'task' };
    };
    const first = await bind(api, template);
    assert.equal(first.candidateSutId, 'sut1');
    assert.deepEqual(await bind(api, template), first);
    assert.deepEqual(await bind(api, { ...template, suiteId: 'suite' }), first);
    assert.equal(targets.length, 2);
    assert.equal(keys[0], keys[1]);
    await assert.rejects(bind(api, { ...template, contentHash: 'b'.repeat(64) }), /指纹/);
    await assert.rejects(bind(api, { ...template, cutoffs: { [metric]: 0 } }), /截断值/);
    await assert.rejects(bind(api, { ...template, mapping: {
      ...template.mapping, requestTemplate: { question: '$.prompt', answer: '$.reference' },
    } }), /映射/);
  }
});

test('星笺归档只允许同题同标注双侧配对，拒绝引用替代排名、缺侧和策略报错', () => {
  const dataset = { cases: [{ caseId: 'q1', question: '问题', expectedPostIds: [2] }] };
  const row = { caseId: 'q1', question: '问题', caseType: 'answerable', relevantPosts: [2] };
  const archive = { ks: [1, 5], perStrategy: { a: { answerableCases: 1 }, b: { answerableCases: 1 } },
    cases: [{ ...row, strategy: 'a', retrievedPosts: [2, 1] }, { ...row, strategy: 'b', retrievedPosts: [] }] };
  const pair = archivedPair(dataset, archive, ['a', 'b']);
  const input = { question: '问题', topK: 5 };
  assert.deepEqual(stellarResponse(pair, '/baseline', input), { retrievedPosts: [2, 1] });
  assert.deepEqual(stellarResponse(pair, '/candidate', input), { retrievedPosts: [] });
  assert.throws(() => stellarResponse(pair, '/baseline', { ...input, reference: [2] }));
  for (const change of [{ question: '其他' }, { relevantPosts: [3] }, { strategy: 'c' },
    { retrievedPosts: undefined, citations: [2] }]) {
    const cases = [archive.cases[0], { ...archive.cases[1], ...change }];
    assert.throws(() => archivedPair(dataset, { ...archive, cases }, ['a', 'b']));
  }
  archive.perStrategy.b.errorCount = 1;
  assert.throws(() => archivedPair(dataset, archive, ['a', 'b']));
});

test('myblog 两个回环端点实收四题，空榜保留，携带金标时拒绝', async t => {
  const input = await readFile(new URL('../regression/myblog.jsonl', import.meta.url), 'utf8');
  const samples = input.trim().split(/\r?\n/).map(line => JSON.parse(line));
  const seen = [];
  for (const side of [0, 1]) {
    const server = replayServer((path, request) => blogResponse(side, path, request));
    t.after(() => server.close());
    await once(server.listen(0, '127.0.0.1'), 'listening');
    const url = 'http://127.0.0.1:' + server.address().port + '/post/search';
    const post = body => fetch(url, { method: 'POST', body: JSON.stringify(body) });
    for (const { prompt, topK } of samples) {
      const response = await post({ keyword: prompt, size: topK });
      assert.equal(response.status, 200);
      seen.push((await response.json()).data.list.map(item => item.postId));
    }
    assert.equal((await post({ keyword: '索引', size: 5, reference: {} })).status, 400);
  }
  assert.deepEqual(seen, [[12, 9], [15], [22, 9], [7, 33], [9, 12], [], [22, 22, 9], [33]]);
});
