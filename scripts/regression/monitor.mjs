import { createHash } from 'node:crypto';
import { DatabaseSync } from 'node:sqlite';
import { localOrigin } from '../stellar-holdout/hub-client.mjs';

export class RegressionError extends Error {}

export function check(ok, message) {
  if (!ok) throw new RegressionError(message);
}

export function id(value) {
  check(typeof value === 'string' && /^[a-zA-Z0-9_-]{1,128}$/.test(value), '标识格式无效');
  return value;
}

// JSON 对象字段重排不改变绑定和幂等键，数组仍保留排名顺序。
export const digest = value => createHash('sha256').update(JSON.stringify(value, (_, item) =>
  item && typeof item === 'object' && !Array.isArray(item)
    ? Object.fromEntries(Object.keys(item).sort().map(key => [key, item[key]])) : item)).digest('hex');

export function validateSchedule(plan) {
  const { limits, intervalMinutes, tokenBudget } = plan;
  const hub = localOrigin(plan.hub, 'http:');
  check(Number.isSafeInteger(intervalMinutes) && intervalMinutes >= 1 && intervalMinutes <= 10080,
    '间隔必须为 1 至 10080 分钟');
  check(Number.isSafeInteger(tokenBudget) && tokenBudget > 0, '需要正整数预算');
  check(limits && !Array.isArray(limits) && Object.keys(limits).length > 0 && Object.entries(limits).every(([metric, limit]) =>
    /^[a-zA-Z0-9_.-]{1,128}$/.test(metric) && Number.isFinite(limit) && limit >= 0 && limit <= 1),
  '指标及允许的均值绝对下降量无效');
  return hub;
}

export function validate(plan) {
  const hub = validateSchedule(plan);
  const { projectId, suiteId, baselineTaskId, baselineSutId, candidateSutId, limits,
    intervalMinutes, tokenBudget } = plan;
  [projectId, suiteId, baselineTaskId, baselineSutId, candidateSutId].forEach(id);
  // 同项目、同套件、同基线共用趋势。候选版本和规则变化保留在各次快照里。
  const series = digest([hub, projectId, suiteId, baselineTaskId, baselineSutId]);
  const key = digest([series, candidateSutId, intervalMinutes, tokenBudget, Object.entries(limits).sort()]);
  return { series, key, prefix: '/api/v1/projects/' + projectId };
}

export function openHistory(path) {
  const db = new DatabaseSync(path);
  db.exec(`PRAGMA busy_timeout = 5000;
    CREATE TABLE IF NOT EXISTS runs (
      event TEXT PRIMARY KEY, series TEXT NOT NULL, plan TEXT NOT NULL, slot INTEGER NOT NULL,
      task TEXT, result TEXT, webhook TEXT, delivered INTEGER NOT NULL DEFAULT 0, UNIQUE(plan, slot)
    );
    CREATE INDEX IF NOT EXISTS history ON runs(series, slot);`);
  if (!db.prepare('PRAGMA table_info(runs)').all().some(column => column.name === 'webhook')) {
    db.exec('ALTER TABLE runs ADD COLUMN webhook TEXT');
  }
  return db;
}

export function history(db, plan) {
  return db.prepare('SELECT result FROM runs WHERE series=? AND result IS NOT NULL ORDER BY slot, event')
    .all(validate(plan).series).map(row => JSON.parse(row.result));
}

export function trend(results) {
  const rows = ['| 周期起点 UTC | 候选任务 | 指标 | 基线 | 候选 | 均值变化 | 退化题数 | 状态 |',
    '| --- | --- | --- | ---: | ---: | ---: | ---: | --- |'];
  for (const item of results) {
    const prefix = '| ' + item.scheduledAt + ' | ' + item.taskId + ' | ';
    if (!item.metrics) rows.push(prefix + '— | — | — | — | — | ' + item.status + ' |');
    for (const score of item.metrics ?? []) {
      rows.push(prefix + [score.metric, score.baseline.toFixed(4), score.candidate.toFixed(4),
        score.delta.toFixed(4), score.regressed + '/' + item.count, score.alert ? '退化' : '通过'].join(' | ') + ' |');
    }
  }
  return rows.join('\n');
}

function verifyTask(task, plan, taskId, sut, count) {
  check(task.id === taskId && task.suiteId === plan.suiteId &&
    task.sutIds?.length === 1 && task.sutIds[0] === sut, '任务与冻结套件或被测版本不符');
  if (task.status === 'SUCCEEDED') {
    check(task.completedSamples === count && task.totalSamples === count, '需要全量成功的评测任务');
  }
}

async function verifyBaseline(api, prefix, plan) {
  const suite = await api(prefix + '/suites/' + plan.suiteId);
  check(suite.id === plan.suiteId && Object.keys(plan.limits).every(metric => suite.evaluatorIds.includes(metric)),
    '监控指标与套件不符');
  const version = await api(prefix + '/datasets/' + id(suite.datasetId) + '/versions/' + id(suite.datasetVersionId));
  const count = version.sampleCount;
  check(version.id === suite.datasetVersionId && version.status === 'PUBLISHED' &&
    Number.isSafeInteger(count) && count > 0 && (version.splits.EVAL ?? 0) + (version.splits.GOLD ?? 0) === count,
  '需要已发布的纯评测分区');
  const baseline = await api(prefix + '/evaluations/' + plan.baselineTaskId);
  verifyTask(baseline, plan, plan.baselineTaskId, plan.baselineSutId, count);
  check(baseline.status === 'SUCCEEDED', '基线未成功');
  return count;
}

