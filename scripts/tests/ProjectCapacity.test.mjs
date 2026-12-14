// 通过回环服务检查真实 PowerShell 并发、统计边界和停止条件，不访问外部项目。
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { once } from 'node:events';
import { createServer } from 'node:http';
import test from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';

const script = fileURLToPath(new URL('../Measure-ProjectCapacity.ps1', import.meta.url));
const execute = promisify(execFile);
const limits = ['-MaxP95Ms', '5000', '-MinSuccessRps', '0.01'];

test('冷启动且禁用模块自动加载时也能创建探针会话', async () => {
  const library = fileURLToPath(new URL('../ProjectOperations.ps1', import.meta.url));
  const code = `
    $ErrorActionPreference = 'Stop'
    $PSModuleAutoLoadingPreference = 'None'
    . $env:PROBE_LIBRARY
    $reader = New-ProjectOperationsReader -Gateway 'http://127.0.0.1:8080' -ProjectId 'alpha'
    try {
      if ($reader.Session.Cookies.GetCookies($reader.Uri)['HUB_SESSION'].Value -ne 'fixture-secret') {
        throw '缺少探针会话'
      }
    } finally {
      $reader.Session.Dispose()
    }
  `;
  await execute('pwsh', ['-NoProfile', '-NonInteractive', '-Command', code], {
    windowsHide: true, timeout: 15000,
    env: { ...process.env, PROBE_LIBRARY: library, HUB_OPERATIONS_SESSION: 'fixture-secret' },
  });
});

