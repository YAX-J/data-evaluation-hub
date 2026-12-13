// 使用合成明细检查验收规则。实际服务链路由隔离环境中的 Measure-InferenceBatch 单独执行。
import assert from 'node:assert/strict';
import test from 'node:test';
import { localOrigin, verifyQuota, verifyTask } from '../Measure-InferenceBatch.mjs';

const binding = { datasetVersionId: 'v1', targetId: 'target' };

// 只构造已知的 24 条复评结果，各样本都应复用首次成功的输出。
function warmRun() {
  const task = {
    id: 'warm', status: 'SUCCEEDED', tokens: 0,
    checkpoint: {
      total: 24, completed: 24, failed: 0, actualTokens: 0,
      tokenBudget: 288, overageTokens: 0, performanceMode: false,
    },
  };
  const rows = Array.from({ length: 24 }, (_, i) => ({
    sample_id: 'sample-' + (i + 1), dataset_version_id: 'v1', target_id: 'target', revision: '1',
    answer: String(i + 2) + (i === 2 ? '@2' : '@1'), input_tokens: '10', output_tokens: '2',
    error_code: null,
    usage_json: JSON.stringify({ cacheHit: 1, billedInputTokens: 0, billedOutputTokens: 0, sutUsageUnknown: false }),
  }));
  return { task, rows };
}

test('只允许独立的本机回环地址，不接受外部域名、凭证、路径或查询参数', () => {
  assert.equal(localOrigin('http://127.0.0.1:8080/'), 'http://127.0.0.1:8080');
  for (const address of [undefined, 'http://example.invalid:8080', 'http://127.0.0.1:80',
    'http://user@127.0.0.1:8080', 'http://127.0.0.1:8080/login', 'http://127.0.0.1:8080/?secret=1']) {
    assert.throws(() => localOrigin(address));
  }
});

test('复评必须保留原缓存，拒绝重复、错版本、错修订、内容污染和命中后再计费', () => {
  const { task, rows } = warmRun();
  const checked = verifyTask('afterFresh', task, rows, binding);
  assert.equal(checked.hits, 24);
  assert.equal(checked.knownTokens, 0);
  assert.throws(() => verifyTask('warm', task, rows.slice(1), binding), /缺失/);
  for (const patch of [
    { sample_id: 'sample-2' }, { dataset_version_id: 'v2' }, { target_id: 'other' }, { revision: '2' },
    { answer: '2@2' }, { input_tokens: null }, { usage_json: '{"cacheHit":1,"billedInputTokens":10}' },
  ]) {
    const altered = [{ ...rows[0], ...patch }, ...rows.slice(1)];
    assert.throws(() => verifyTask('warm', task, altered, binding));
  }
});

test('断点续跑只改变第三条修订，失败历史保留未知，同时对账已报告的 288 Token', () => {
  const { task, rows } = warmRun();
  task.tokens = task.checkpoint.actualTokens = 288;
  for (const row of rows) {
    row.usage_json = JSON.stringify({
      cacheHit: 0, billedInputTokens: 10, billedOutputTokens: 2, sutUsageUnknown: false,
    });
  }
  const retried = rows[2];
  retried.revision = '2';
  assert.throws(() => verifyTask('resume', task, rows, binding), /未知/);
  retried.usage_json = JSON.stringify({
    cacheHit: 0, billedInputTokens: null, billedOutputTokens: null, cost: null, sutUsageUnknown: true,
  });
  const result = verifyTask('resume', task, rows, binding);
  assert.equal(result.unknownHistory, 1);
  assert.equal(result.knownTokens, 288);
  rows[0].revision = '2';
  assert.throws(() => verifyTask('resume', task, rows, binding), /修订号/);
});

test('单并发首笔超预算必须停止，保留全部已发生用量、差额和失败原因', () => {
  const { task, rows } = warmRun();
  Object.assign(task, { status: 'FAILED', tokens: 12, error: 'TOKEN_BUDGET_EXCEEDED' });
  Object.assign(task.checkpoint, {
    actualTokens: 12, completed: 1, performanceMode: true, tokenBudget: 1, overageTokens: 11,
  });
  const row = { ...rows[0], answer: '2@3', usage_json: JSON.stringify({
    cacheHit: 0, billedInputTokens: 10, billedOutputTokens: 2, sutUsageUnknown: false,
  }) };
  assert.equal(verifyTask('overage', task, [row], binding).knownTokens, 12);
  assert.throws(() => verifyTask('overage', task, [row, rows[1]], binding), /重复/);
  task.checkpoint.overageTokens = 0;
  assert.throws(() => verifyTask('overage', task, [row], binding), /超额/);
});

test('项目总账必须逐阶段一致，拒绝预占残留、重复扣费或跨月混用', () => {
  const quota = { month: '2026-12', monthlyTokensUsed: 588, monthlyTokensReserved: 0 };
  verifyQuota(quota, 588, 0, '2026-12');
  assert.throws(() => verifyQuota(quota, 588, 1, '2026-12'));
  assert.throws(() => verifyQuota(quota, 576, 0, '2026-12'));
  assert.throws(() => verifyQuota(quota, 588, 0, '2027-01'));
});
