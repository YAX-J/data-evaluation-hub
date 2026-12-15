import { expect, test, type Page } from '@playwright/test';
import { citationMetric } from '../src/lib/answerEvidence';

// 仅拦截本用例的 API，不登录真实项目，也不给冻结留出题写入模拟意见。
test.skip(!process.env.E2E_BASE_URL, '需要本地前端地址');
const time = '2026-12-14T08:00:00Z';
const metric = citationMetric;
const sampleId = 'q-01';
const task = {
  id: 'candidate',
  name: '候选任务',
  status: 'SUCCEEDED',
  createdAt: time,
  progress: 100,
  error: null,
  outputVersionId: null,
  suiteId: 'suite',
  sutIds: ['new'],
  completedSamples: 1,
  totalSamples: 1,
};
const base = { ...task, id: 'baseline', name: '基线任务', sutIds: ['old'] };
const list = (items: unknown[]) => ({ items, total: items.length, page: 1, pageSize: 10 });

async function fixture(page: Page, refused: boolean) {
  const permissions = refused ? ['PROJECT_READ', 'ARENA_REVIEW'] : ['PROJECT_READ'];
  const project = {
    id: 'p',
    name: '证据测试',
    role: refused ? 'EVALUATOR' : 'VIEWER',
    description: '',
    createdAt: time,
    permissions,
  };
  const calls: string[] = [];
  const writes: unknown[] = [];
  const citations = ['原句一', '原句二'].map((snippet, i) => ({
    kind: 'post',
    postId: String(i + 1),
    snippet,
    title: '文档' + (i + 1),
    chunkIndex: '0',
    version: 'v1',
  }));
  const reviews: { verdict: string }[] = [];
  await page.addInitScript(() => localStorage.setItem('hub:project', 'p'));
  // React 开发模式会取消首次挂载的读取，只统计真正完成的证据查询。
  page.on('requestfinished', (request) => {
    const url = new URL(request.url());
    if (url.pathname.endsWith('/evidence')) {
      calls.push(url.pathname.replace('/api/v1/projects/p/evaluations', '') + url.search);
    }
  });
  await page.route('**/api/v1/**', async (route) => {
    const req = route.request();
    const url = new URL(req.url());
    const path = url.pathname.replace('/api/v1', '').replace('/projects/p/evaluations', '');
    const send = (json: unknown) => route.fulfill({ json });
    switch (path) {
      case '/auth/me':
        return send({
          id: 'reviewer',
          name: '测试',
          email: 'test@example.invalid',
          permissions: [],
        });
      case '/projects':
        return send(list([project]));
      case '/projects/p':
        return send(project);
      case '':
        return send(list([base, task]));
      case '/candidate':
        return send(task);
      case '/baseline':
        return send(base);
      case '/candidate/answer-quality':
      case '/baseline/answer-quality': {
        const left = path.startsWith('/baseline');
        return send(
          list([
            {
              sampleId,
              sampleHash: 'input',
              category: 'extract',
              answerable: !refused,
              outcome: refused ? 'REFUSED' : 'ANSWERED',
              passed: { [metric]: left },
              verdict: left ? 'CORRECT' : (reviews[0]?.verdict ?? null),
            },
          ]),
        );
      }
      case '/candidate/scores':
        return send(
          list([
            {
              sampleId,
              sutId: 'new',
              scores: { [metric]: 0 },
              reasons: { [metric]: '证据不符' },
              errorCode: null,
            },
          ]),
        );
      case '/candidate/badcases/clusters':
        return send([]);
      case '/candidate/badcases':
        return send(
          list([
            {
              id: 'badcase',
              sampleId: 'failed',
              sutId: 'new',
              input: '超时问题',
              expected: null,
              actual: '',
              reason: '调用超时',
              category: 'FAILURE',
              score: null,
              feedbackDatasetVersionId: null,
              feedback: null,
            },
          ]),
        );
      case '/candidate/report':
        return send({
          taskId: task.id,
          name: '报告',
          generatedAt: time,
          metrics: [{ key: metric, name: '正文引用', unit: '', higherIsBetter: true, values: [] }],
          usage: {
            inputTokens: 0,
            outputTokens: 0,
            cacheHitRate: null,
            cost: null,
            currency: 'CNY',
          },
        });
      case '/candidate/comparison':
        return send({
          metric,
          improved: 0,
          unchanged: 0,
          regressed: 1,
          baselineOnly: 0,
          candidateOnly: 0,
          unscored: 0,
          baselineSutId: 'old',
          candidateSutId: 'new',
          ...list([
            {
              sampleId,
              baseline: '原句一 [1]',
              candidate: '错误句 [2]',
              baselineScore: 1,
              candidateScore: 0,
              delta: -1,
            },
          ]),
        });
      case '/candidate/evidence':
      case '/baseline/evidence':
      case '/candidate/evidence/reviews': {
        const left = path.startsWith('/baseline');
        if (url.searchParams.get('sampleId') === 'failed') {
          return send({
            sampleId: 'failed',
            prompt: '超时问题',
            answerable: false,
            expectedAnswer: '',
            refusals: [],
            absentTitles: [],
            sources: [],
            answer: '',
            doneReason: '',
            citations: [],
            scores: {},
            reasons: {},
            errorCode: 'TIMEOUT',
            answerFingerprint: 'c'.repeat(64),
            reviews: [],
          });
        }
        if (req.method() === 'POST') {
          const body = req.postDataJSON();
          writes.push(body);
          reviews.unshift({ ...body, reviewerId: 'reviewer', reviewedAt: time });
        }
        return send({
          sampleId,
          prompt: '构造问题',
          answerable: !refused,
          expectedAnswer: '',
          refusals: [],
          absentTitles: [],
          sources: [{ kind: 'post', id: '1', version: 'v1', quotes: ['预期原句'] }],
          answer: refused
            ? '暂无资料。附加断言。'
            : left
              ? '原句一 [1]\n\n原句二 [2]'
              : '错误句 [2]\n\n原句二 [2]',
          doneReason: refused ? 'refused' : 'stop',
          citations,
          scores: { [metric]: left ? 1 : 0 },
          reasons: { [metric]: left ? '核验通过' : '原句不在引用片段中' },
          errorCode: '',
          answerFingerprint: (left ? 'a' : 'b').repeat(64),
          reviews,
        });
      }
      default:
        return route.fulfill({
          status: 404,
          json: { code: 'NOT_FOUND', message: '未配置的测试请求' },
        });
    }
  });
  await page.goto('/evaluations/candidate');
  await expect(page.getByRole('button', { name: '查看证据' })).toBeVisible();
  expect(calls).toHaveLength(0);
  return { calls, writes };
}