async function fixture(t, respond) {
  const stats = { reads: 0, active: 0, peak: 0 };
  const server = createServer(async (req, res) => {
    assert.equal(req.url, '/api/v1/projects/alpha/operations');
    assert.equal(req.headers.cookie, 'HUB_SESSION=fixture-secret');
    assert.equal(req.method, 'GET');
    stats.active++;
    stats.peak = Math.max(stats.peak, stats.active);
    const value = respond(++stats.reads);
    await delay(25);
    stats.active--;
    res.writeHead(value.code ?? 200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({
      tasks: { queued: 4, oldestWaitSeconds: 0, expiredLeases: 0, finished: 8,
        failed: 1, overageTokens: 0, feedbackFailures: 0, p95DurationSeconds: 1 },
      pendingAnalytics: 7, alerts: ['ANALYTICS_BACKLOG'], failureRate: 0.125,
      private: 'fixture-private', ...value,
    }));
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  t.after(() => server.close());
  const gateway = 'http://127.0.0.1:' + server.address().port;
  async function invoke(stages, args = [], warmup = 0) {
    const result = await execute('pwsh', ['-NoProfile', '-File', script, '-Gateway', gateway,
      '-ProjectId', 'alpha', '-Stages', stages, '-WarmupSeconds', String(warmup),
      '-DurationSeconds', '1', ...args], {
      windowsHide: true, timeout: 30000,
      env: { ...process.env, HUB_OPERATIONS_SESSION: 'fixture-secret' },
    }).catch((error) => error);
    assert.doesNotMatch(result.stdout + result.stderr, /fixture-/);
    return result;
  }
  async function run(expected, stages, args, warmup) {
    const result = await invoke(stages, args, warmup);
    assert.equal(result.code ?? 0, expected, result.stdout + result.stderr);
    return JSON.parse(result.stdout);
  }
  return { stats, invoke, run };
}

test('连续两档独立预热，按有效响应计吞吐，告警与失败分开计数', async (t) => {
  const { stats, run } = await fixture(t, () => ({}));
  const report = await run(0, '1,2', limits, 1);
  assert.equal(report.Status, 'PASS');
  assert.equal(report.HighestPassedConcurrency, 2);
  assert.equal(stats.peak, 2);
  assert.deepEqual(report.Stages.map(s => s.Concurrency), [1, 2]);
  let total = 0;
  for (const stage of report.Stages) {
    assert.ok(stage.WarmupRequests > 0 && stage.Completed > 0);
    assert.equal(stage.Completed, stage.Requests);
    assert.equal(stage.AlertSamples, stage.Requests);
    assert.equal(stage.Failed, 0);
    assert.equal(stage.MaxPendingAnalytics, 7);
    assert.equal(stage.MaxQueued, 4);
    assert.ok(stage.ElapsedMs >= 1000 && stage.SuccessRps > 0);
    assert.ok(stage.P50Ms >= 20 && stage.P50Ms <= stage.P95Ms && stage.P95Ms <= stage.P99Ms);
    total += 1 + stage.WarmupRequests + stage.Requests;
  }
  assert.equal(total, stats.reads);
});

test('采样不推断可承载并发，指定延迟和吞吐边界后未达标不再升档', async (t) => {
  const { run } = await fixture(t, () => ({}));
  const sampled = await run(0, '1');
  assert.equal(sampled.Status, 'SAMPLED');
  assert.equal(sampled.HighestPassedConcurrency, null);
  const failed = await run(1, '1,3', ['-MaxP95Ms', '1', '-MinSuccessRps', '10000']);
  assert.equal(failed.Stages.length, 1);
  assert.equal(failed.HighestPassedConcurrency, null);
  assert.equal(failed.StoppedAtConcurrency, 1);
  assert.deepEqual(failed.Stages[0].Reasons.sort(), ['P95', 'THROUGHPUT']);
});

test('未知积压预检失败、预热失联和会话失效都停止施压', async (t) => {
  let mode = 'preflight';
  const { stats, run } = await fixture(t, n => {
    if (mode === 'preflight') return { pendingAnalytics: null };
    if (n === 1) return {};
    return { code: mode === 'warmup' ? 503 : 403 };
  });
  assert.equal((await run(3, '1,2')).Status, 'PREFLIGHT_FAILED');
  assert.equal(stats.reads, 1);
  stats.reads = 0;
  mode = 'warmup';
  const warmup = await run(1, '1,2', [], 1);
  assert.equal(warmup.Stages[0].Requests, 0);
  assert.ok(warmup.Stages[0].Reasons.includes('WARMUP_FAILED'));
  assert.equal(stats.reads, 2);
  stats.reads = 0;
  mode = 'forbidden';
  const denied = await run(1, '1,2', ['-MaxErrorPercent', '100']);
  assert.ok(denied.Stages[0].Reasons.includes('HTTP_REJECTED'));
  assert.equal(stats.reads, 2);
});

test('连续无效响应熔断，孤立异常按错误率验收，失败耗时不进入成功分位数', async (t) => {
  let outage = true;
  const { stats, run } = await fixture(t, n =>
    n === 2 || (outage && n > 2) ? { tasks: {} } : {});
  const failed = await run(1, '1,2', limits);
  assert.equal(stats.reads, 4);
  assert.equal(failed.Stages[0].P95Ms, null);
  assert.equal(failed.Stages[0].ErrorPercent, 100);
  assert.ok(failed.Stages[0].Reasons.includes('CONSECUTIVE_FAILURES'));
  assert.ok(failed.Stages[0].Reasons.includes('ERROR_RATE'));
  outage = false;
  stats.reads = 0;
  const accepted = await run(0, '1', [...limits, '-MaxErrorPercent', '50']);
  const stage = accepted.Stages[0];
  assert.equal(stage.Failed, 1);
  assert.equal(stage.Completed + stage.Failed, stage.Requests);
  assert.equal(stage.AlertSamples, stage.Completed);
  assert.ok(stage.ErrorPercent > 0 && stage.ErrorPercent <= 50);
});

test('第二档发生限流后保留第一档证据，不再发起第三档', async (t) => {
  const { stats, run } = await fixture(t, () => stats.peak > 1 ? { code: 429 } : {});
  const report = await run(1, '1,2,4', limits);
  // 单线程档也必须完整计时，第二档提前终止不能抹去首档结果。
  assert.equal(report.HighestPassedConcurrency, 1, JSON.stringify(report.Stages));
  assert.ok(report.Stages[0].ElapsedMs >= 1000);
  assert.equal(report.StoppedAtConcurrency, 2);
  assert.deepEqual(report.Stages.map(s => s.Status), ['PASS', 'FAIL']);
  assert.ok(report.Stages[1].Reasons.includes('HTTP_REJECTED'));
  assert.equal(stats.peak, 2);
});

test('不接受重复、降序、越界的档位或只有一个验收目标', async (t) => {
  const { stats, invoke } = await fixture(t, () => ({}));
  for (const stages of ['2,2', '3,2', '9']) {
    assert.equal((await invoke(stages)).code, 1);
  }
  assert.equal((await invoke('1', ['-MaxP95Ms', '100'])).code, 1);
  assert.equal(stats.reads, 0);
});
