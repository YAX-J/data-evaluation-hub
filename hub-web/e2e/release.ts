import { randomUUID } from 'node:crypto';
import { writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { expect, test, type Page } from '@playwright/test';
import { z } from 'zod';
import * as c from '../src/services/contracts';

// 复用浏览器的真实登录会话，所有写操作均由网关校验项目权限和 CSRF。
export async function verifyRelease(
  browser: Page,
  projectId: string,
  evaluationId: string,
  outputId: string,
  goodSha: string,
  regressedEndpoint: string,
  badSha: string,
  reviewAndPublish: (page: Page, version: string) => Promise<void>,
) {
  const root = `/api/v1/projects/${projectId}`;
  const evidence: Record<string, string> = { projectId, evaluationId, goodSha, badSha };
  const post = async (path: string, data: unknown, key: string = randomUUID()) => {
    const cookie = (await browser.context().cookies(browser.url())).find(
      (item) => item.name === 'XSRF-TOKEN',
    );
    expect(cookie).toBeDefined();
    return browser.request.post(path, {
      headers: { 'X-XSRF-TOKEN': decodeURIComponent(cookie!.value), 'Idempotency-Key': key },
      data,
    });
  };
  async function read<T>(path: string, schema: z.ZodType<T>) {
    const response = await browser.request.get(root + path);
    expect(response.status(), path).toBe(200);
    return schema.parse(await response.json());
  }
  async function create<T>(path: string, data: unknown, schema: z.ZodType<T>, key?: string) {
    const response = await post(root + path, data, key);
    expect(response.ok(), `${path} 返回 HTTP ${response.status()}`).toBeTruthy();
    return schema.parse(await response.json());
  }
  async function run(suiteId: string, sutId: string, commitSha?: string, samplingRate = 1) {
    const task = await create(
      '/evaluations',
      {
        suiteId,
        sutIds: [sutId],
        name: `验收-${randomUUID()}`,
        commitSha,
        tokenBudget: 1000,
        concurrency: 1,
        samplingRate,
        performanceMode: true,
      },
      c.evalTaskSchema,
    );
    await expect
      .poll(
        async () => {
          const current = await read(`/evaluations/${task.id}`, c.evalTaskSchema);
          return current.status;
        },
        { intervals: [1000, 3000, 5000], timeout: 180_000 },
      )
      .toBe('SUCCEEDED');
    return task.id;
  }

  try {
    expect(goodSha).toMatch(/^([a-f0-9]{40}|[a-f0-9]{64})$/);
    expect(badSha).toMatch(/^([a-f0-9]{40}|[a-f0-9]{64})$/);
    expect(badSha).not.toBe(goodSha);
    const original = await read(`/evaluations/${evaluationId}`, c.evalTaskSchema);
    expect(original).toMatchObject({ status: 'SUCCEEDED', commitSha: goodSha, totalSamples: 2 });
    const sutId = original.sutIds[0];
    const suite = await read(`/suites/${original.suiteId}`, c.suiteSchema);
    expect(suite.datasetVersionId).toBe(outputId);
    evidence.suiteId = suite.id;
    evidence.versionId = suite.datasetVersionId;
    evidence.datasetId = suite.datasetId;
    evidence.goodSut = sutId;
    const published = await read(
      `/datasets/${suite.datasetId}/versions/${outputId}`,
      c.versionSchema,
    );
    expect(published).toMatchObject({ status: 'PUBLISHED', sampleCount: 2 });
    evidence.sourceVersion = published.parentVersionIds[0];
    const metric = 'exact-match';
    const rules = [{ metric, operator: 'GTE', threshold: 1, hardBlocker: true }];
    const policy = await create(
      '/gates',
      {
        name: '全量放行',
        suiteId: suite.id,
        baselineMissingBehavior: 'BLOCK',
        enabled: true,
        rules,
      },
      c.gateSchema,
    );
    const path = `/gates/${policy.id}/evaluate`;
    const key = randomUUID();
    const body = { taskId: evaluationId, sutId, commitSha: goodSha };
    const passed = await create(path, body, c.gateResultSchema, key);
    expect(passed).toMatchObject({ status: 'PASS', commitSha: goodSha, taskId: evaluationId });
    evidence.passAudit = passed.id;
    expect((await create(path, body, c.gateResultSchema, key)).id).toBe(passed.id);
    expect((await post(root + path, { ...body, commitSha: badSha })).status()).toBe(409);

    // 预检必须被拒绝，且不能替换正式榜中的两条样本。
    const preview = await run(suite.id, sutId, undefined, 0.05);
    evidence.preview = preview;
    expect((await post(root + path, { ...body, taskId: preview })).status()).toBe(409);
    const ranking = `/leaderboard?suiteId=${suite.id}`;
    for (const [query, samplingPercent, sampleCount] of [
      ['', 100, 2],
      ['&samplingPercent=5', 5, 1],
    ] as const) {
      const result = await read(ranking + query, c.page(c.leaderboardSchema));
      expect(result.items).toHaveLength(1);
      expect(result.items[0]).toMatchObject({
        sutId,
        samplingPercent,
        sampleCount,
        scoredSamples: sampleCount,
      });
    }

    const badSut = await create(
      '/suts',
      {
        name: '退化版本',
        version: badSha,
        adapterId: 'http-rest',
        endpoint: regressedEndpoint,
        config: {},
      },
      c.sutSchema,
    );
    const degraded = await run(suite.id, badSut.id, badSha);
    evidence.regressionTask = degraded;
    evidence.regressedSut = badSut.id;
    const regression = await create(
      '/gates',
      {
        name: '基线零退化',
        suiteId: suite.id,
        baselineTaskId: evaluationId,
        baselineSutId: sutId,
        baselineMissingBehavior: 'BLOCK',
        enabled: true,
        rules: [{ ...rules[0], maxRegression: 0 }],
      },
      c.gateSchema,
    );
    const blocked = await create(
      `/gates/${regression.id}/evaluate`,
      { taskId: degraded, sutId: badSut.id, commitSha: badSha },
      c.gateResultSchema,
    );
    expect(blocked.status).toBe('FAIL');
    expect(blocked.ruleResults).toContainEqual(
      expect.objectContaining({
        status: 'FAIL',
        reason: 'REGRESSION_LIMIT_EXCEEDED',
        baselineValue: 1,
      }),
    );
    evidence.failAudit = blocked.id;
    const audits = await read('/gate-results', c.page(c.gateResultSchema));
    expect(audits.total).toBe(2);
    expect(audits.items.map((audit) => audit.id).sort()).toEqual([passed.id, blocked.id].sort());

    const overview = await read(
      '/overview',
      z.object({ gateStatsAvailable: z.boolean(), gateDecisionCount: z.number() }),
    );
    expect(overview).toEqual({ gateStatsAvailable: true, gateDecisionCount: 2 });
    await browser.goto('/gates');
    await browser.getByRole('tab', { name: '判定记录' }).click();
    for (const [task, label] of [
      [evaluationId, '通过'],
      [degraded, '阻断'],
    ]) {
      const auditRow = browser.getByRole('row').filter({
        has: browser.locator(`a[href="/evaluations/${task}"]`),
      });
      await expect(auditRow.getByText(label, { exact: true })).toBeVisible();
    }

    const isolated = await post('/api/v1/projects', {
      name: `隔离验收-${randomUUID()}`,
      description: '空项目越界读取检查',
    });
    expect(isolated.ok()).toBeTruthy();
    const other = c.projectSchema.parse(await isolated.json());
    evidence.isolationProject = other.id;
    for (const resource of [
      `/datasets/${suite.datasetId}/versions/${suite.datasetVersionId}/samples`,
      `/evaluations/${evaluationId}/report/samples/export`,
      `/gate-results/${passed.id}`,
    ]) {
      const foreign = await browser.request.get(`/api/v1/projects/${other.id}${resource}`);
      expect([403, 404], resource).toContain(foreign.status());
    }

    const cases = `/evaluations/${degraded}/badcases`;
    const failure = (await read(cases, c.page(c.badcaseSchema))).items.find(
      (row) => row.score === 0,
    );
    expect(failure).toBeDefined();
    const sampleId = failure!.sampleId;
    expect(blocked.badcaseSampleIds).toContain(sampleId);
    const transfer = { sampleIds: [sampleId], datasetId: suite.datasetId };
    const feedbackPath = `/evaluations/${degraded}/feedback`;
    const feedbackKey = randomUUID();
    const draft = await create(feedbackPath, transfer, c.versionSchema, feedbackKey);
    evidence.feedbackVersion = draft.id;
    expect(draft.importTaskId).toBeTruthy();
    evidence.importTask = draft.importTaskId!;
    expect((await create(feedbackPath, transfer, c.versionSchema, feedbackKey)).id).toBe(draft.id);
    const progress = async () =>
      (await read(cases, c.page(c.badcaseSchema))).items.find((row) => row.sampleId === sampleId)
        ?.feedback;
    await expect.poll(progress, { timeout: 120_000, intervals: [1000, 3000] }).toMatchObject({
      importStatus: 'SUCCEEDED',
      versionStatus: 'DRAFT',
      versionId: draft.id,
    });
    const versionPath = `/datasets/${suite.datasetId}/versions/${draft.id}`;
    expect((await post(root + versionPath + '/publish', {})).status()).toBe(409);
    await browser.goto(`/datasets/${suite.datasetId}`);
    await reviewAndPublish(browser, draft.version);
    expect(await read(versionPath, c.versionSchema)).toMatchObject({
      status: 'PUBLISHED',
      sampleCount: 1,
      splits: { TRAIN: 0 },
    });
    const newSuite = await create(
      '/suites',
      {
        name: '难例复评',
        datasetId: suite.datasetId,
        datasetVersionId: draft.id,
        evaluatorIds: suite.evaluatorIds,
        config: {},
      },
      c.suiteSchema,
    );
    evidence.retestSuite = newSuite.id;
    const baseline = await run(newSuite.id, badSut.id, badSha);
    const candidate = await run(newSuite.id, sutId, goodSha);
    evidence.retestBaseline = baseline;
    evidence.retestCandidate = candidate;
    const diff = await read(
      `/evaluations/${candidate}/comparison?baselineTaskId=${baseline}&metric=${metric}`,
      c.comparisonSchema,
    );
    expect(diff).toMatchObject({
      improved: 1,
      unscored: 0,
      items: [{ sampleId, baselineScore: 0, candidateScore: 1 }],
    });
    expect((await progress())?.retests).toEqual(
      expect.arrayContaining([
        { taskId: baseline, suiteId: newSuite.id, sutId: badSut.id, score: 0 },
        { taskId: candidate, suiteId: newSuite.id, sutId, score: 1 },
      ]),
    );
    await browser.goto(`/evaluations/${degraded}?tab=badcases`);
    const restored = browser
      .getByRole('row')
      .filter({ has: browser.getByText(sampleId, { exact: true }) });
    await expect(restored.getByText('已复评', { exact: true })).toBeVisible();
    for (const task of [baseline, candidate]) {
      await expect(restored.locator(`a[href="/evaluations/${task}?tab=report"]`)).toBeVisible();
    }
  } finally {
    // 仅附上验收对象标识，避免把会话、输入正文或模型地址带入 CI 摘要。
    const directory = process.env.HUB_E2E_EVIDENCE_DIR;
    if (directory) {
      await writeFile(join(directory, 'release-evidence.json'), JSON.stringify(evidence, null, 2), {
        flag: 'wx',
      });
    }
    await test.info().attach('release-evidence', {
      body: JSON.stringify(evidence),
      contentType: 'application/json',
    });
  }
}
