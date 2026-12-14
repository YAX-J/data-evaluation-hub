// 仅使用回环 HTTP 和虚构会话，覆盖实际 PowerShell 探针、通知、重试和状态文件。
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { once } from 'node:events';
import { mkdir, mkdtemp, readdir, readFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import { join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';

const script = fileURLToPath(new URL('../Invoke-ProjectAlert.ps1', import.meta.url));
const measure = fileURLToPath(new URL('../Measure-ProjectOperations.ps1', import.meta.url));
const target = fileURLToPath(new URL('../../target/alert-tests/', import.meta.url));
const execute = promisify(execFile);

test('项目告警隔离、去重、失联保留、失败重投及恢复通知', async (t) => {
  await mkdir(target, { recursive: true });
  const state = await mkdtemp(join(target, 'state-'));
  const events = [];
  let alerts = [];
  let unavailable = false;
  let responseCode = 204;
  let redirected = false;
  let reads = 0;
  const server = createServer(async (req, res) => {
    res.setHeader('Connection', 'close');
    if (req.url.startsWith('/api/v1/projects/')) {
      reads++;
      if (req.headers.cookie !== 'HUB_SESSION=fixture-session' || req.headers.authorization) {
        res.writeHead(403).end();
        return;
      }
      if (unavailable) {
        res.writeHead(503).end('fixture-private');
        return;
      }
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({
        tasks: { queued: 0, oldestWaitSeconds: 0, expiredLeases: 0, finished: 0,
          failed: 0, overageTokens: 0, feedbackFailures: 0, p95DurationSeconds: null },
        pendingAnalytics: 0, alerts, failureRate: null, private: 'fixture-private',
      }));
      return;
    }
    if (req.url !== '/notify?key=fixture-url') {
      redirected = true;
      res.writeHead(400).end();
      return;
    }
    let body = '';
    for await (const chunk of req) body += chunk;
    events.push({ headers: req.headers, body: JSON.parse(body) });
    if (responseCode === 307) res.setHeader('Location', '/redirected');
    res.writeHead(responseCode).end();
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  t.after(() => server.close());
  const gateway = 'http://127.0.0.1:' + server.address().port;
  async function sample(expected, project = 'alpha') {
    const options = {
      windowsHide: true,
      timeout: 30000,
      env: { ...process.env, HUB_OPERATIONS_SESSION: 'fixture-session',
        HUB_OPERATIONS_WEBHOOK: gateway + '/notify?key=fixture-url',
        HUB_OPERATIONS_WEBHOOK_TOKEN: 'fixture-bearer' },
    };
    const result = await execute('pwsh', ['-NoProfile', '-File', script, '-Gateway', gateway,
      '-ProjectId', project, '-StateDirectory', state], options).catch((error) => error);
    assert.doesNotMatch(result.stdout + result.stderr, /fixture-/);
    assert.equal(result.code ?? 0, expected, result.stdout + result.stderr);
    return JSON.parse(result.stdout);
  }

  assert.deepEqual((await sample(0)).Receipts, []);
  assert.equal(events.length, 0);
  alerts = ['TOKEN_OVERAGE', 'FEEDBACK_FAILURE'];
  const opened = await sample(2);
  assert.equal(opened.Receipts.length, 1);
  assert.equal(opened.Receipts[0].EventId, events[0].body.eventId);
  assert.equal(opened.Receipts[0].HttpStatus, 204);
  assert.deepEqual(opened.Receipts[0].Opened, events[0].body.opened);
  assert.deepEqual(opened.Receipts[0].Resolved, []);
  assert.ok(Date.parse(opened.Receipts[0].AcceptedUtc) >= Date.parse(opened.Receipts[0].CheckedUtc));
  assert.deepEqual(events[0].body.opened, ['FEEDBACK_FAILURE', 'TOKEN_OVERAGE']);
  alerts.reverse();
  await sample(2);
  assert.equal(events.length, 1);
  await sample(2, 'beta');
  assert.equal(events[1].body.projectId, 'beta');
  unavailable = true;
  await sample(3);
  assert.deepEqual(events[2].body.opened, ['COLLECTION_UNAVAILABLE']);
  assert.deepEqual(events[2].body.resolved, []);
  await sample(3);
  assert.equal(events.length, 3);
  unavailable = false;
  alerts = ['TOKEN_OVERAGE'];
  responseCode = 307;
  assert.equal((await sample(4)).Stage, 'DELIVERY');
  assert.equal(redirected, false);
  responseCode = 503;
  const rejected = await sample(4);
  assert.equal(rejected.Stage, 'RETRY');
  assert.deepEqual(rejected.Receipts, []);
  responseCode = 204;
  alerts = [];
  const recovered = await sample(0);
  assert.equal(recovered.Delivered, 2);
  assert.deepEqual(recovered.Receipts.map((r) => r.EventId), events.slice(5).map((e) => e.body.eventId));
  assert.deepEqual(recovered.Receipts.map((r) => r.Resolved), events.slice(5).map((e) => e.body.resolved));
  assert.equal(events.length, 7);
  assert.deepEqual(events[3].body, events[4].body);
  assert.deepEqual(events[3].body, events[5].body);
  assert.deepEqual(events[5].body.resolved, ['COLLECTION_UNAVAILABLE', 'FEEDBACK_FAILURE']);
  assert.deepEqual(events[6].body.resolved, ['TOKEN_OVERAGE']);
  assert.deepEqual(events[6].body.active, []);
  await sample(0);
  assert.equal(events.length, 7);
  for (const { headers, body } of events) {
    assert.equal(headers.cookie, undefined);
    assert.equal(headers.authorization, 'Bearer fixture-bearer');
    assert.equal(headers['idempotency-key'], body.eventId);
    assert.doesNotMatch(JSON.stringify(body), /fixture-/);
  }
  for (const file of await readdir(state)) {
    assert.doesNotMatch(await readFile(join(state, file), 'utf8'), /fixture-/);
  }

  // 真实 HTTP 读取路径也要解析响应体。业务告警是有效读数，匿名或失联不继续发压。
  async function runLoad(expected) {
    const result = await execute('pwsh', ['-NoProfile', '-File', measure, '-Gateway', gateway,
      '-ProjectId', 'alpha', '-Requests', '8', '-Concurrency', '2', '-MaxP95Ms', '60000'], {
      windowsHide: true,
      timeout: 30000,
      env: { ...process.env, HUB_OPERATIONS_SESSION: 'fixture-session' },
    }).catch((error) => error);
    assert.equal(result.code ?? 0, expected, result.stdout + result.stderr);
    return JSON.parse(result.stdout);
  }
  alerts = ['TOKEN_OVERAGE'];
  const before = reads;
  const metrics = await runLoad(0);
  assert.equal(metrics.Status, 'PASS');
  assert.equal(metrics.AlertSamples, 8);
  assert.equal(metrics.Completed, 8);
  assert.ok(metrics.P50Ms <= metrics.P95Ms && metrics.P95Ms <= metrics.P99Ms);
  assert.equal(reads - before, 9);
  unavailable = true;
  assert.equal((await runLoad(3)).Status, 'PREFLIGHT_FAILED');
  assert.equal(reads - before, 10);
});
