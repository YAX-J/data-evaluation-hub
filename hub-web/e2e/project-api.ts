import { randomUUID } from 'node:crypto';
import { expect, type Page } from '@playwright/test';
import { z } from 'zod';
import * as c from '../src/services/contracts';

/** 与页面共用当前登录会话，普通写入、上传和重试使用相同的 CSRF 约定。 */
export async function writeHeaders(browser: Page, key: string = randomUUID()) {
  const cookie = (await browser.context().cookies(browser.url())).find(
    (item) => item.name === 'XSRF-TOKEN',
  );
  expect(cookie).toBeDefined();
  return { 'X-XSRF-TOKEN': decodeURIComponent(cookie!.value), 'Idempotency-Key': key };
}

export function projectApi(browser: Page, projectId: string) {
  const root = `/api/v1/projects/${projectId}`;
  const post = async (path: string, data: unknown, key?: string) =>
    browser.request.post(path, { headers: await writeHeaders(browser, key), data });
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
  async function run(
    suiteId: string,
    sutId: string,
    commitSha?: string,
    samplingRate = 1,
    name = `验收-${randomUUID()}`,
  ) {
    const task = await create(
      '/evaluations',
      {
        suiteId,
        sutIds: [sutId],
        name,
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
  return { root, post, read, create, run };
}
