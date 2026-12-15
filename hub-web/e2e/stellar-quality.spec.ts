import { readFile } from 'node:fs/promises';
import { join } from 'node:path';
import { expect, test } from '@playwright/test';
import { z } from 'zod';
import { login, selectByLabel } from './workspace';
import { answerQualitySchema, evalTaskSchema } from '../src/services/contracts';
import run from '../../scripts/stellar-dev/run-20261215.json' with { type: 'json' };

// 只读核对已完成的 S7 本机任务。显式提供当次重导目录才运行，不记录会话、题面或密钥。
const archive = process.env.E2E_STELLAR_S7_DIR;
test.skip(!archive, '需要 S7 的 comparison.json 所在目录和本机 Hub');
test.use({ trace: 'off', video: 'off', screenshot: 'off' });

const side = z.object({
  doneReason: z.enum(['stop', 'refused']),
  scores: z.record(z.string(), z.number()),
});
const comparison = z.object({
  pairs: z.array(
    z.object({
      group: z.string(),
      id: z.string(),
      category: z.string(),
      baseline: side,
      candidate: side,
    }),
  ),
  reviews: z.record(z.string(), z.record(z.string(), z.string())),
});

test('S7 真实开发任务的六份质量统计与原始评分、复核、样本范围一致', async ({ page }) => {
  const expected = comparison.parse(
    JSON.parse(await readFile(join(archive!, 'comparison.json'), 'utf8')),
  );
  await page.addInitScript((id) => localStorage.setItem('hub:project', id), run.projectId);
  await page.goto('/');
  await login(page);
  for (const group of ['strict', 'open', 'feedback'] as const) {
    const ids = run[group];
    const path = '/api/v1/projects/' + run.projectId + '/evaluations/';
    const response = await page.request.get(path + ids.baseline);
    expect(response.ok()).toBeTruthy();
    const baseline = evalTaskSchema.parse(await response.json());
    await page.goto(
      '/evaluations/' + ids.candidate + '?projectId=' + run.projectId + '&tab=quality',
    );
    const panel = page.locator('.quality-panel');
    await expect(panel.locator('.quality-metrics')).toBeVisible();
    await panel.locator('.quality-baseline .ant-select').click();
    await panel.locator('.quality-baseline input').fill(baseline.name);
    await page
      .locator('.ant-select-dropdown:visible')
      .getByText(baseline.name, { exact: true })
      .click();
    await expect(panel.getByText(/双侧明确复核/)).toBeVisible();
    const pending = page.waitForEvent('download');
    await panel.getByRole('button', { name: '导出质量报告' }).click();
    const file = await pending;
    const report = JSON.parse(await readFile(await file.path(), 'utf8'));
    const pairs = expected.pairs.filter((row) => row.group === group);
    expect(report.suiteId).toBe(ids.suiteId);
    expect(report.comparison).toMatchObject({
      paired: pairs.length,
      baselineOnly: 0,
      candidateOnly: 0,
    });
    for (const key of ['baseline', 'candidate'] as const) {
      const actual = report[key === 'candidate' ? 'current' : 'baseline'];
      expect(actual.taskId).toBe(ids[key]);
      expect(actual.sutId).toBe(run[key].sutId);
      const rows = z.array(answerQualitySchema.strict()).parse(actual.rows);
      expect(rows).toHaveLength(pairs.length);
      const reviews = expected.reviews[group + '-' + key] ?? {};
      expect(actual.summary.coverage).toMatchObject({
        numerator: Object.keys(reviews).length,
        denominator: rows.length,
      });
      for (const pair of pairs) {
        const row = rows.find((r) => r.sampleId === pair.id);
        expect(row?.category).toBe(pair.category);
        expect(row?.outcome).toBe(pair[key].doneReason === 'stop' ? 'ANSWERED' : 'REFUSED');
        expect(row?.verdict ?? null).toBe(reviews[pair.id] ?? null);
        expect(row?.passed).toEqual(
          Object.fromEntries(
            Object.entries(pair[key].scores).map(([id, score]) => [id, score === 1]),
          ),
        );
      }
    }
    if (group === 'strict') {
      expect(report.current.summary.falseRefusal).toMatchObject({ numerator: 1, denominator: 20 });
      expect(report.current.summary.refusalPrecision).toMatchObject({
        numerator: 13,
        denominator: 14,
      });
      await selectByLabel(page, '筛选错误与复核状态', '应拒未拒 (2)', panel);
      await expect(panel.getByText('逐题核对 · 2 题')).toBeVisible();
      await panel.getByRole('button', { name: '对比证据' }).first().click();
      await expect(
        page
          .getByRole('dialog')
          .getByText(/S7 Codex/)
          .first(),
      ).toBeVisible();
      await page.keyboard.press('Escape');
      await selectByLabel(page, '按题型分析', 'extract', panel);
      await expect(panel.getByText(/当前 15 题/)).toBeVisible();
    }
  }
});