test('退化样本按需加载两个版本，引用编号可定位原文，读者无提交入口', async ({ page }) => {
  const { calls } = await fixture(page, false);
  await page.getByRole('tab', { name: '基线对比' }).click();
  await page.locator('.comparison-select .ant-select').click();
  await page.getByText('基线任务', { exact: true }).last().click();
  await page.getByRole('button', { name: '对比证据' }).click();
  const drawer = page.getByRole('dialog');
  await expect(drawer.getByText('正文引用 退化 1')).toBeVisible();
  await expect(drawer.getByText('预期原句')).toBeVisible();
  const left = drawer.getByRole('region', { name: '基线' });
  await expect(left.getByText('原句一', { exact: true })).toBeVisible();
  await left.getByRole('button', { name: '[2]' }).click();
  await expect(left.locator('mark')).toHaveText('原句二');
  await expect(left.getByText('原句二', { exact: true })).toBeVisible();
  await expect(drawer.locator('.qa-changed')).toHaveCount(2);
  await expect(drawer.getByText('证据不符')).toBeVisible();
  await expect(drawer.getByRole('button', { name: '提交复核' })).toHaveCount(0);
  expect(calls.sort()).toEqual([
    '/baseline/evidence?sutId=old&sampleId=q-01',
    '/candidate/evidence?sutId=new&sampleId=q-01',
  ]);
});

test('难例中的超时调用不判为拒答，也不能提交复核', async ({ page }) => {
  const { writes } = await fixture(page, true);
  await page.getByRole('tab', { name: '难例与回流' }).click();
  await page.getByRole('button', { name: '查看证据' }).click();
  const drawer = page.getByRole('dialog');
  await expect(drawer.getByText('调用失败')).toBeVisible();
  await expect(drawer.getByText('TIMEOUT')).toBeVisible();
  await expect(drawer.getByText('待语义复核')).toHaveCount(0);
  await expect(drawer.getByRole('button', { name: '提交复核' })).toHaveCount(0);
  expect(writes).toHaveLength(0);
});