// 服务端按样本标识和内容指纹配对。仅保留聚合，任何缺页、缺分或错配都不产生趋势点。
export async function compare(api, path, plan, metric, count) {
  const { baselineTaskId, baselineSutId, candidateSutId } = plan;
  const query = new URLSearchParams({ baselineTaskId, baselineSutId, candidateSutId, metric, pageSize: '50' });
  const seen = new Set();
  let left = 0, right = 0, down = 0, up = 0;
  let summary;
  const score = value => Number.isFinite(value) && value >= 0 && value <= 1;
  for (let page = 1; seen.size < count; page++) {
    query.set('page', String(page));
    const diff = await api(path + '/comparison?' + query);
    summary ??= { regressed: diff.regressed, improved: diff.improved, unchanged: diff.unchanged };
    check(Object.keys(summary).every(key => summary[key] === diff[key]), '分页汇总不一致');
    check(diff.page === page && diff.pageSize === 50 && diff.total === count && diff.metric === metric &&
      diff.baselineSutId === baselineSutId && diff.candidateSutId === candidateSutId &&
      diff.baselineOnly === 0 && diff.candidateOnly === 0 && diff.unscored === 0 &&
      diff.items.length === Math.min(count - seen.size, 50), '比较结果不完整或版本不符');
    for (const { sampleId, baselineScore, candidateScore, delta } of diff.items) {
      check(typeof sampleId === 'string' && sampleId && !seen.has(sampleId) && score(baselineScore) &&
        score(candidateScore) && Number.isFinite(delta) &&
        Math.abs(candidateScore - baselineScore - delta) < 1e-9, '样本重复或分数无效');
      seen.add(sampleId);
      left += baselineScore;
      right += candidateScore;
      if (delta < -1e-9) down++;
      if (delta > 1e-9) up++;
    }
    if (seen.size === count) {
      check(diff.regressed === down && diff.improved === up && diff.unchanged === count - down - up,
        '逐题变化与汇总不一致');
    }
  }
  const delta = (right - left) / count;
  const limit = plan.limits[metric];
  return { metric, baseline: left / count, candidate: right / count, delta, limit,
    improved: up, regressed: down, alert: -delta > limit + 1e-12 };
}

// 先持久化再通知。投递失败沿用相同事件键重试，接收端按键去重。
async function deliver(db, key, notify, webhook) {
  const pending = db.prepare('SELECT event, result, webhook FROM runs WHERE plan=? AND delivered=0 AND result IS NOT NULL');
  for (const row of pending.all(key)) {
    const result = JSON.parse(row.result);
    if (result.status !== 'PASS') {
      // 仅持久化目标指纹，防止重启后将失败的 HTTPS 投递降级为本地输出或转发到其他地址。
      check(!row.webhook || (webhook && row.webhook === digest(webhook)), '待投递告警需要恢复原通知地址');
      await notify(result, webhook);
    }
    db.prepare('UPDATE runs SET delivered=1 WHERE event=?').run(row.event);
  }
}

export async function tick(db, plan, api, notify, now = Date.now(), webhook) {
  const { series, key, prefix } = validate(plan);
  const duration = plan.intervalMinutes * 60000;
  const slot = Math.floor(now / duration) * duration;
  // 未完成任务跨周期优先续查。重启不补发停机期间的所有任务。
  let row = db.prepare('SELECT * FROM runs WHERE plan=? AND (result IS NULL OR slot=?) ORDER BY slot LIMIT 1')
    .get(key, slot);
  if (row?.result) {
    await deliver(db, key, notify, webhook);
    return JSON.parse(row.result);
  }
  const count = await verifyBaseline(api, prefix, plan);
  if (!row) {
    const event = digest([key, slot]);
    db.prepare('INSERT OR IGNORE INTO runs(event,series,plan,slot) VALUES(?,?,?,?)').run(event, series, key, slot);
    row = db.prepare('SELECT * FROM runs WHERE event=?').get(event);
  }
  if (!row.task) {
    const request = { suiteId: plan.suiteId, sutIds: [plan.candidateSutId], samplingRate: 1,
      name: '定时回归 ' + new Date(row.slot).toISOString(), performanceMode: true,
      concurrency: 2, tokenBudget: plan.tokenBudget };
    const task = await api(prefix + '/evaluations', 'POST', request, row.event);
    row.task = id(task.id);
    db.prepare('UPDATE runs SET task=? WHERE event=? AND task IS NULL').run(row.task, row.event);
  }
  const path = prefix + '/evaluations/' + row.task;
  const task = await api(path);
  verifyTask(task, plan, row.task, plan.candidateSutId, count);
  check(task.performanceMode === true && task.id !== plan.baselineTaskId, '候选必须独立实调');
  const result = { eventId: row.event, projectId: plan.projectId, suiteId: plan.suiteId,
    baselineTaskId: plan.baselineTaskId, baselineSutId: plan.baselineSutId,
    candidateSutId: plan.candidateSutId, taskId: row.task, scheduledAt: new Date(row.slot).toISOString(),
    status: task.status };
  if (['QUEUED', 'PENDING', 'RUNNING', 'PAUSED'].includes(task.status)) {
    await deliver(db, key, notify, webhook);
    return result;
  }
  if (task.status === 'SUCCEEDED') {
    result.count = count;
    result.metrics = [];
    for (const metric of Object.keys(plan.limits)) {
      result.metrics.push(await compare(api, path, plan, metric, count));
    }
    result.status = result.metrics.some(item => item.alert) ? 'REGRESSION' : 'PASS';
  } else {
    check(['FAILED', 'CANCELLED'].includes(task.status), '未知评测状态');
  }
  db.prepare('UPDATE runs SET result=?, webhook=? WHERE event=? AND result IS NULL')
    .run(JSON.stringify(result), webhook && result.status !== 'PASS' ? digest(webhook) : null, row.event);
  await deliver(db, key, notify, webhook);
  return result;
}
