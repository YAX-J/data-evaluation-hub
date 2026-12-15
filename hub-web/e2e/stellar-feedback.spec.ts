import { randomUUID } from 'node:crypto';
import { writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { expect, test, type Page } from '@playwright/test';
import * as c from '../src/services/contracts';
import { citationMetric, structureMetric } from '../src/lib/answerEvidence';
import {
  citationId,
  developmentSamples,
  refusalId,
  startStellarFixture,
} from './fixtures/stellar-qa';
import { projectApi, writeHeaders } from './project-api';
import { login, reviewAndPublish, selectByLabel } from './workspace';

// 独立开关防止普通 E2E 误建项目。真实会话和请求头不进入 trace。
const port = Number(process.env.E2E_STELLAR_PORT);
test.skip(!process.env.E2E_STELLAR_PORT, '设置 E2E_STELLAR_PORT 后启用星笺受控回流演练');
test.use({ trace: 'off', video: 'off', screenshot: 'off' });

type Api = ReturnType<typeof projectApi>;

/** 受控演练只登记当前引擎实际提供的适配器和两项指标。 */
async function register({ read, create }: Api, origin: string) {
  const catalog = await read('/plugin-catalog', c.pluginCatalogSchema);
  for (const pluginId of ['http-rest', structureMetric, citationMetric]) {
    const matches = catalog.filter(
      (p) => p.executionService === 'EVAL_ENGINE' && p.descriptor.pluginId === pluginId,
    );
    expect(matches, pluginId).toHaveLength(1);
    const { executionService, descriptor, fingerprint } = matches[0];
    await create(
      '/plugins',
      {
        executionService,
        pluginId,
        kind: descriptor.kind,
        version: descriptor.version,
        fingerprint,
      },
      c.pluginSchema,
    );
  }
  const bind = async (version: string) =>
    create(
      '/suts',
      {
        name: '星笺受控演练',
        version,
        adapterId: 'http-rest',
        endpoint: origin + '/' + version + '/ai/qa',
        config: {
          requestTemplate: { question: '$.prompt', topK: '$.topK' },
          responsePath: '$.data',
        },
      },
      c.sutSchema,
    );
  const stable = await bind('stable');
  const regressed = await bind('regressed');
  expect(regressed.id).not.toBe(stable.id);
  return { stable: stable.id, regressed: regressed.id };
}

/** 仅上传随测的两道虚构题，不接受外部数据版本、留出集或已有任务。 */
async function prepare(page: Page, api: Api) {
  const dataset = await api.create(
    '/datasets',
    { name: '星笺独立开发回归集', description: '受控引用错号与拒答对照', modality: 'TEXT' },
    c.datasetSchema,
  );
  const path = '/datasets/' + dataset.id;
  const result = await page.request.post(api.root + path + '/imports', {
    headers: await writeHeaders(page),
    multipart: {
      version: 's6-dev',
      split: 'EVAL',
      file: {
        name: 'stellar-dev.jsonl',
        mimeType: 'application/x-ndjson',
        buffer: Buffer.from(
          developmentSamples.map((item) => JSON.stringify(item)).join('\n') + '\n',
        ),
      },
    },
  });
  expect(result.ok()).toBeTruthy();
  const task = c.taskRunSchema.parse(await result.json());
  await expect
    .poll(async () => (await api.read(path + '/imports/' + task.id, c.taskRunSchema)).status, {
      timeout: 120000,
    })
    .toBe('SUCCEEDED');
  const versions = await api.read(path + '/versions', c.page(c.versionSchema));
  expect(versions.total).toBe(1);
  const source = versions.items[0];
  expect(source).toMatchObject({
    status: 'DRAFT',
    importComplete: true,
    sampleCount: 2,
    splits: { TRAIN: 0, EVAL: 2, GOLD: 0 },
  });
  await page.goto(path);
  await reviewAndPublish(page, source.version);
  const published = await api.read(path + '/versions/' + source.id, c.versionSchema);
  expect(published.status).toBe('PUBLISHED');
  expect(published.contentHash).toBeTruthy();
  return { dataset, source: published };
}

/** 从实际退化行核对证据，再在难例页选中该题并取得浏览器实际使用的幂等键。 */
async function transfer(
  page: Page,
  api: Api,
  task: string,
  baselineName: string,
  datasetName: string,
) {
  await page.goto('/evaluations/' + task);
  await page.getByRole('tab', { name: '基线对比' }).click();
  await page.locator('.comparison-select .ant-select').click();
  await page.getByText(baselineName, { exact: true }).last().click();
  await page
    .getByRole('combobox', { name: '比较指标' })
    .locator('xpath=ancestor::div[contains(@class,"ant-select-selector")]')
    .click();
  await page
    .locator('.ant-select-dropdown:visible')
    .getByText(citationMetric, { exact: true })
    .last()
    .click();
  await page.getByText('指标 ' + citationMetric, { exact: false }).waitFor();
  const row = page.getByRole('row').filter({ has: page.getByText(citationId, { exact: true }) });
  await row.getByRole('button', { name: '对比证据' }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog.getByText('正文引用 退化 1')).toBeVisible();
  await expect(dialog.getByText(/正文引用编号越界/)).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(dialog).toBeHidden();
  await page.getByRole('tab', { name: '难例与回流' }).click();
  await row.getByRole('checkbox').check();
  await page.getByRole('button', { name: /回流所选难例（1）/ }).click();
  const form = page.getByRole('dialog', { name: '将难例回流至数据集' });
  await selectByLabel(page, '目标数据集', datasetName, form);
  const path = '/evaluations/' + task + '/feedback';
  const pending = page.waitForResponse(
    (res) => new URL(res.url()).pathname === api.root + path && res.request().method() === 'POST',
  );
  await form.getByRole('button', { name: '创建回流版本' }).click();
  const response = await pending;
  expect(response.ok()).toBeTruthy();
  const key = await response.request().headerValue('Idempotency-Key');
  expect(key).toBeTruthy();
  const draft = c.versionSchema.parse(await response.json());
  expect(draft.status).toBe('DRAFT');
  expect(draft.importTaskId).toBeTruthy();
  return { draft, key: key!, path };
}

// 先验证草稿与父版本逐题一致，再进入审核，避免对未知内容作隐私确认。
async function publishFeedback(
  page: Page,
  api: Api,
  datasetId: string,
  sourceId: string,
  task: string,
  submission: Awaited<ReturnType<typeof transfer>>,
) {
  const { draft, key, path } = submission;
  const { root, create, read, post } = api;
  const body = { sampleIds: [citationId], datasetId };
  const replay = await create(path, body, c.versionSchema, key);
  expect(replay.id).toBe(draft.id);
  expect(replay.importTaskId).toBe(draft.importTaskId);
  expect((await post(root + path, body)).status()).toBe(409);
  const dataset = '/datasets/' + datasetId;
  const versions = dataset + '/versions';
  const version = versions + '/' + draft.id;
  const refs = async () =>
    (await read(dataset + '/refs', c.datasetRefSchema.array())).filter(
      (ref) => ref.name === 'hardcases' && ref.kind === 'BRANCH',
    );
  await expect
    .poll(async () => (await read(version, c.versionSchema)).importComplete, { timeout: 120000 })
    .toBe(true);
  expect(await read(version, c.versionSchema)).toMatchObject({
    status: 'DRAFT',
    sampleCount: 1,
    splits: { EVAL: 1, TRAIN: 0, GOLD: 0 },
    parentVersionIds: [sourceId],
  });
  expect((await read(versions, c.page(c.versionSchema))).total).toBe(2);
  const before = await read(versions + '/' + sourceId + '/samples', c.page(c.sampleSchema));
  const after = await read(version + '/samples', c.page(c.sampleSchema));
  expect(after.total).toBe(1);
  const original = before.items.find((sample) => sample.id === citationId);
  expect(original?.split).toBe('EVAL');
  expect(after.items[0]).toMatchObject({
    id: citationId,
    split: 'EVAL',
    tags: expect.arrayContaining(['eval-task:' + task, 'badcase:LOW_SCORE']),
  });
  expect(after.items[0].payload).toEqual(original!.payload);
  const graph = await read(dataset + '/lineage', c.lineageSchema);
  expect(graph.edges).toContainEqual(
    expect.objectContaining({
      source: sourceId,
      target: draft.id,
      runId: task,
      operation: 'feedback@1',
      errorTags: ['LOW_SCORE'],
    }),
  );
  expect(await refs()).toHaveLength(0);
  expect((await post(root + version + '/publish', {})).status()).toBe(409);
  await page.goto(dataset);
  await reviewAndPublish(page, draft.version);
  const published = await read(version, c.versionSchema);
  expect(published).toMatchObject({
    status: 'PUBLISHED',
    privacyStatus: 'PASSED',
    leakageStatus: 'PASSED',
    parentVersionIds: [sourceId],
    splits: { EVAL: 1, TRAIN: 0, GOLD: 0 },
  });
  expect(await refs()).toEqual([{ kind: 'BRANCH', name: 'hardcases', versionId: draft.id }]);
  expect((await create(path, body, c.versionSchema, key)).id).toBe(draft.id);
  expect((await read(versions, c.page(c.versionSchema))).total).toBe(2);
  return published;
}

test('星笺独立开发集受控演练：错号退化、难例回流、审核和双版本复测', async ({ page }) => {
  test.setTimeout(600000);
  for (const key of ['E2E_BASE_URL', 'E2E_USERNAME', 'E2E_PASSWORD'])
    expect(Boolean(process.env[key]), key).toBe(true);
  expect(Number.isInteger(port) && port >= 1024 && port <= 65535).toBe(true);
  const fixture = await startStellarFixture(port);
  const evidence: Record<string, unknown> = { mode: 'CONTROLLED', sampleId: citationId };
  try {
    await page.goto('/');
    await login(page);
    const created = await page.request.post('/api/v1/projects', {
      headers: await writeHeaders(page),
      data: {
        name: '星笺 S6 受控演练 ' + randomUUID().slice(0, 8),
        description: '独立构造题和两个受控端点，不代表业务质量变化',
      },
    });
    expect(created.ok()).toBeTruthy();
    const { id } = c.projectSchema.parse(await created.json());
    evidence.projectId = id;
    await page.evaluate((project) => localStorage.setItem('hub:project', project), id);
    const api = projectApi(page, id);
    const { create, read, run } = api;
    const { stable, regressed } = await register(api, fixture.origin);
    const { dataset, source } = await prepare(page, api);
    Object.assign(evidence, { stable, regressed, datasetId: dataset.id, sourceVersion: source.id });
    const suite = async (versionId: string, name: string) =>
      create(
        '/suites',
        {
          name,
          datasetId: dataset.id,
          datasetVersionId: versionId,
          evaluatorIds: [structureMetric, citationMetric],
          config: {
            benchmark: 'native',
            metrics: { [citationMetric]: { ignoreWhitespace: true, requireSourceVersion: true } },
          },
        },
        c.suiteSchema,
      );
    const initial = await suite(source.id, '星笺受控开发回归');
    const baselineName = '受控基线';
    const baseline = await run(initial.id, stable, undefined, 1, baselineName);
    const degraded = await run(initial.id, regressed, undefined, 1, '受控错号');
    Object.assign(evidence, { initialSuite: initial.id, baseline, degraded });
    // 归档只保留各题实际分数和任务归属，不包含回答、Cookie 或请求头。
    const compare = async (left: string, right: string, metric: string) => {
      const result = await read(
        '/evaluations/' +
          right +
          '/comparison?' +
          new URLSearchParams({ baselineTaskId: left, metric }),
        c.comparisonSchema,
      );
      expect(result.metric).toBe(metric);
      expect(result.items).toHaveLength(result.total);
      return {
        ...result,
        items: result.items.map(({ sampleId, baselineScore, candidateScore, delta }) => ({
          sampleId,
          baselineScore,
          candidateScore,
          delta,
        })),
      };
    };
    const matched = { unscored: 0, baselineOnly: 0, candidateOnly: 0 };
    const structure = await compare(baseline, degraded, structureMetric);
    expect(structure).toMatchObject({
      ...matched,
      total: 2,
      unchanged: 2,
    });
    expect(structure.items.map((item) => item.baselineScore)).toEqual([1, 1]);
    const diff = await compare(baseline, degraded, citationMetric);
    expect(diff).toMatchObject({
      ...matched,
      total: 2,
      regressed: 1,
      unchanged: 1,
      baselineSutId: stable,
      candidateSutId: regressed,
    });
    expect(diff.items).toEqual(
      expect.arrayContaining([
        { sampleId: citationId, baselineScore: 1, candidateScore: 0, delta: -1 },
        { sampleId: refusalId, baselineScore: 1, candidateScore: 1, delta: 0 },
      ]),
    );
    Object.assign(evidence, {
      sourceHash: source.contentHash,
      initialComparison: [structure, diff],
    });
    const cases = async () =>
      read('/evaluations/' + degraded + '/badcases', c.page(c.badcaseSchema));
    const badcases = await cases();
    expect(badcases.total).toBe(1);
    expect(badcases.items[0]).toMatchObject({
      sampleId: citationId,
      sutId: regressed,
      category: 'LOW_SCORE',
      score: 0,
    });
    expect(
      (
        await api.post(api.root + '/evaluations/' + degraded + '/feedback', {
          sampleIds: [refusalId],
          datasetId: dataset.id,
        })
      ).status(),
    ).toBe(422);
    const submission = await transfer(page, api, degraded, baselineName, dataset.name);
    Object.assign(evidence, {
      feedbackVersion: submission.draft.id,
      importTask: submission.draft.importTaskId,
    });
    const progress = async () => (await cases()).items[0].feedback;
    await expect.poll(progress, { timeout: 120000 }).toMatchObject({
      versionId: submission.draft.id,
      importStatus: 'SUCCEEDED',
      versionStatus: 'DRAFT',
      retests: [],
    });
    const published = await publishFeedback(page, api, dataset.id, source.id, degraded, submission);
    const retest = await suite(published.id, '星笺受控难例复测');
    expect(retest.id).not.toBe(initial.id);
    expect(retest.datasetVersionId).toBe(published.id);
    const bad = await run(retest.id, regressed, undefined, 1, '复测错号');
    const good = await run(retest.id, stable, undefined, 1, '复测正确编号');
    const verified = await compare(bad, good, citationMetric);
    expect(verified).toMatchObject({
      ...matched,
      total: 1,
      improved: 1,
      baselineSutId: regressed,
      candidateSutId: stable,
      items: [{ sampleId: citationId, baselineScore: 0, candidateScore: 1, delta: 1 }],
    });
    const retestStructure = await compare(bad, good, structureMetric);
    expect(retestStructure).toMatchObject({
      ...matched,
      total: 1,
      unchanged: 1,
      items: [{ sampleId: citationId, baselineScore: 1, candidateScore: 1, delta: 0 }],
    });
    const results = [
      { taskId: bad, suiteId: retest.id, sutId: regressed, score: 0 },
      { taskId: good, suiteId: retest.id, sutId: stable, score: 1 },
    ];
    await expect.poll(progress, { timeout: 60000 }).toMatchObject({
      versionId: published.id,
      versionStatus: 'PUBLISHED',
      retests: expect.arrayContaining(results),
    });
    const restored = (await cases()).items[0];
    expect(restored.score).toBe(0);
    expect(restored.feedback?.retests).toHaveLength(2);
    expect(
      (await read('/datasets/' + dataset.id + '/versions/' + source.id, c.versionSchema))
        .contentHash,
    ).toBe(source.contentHash);
    await page.goto('/evaluations/' + degraded + '?tab=badcases');
    const row = page.getByRole('row').filter({ has: page.getByText(citationId, { exact: true }) });
    await expect(row.getByText('已复评', { exact: true })).toBeVisible();
    await expect(row.getByRole('checkbox')).toBeDisabled();
    for (const result of results)
      await expect(
        row.locator('a[href="/evaluations/' + result.taskId + '?tab=report"]'),
      ).toBeVisible();
    expect([...fixture.calls].sort()).toEqual(
      ['stable', 'regressed']
        .flatMap((side) => [citationId, refusalId, citationId].map((q) => side + '/' + q))
        .sort(),
    );
    Object.assign(evidence, {
      retestSuite: retest.id,
      feedbackHash: published.contentHash,
      parentVersionIds: published.parentVersionIds,
      splits: published.splits,
      retests: restored.feedback?.retests,
      retestComparison: [retestStructure, verified],
      requests: fixture.calls.length,
      passed: true,
    });
  } finally {
    await fixture.close();
    const output = JSON.stringify(evidence, null, 2);
    await test.info().attach('stellar-feedback', { body: output, contentType: 'application/json' });
    const directory = process.env.HUB_E2E_EVIDENCE_DIR;
    if (directory)
      await writeFile(
        join(directory, 'stellar-feedback-' + test.info().testId + '-' + Date.now() + '.json'),
        output,
        { flag: 'wx' },
      );
  }
});