test('答案更新后拒绝旧意见，重新加载时清空上一次复核选择', async ({ page }) => {
  const { writes } = await fixture(page, true);
  await page.getByRole('button', { name: '查看证据' }).click();
  const drawer = page.getByRole('dialog');
  await drawer.getByText('未夹带', { exact: true }).click();
  await drawer.getByText('正确', { exact: true }).click();
  await drawer.getByRole('textbox').fill('旧答案的复核依据');
  await page.route('**/evidence/reviews?*', (route) =>
    route.fulfill({ status: 409, json: { code: 'CONFLICT', message: '答案已变化' } }),
  );
  await drawer.getByRole('button', { name: '提交复核' }).click();
  // 统一错误组件只显示安全文案和错误码，不透传服务端消息。
  await expect(drawer.getByText(/错误码 CONFLICT/)).toBeVisible();
  await page.route('**/candidate/evidence?*', (route) =>
    route.fulfill({
      json: {
        sampleId,
        prompt: '构造问题',
        answerable: false,
        expectedAnswer: '',
        refusals: [],
        absentTitles: [],
        sources: [],
        answer: '更新后的拒答正文',
        doneReason: 'refused',
        citations: [],
        scores: {},
        reasons: {},
        errorCode: '',
        answerFingerprint: 'd'.repeat(64),
        reviews: [],
      },
    }),
  );
  await drawer.getByRole('button', { name: '重新加载证据' }).click();
  await expect(drawer.getByText('更新后的拒答正文')).toBeVisible();
  await expect(drawer.getByRole('textbox')).toHaveValue('');
  await expect(drawer.getByRole('radio', { checked: true })).toHaveCount(0);
  expect(writes).toHaveLength(0);
});

test('拒答须核实夹带事实，提交后保留原分与复核记录', async ({ page }) => {
  const { writes } = await fixture(page, true);
  await page.getByRole('button', { name: '查看证据' }).click();
  const drawer = page.getByRole('dialog');
  const submit = drawer.getByRole('button', { name: '提交复核' });
  await submit.click();
  await expect(drawer.getByText('请核对拒答正文')).toBeVisible();
  expect(writes).toHaveLength(0);
  await drawer.getByText('夹带事实', { exact: true }).click();
  await expect(drawer.getByRole('radio', { name: '正确' })).toBeDisabled();
  await drawer.getByText('错误', { exact: true }).click();
  await drawer.getByRole('textbox').fill('拒答后仍有断言');
  await submit.click();
  await expect(drawer.getByText('拒答后仍有断言', { exact: true })).toBeVisible();
  await expect(drawer.getByText('正文引用 0')).toBeVisible();
  expect(writes).toEqual([
    {
      answerFingerprint: 'b'.repeat(64),
      verdict: 'INCORRECT',
      containsFacts: true,
      comment: '拒答后仍有断言',
    },
  ]);
});

test('质量页从未复核样本下钻，提交后刷新统计，按同题比较并导出', async ({ page }) => {
  await fixture(page, true);
  await page.getByRole('tab', { name: '问答质量' }).click();
  const quality = page.locator('.quality-panel');
  await expect(quality.getByText(/未复核 1 题/)).toBeVisible();
  await quality.getByRole('button', { name: '查看证据' }).click();
  const drawer = page.getByRole('dialog');
  await drawer.getByText('夹带事实', { exact: true }).click();
  await drawer.getByText('错误', { exact: true }).click();
  await drawer.getByRole('textbox').fill('实际夹带事实');
  await drawer.getByRole('button', { name: '提交复核' }).click();
  await expect(drawer.getByText('实际夹带事实', { exact: true })).toBeVisible();
  await drawer.locator('.ant-drawer-close').click();
  await expect(drawer).toBeHidden();
  await expect(quality.getByText(/未复核 0 题/)).toBeVisible();
  await quality.locator('.quality-baseline .ant-select').click();
  await page.getByText('基线任务', { exact: true }).last().click();
  await expect(quality.getByText(/语义改善 0 题，持平 0 题，退化 1 题/)).toBeVisible();
  await quality.getByRole('button', { name: '对比证据' }).click();
  await expect(page.getByRole('dialog').getByText('问答证据对比', { exact: false })).toBeVisible();
  await drawer.locator('.ant-drawer-close').click();
  await expect(drawer).toBeHidden();
  const pending = page.waitForEvent('download');
  await quality.getByRole('button', { name: '导出质量报告' }).click();
  const download = await pending;
  const { readFile } = await import('node:fs/promises');
  const text = await readFile(await download.path(), 'utf8');
  expect(text).not.toContain('实际夹带事实');
  expect(JSON.parse(text)).toMatchObject({
    comparison: { paired: 1, comparable: 1, regressed: 1 },
    current: { summary: { coverage: { value: 1 }, semantic: { value: 0 } } },
  });
});
