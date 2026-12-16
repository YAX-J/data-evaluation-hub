import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { setTimeout as wait } from 'node:timers/promises';
import { isDeepStrictEqual } from 'node:util';
import { hubClient } from '../stellar-holdout/hub-client.mjs';
import { check, history, openHistory, RegressionError, tick, trend, validate, validateSchedule } from './monitor.mjs';
import { bind, stellarSamples } from './retrieval.mjs';

function notificationTarget() {
  if (!process.env.HUB_REGRESSION_WEBHOOK) return;
  const url = new URL(process.env.HUB_REGRESSION_WEBHOOK);
  check(url.protocol === 'https:' && !url.username && !url.password && !url.hash, '通知地址无效');
  return url.href;
}

async function notify(result, url) {
  const body = JSON.stringify(result);
  console.error(body);
  if (!url) return;
  const response = await fetch(url, { method: 'POST', body, redirect: 'error', signal: AbortSignal.timeout(10000),
    headers: { 'Content-Type': 'application/json', 'Idempotency-Key': result.eventId } });
  await response.body?.cancel();
  check(response.ok, '通知投递失败');
}

async function main([action, filename, directory = 'target/regression', depth = '10']) {
  check(['stellar', 'bind', 'once', 'watch', 'history', 'trend'].includes(action) && filename,
    '用法 node scripts/regression/run.mjs stellar|bind|once|watch|history|trend 文件 [目录] [深度]');
  const input = JSON.parse(await readFile(filename, 'utf8'));
  await mkdir(directory, { recursive: true });
  if (action === 'stellar') {
    const samples = stellarSamples(input, Number(depth));
    await writeFile(join(directory, 'retrieval.jsonl'), samples.map(row => JSON.stringify(row)).join('\n') + '\n',
      { flag: 'wx' });
    console.log(JSON.stringify({ included: samples.length, excluded: input.cases.length - samples.length }));
    return;
  }
  if (action !== 'bind') validate(input);
  if (action === 'history' || action === 'trend') {
    const db = openHistory(join(directory, 'history.sqlite'));
    try {
      const results = history(db, input);
      console.log(action === 'trend' ? trend(results) : JSON.stringify(results, null, 2));
    } finally {
      db.close();
    }
    return;
  }
  check(process.env.HUB_USERNAME && process.env.HUB_PASSWORD, '需要 Hub 账号环境变量');
  if (action === 'bind') {
    validateSchedule(input);
    const client = hubClient(input.hub);
    await client.login();
    const plan = await bind(client.api, input);
    const path = join(directory, validate(plan).key + '.local.json');
    const content = JSON.stringify(plan, null, 2) + '\n';
    try {
      await writeFile(path, content, { flag: 'wx' });
    } catch (error) {
      if (error.code !== 'EEXIST' || !isDeepStrictEqual(JSON.parse(await readFile(path, 'utf8')), plan)) throw error;
    }
    console.log('基线已提交，成功后使用计划文件 ' + path);
    return;
  }
  const webhook = notificationTarget();
  const db = openHistory(join(directory, 'history.sqlite'));
  const duration = input.intervalMinutes * 60000;
  try {
    do {
      try {
        const client = hubClient(input.hub);
        await client.login();
        const deadline = Date.now() + 900000;
        let result;
        do {
          result = await tick(db, input, client.api, notify, Date.now(), webhook);
          if (!['RUNNING', 'PENDING', 'QUEUED'].includes(result.status)) break;
          check(Date.now() < deadline, '等待超时');
          await wait(5000);
        } while (true);
        console.log(JSON.stringify(result));
        if (action === 'once') {
          process.exitCode = result.status === 'PASS' ? 0 : result.status === 'REGRESSION' ? 1 : 2;
          return;
        }
        const next = result.status === 'PAUSED' ? Date.now() + 60000 : Date.parse(result.scheduledAt) + duration;
        await wait(Math.max(1000, next - Date.now()));
      } catch (error) {
        if (action === 'once') throw error;
        console.error(diagnostic(error) + ' 60 秒后续查。');
        await wait(60000);
      }
    } while (true);
  } finally {
    db.close();
  }
}

// JSON 解析错误可能自带样本片段或通知地址，命令行只返回固定诊断。
function diagnostic(error) {
  if (error instanceof RegressionError) return error.message;
  if (Number.isInteger(error.status)) return 'Hub 请求失败，HTTP ' + error.status;
  if (error.code === 'EEXIST') return '输出文件已存在，请使用独立目录。';
  return '执行失败，请核对文件、登录状态、服务和通知配置。';
}

main(process.argv.slice(2)).catch(error => {
  console.error(diagnostic(error));
  process.exitCode = 2;
});
