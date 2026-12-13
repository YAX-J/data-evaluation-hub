import { pipelineRunSchema, versionSchema } from '../src/services/contracts';
import { verifyRelease } from './release';
import { fileURLToPath } from 'node:url';
import { expect, test, type Locator, type Page } from '@playwright/test';

// 真实 E2E 需要升级到当前 HEAD 的服务、管理员账号、已部署的算子/适配器/评判器插件。
const requiredEnv = ['E2E_BASE_URL', 'E2E_USERNAME', 'E2E_PASSWORD', 'E2E_SUT_ENDPOINT'] as const;
const missingEnv = requiredEnv.filter((name) => !process.env[name]);
const skipReason = `缺少 E2E 环境变量：${requiredEnv
  .filter((name) => !process.env[name])
  .join('、')}。请启动当前 HEAD 的后端并配置管理员账号后重试；不要用伪造数据让用例假通过。`;

const fixture = fileURLToPath(new URL('./fixtures/eval-sample.jsonl', import.meta.url));

let projectName = '';
let projectId = '';
let datasetName = '';
let versionName = '';
let pipelineName = '';
let outputId = '';
let sutName = '';
let suiteName = '';
let evaluationName = '';
let evaluationId = '';
const releaseSha = process.env.E2E_SUT_SHA;

test.describe.configure({ mode: 'serial' });

async function login(page: Page) {
  const account = page.getByRole('textbox', { name: '账号' });
  const connected = page.getByText('已连接控制面', { exact: true });
  await expect(account.or(connected)).toBeVisible();
  // 未登录时整页是登录页（不再有弹窗），登录成功后才挂载工作台。
  if (await account.isVisible().catch(() => false)) {
    await account.fill(process.env.E2E_USERNAME!);
    await page.getByLabel('密码').fill(process.env.E2E_PASSWORD!);
    await page
      .getByRole('main', { name: '登录' })
      .getByRole('button', { name: /^登\s*录$/ })
      .click();
    await expect(account).toBeHidden();
  }
  await expect(connected).toBeVisible();
}

async function selectProject(page: Page) {
  const picker = page.getByRole('combobox', { name: '当前项目空间' });
  await picker.press('ArrowDown');
  await picker.fill(projectName);
  await (await visibleOption(page, picker, projectName)).click();
  await expectSelectedProject(page);
}

async function expectSelectedProject(page: Page) {
  await expect(
    page.getByRole('banner').locator('.ant-select-selection-item').filter({ hasText: projectName }),
  ).toBeVisible();
}

/** 通过 combobox 的 ARIA 关联确定弹层，再定位虚拟列表实际渲染的选项。 */
async function visibleOption(page: Page, picker: Locator, option: string | RegExp) {
  await expect(picker).toHaveAttribute('aria-expanded', 'true');
  const listId = await picker.getAttribute('aria-controls');
  expect(listId).toBeTruthy();
  return page
    .locator('.ant-select-dropdown')
    .filter({ has: page.locator(`[id="${listId}"]`) })
    .locator('.ant-select-item-option')
    .filter({ has: page.getByText(option, { exact: typeof option === 'string' }) });
}

async function selectByLabel(page: Page, label: string, option: string | RegExp, scope?: Locator) {
  const picker = (scope ?? page).getByRole('combobox', { name: new RegExp(`${label}$`) });
  await expect(picker).toBeEnabled();
  await picker.press('ArrowDown');
  await (await visibleOption(page, picker, option)).click();
}

test.beforeEach(async ({ page }) => {
  test.skip(missingEnv.length > 0, skipReason);
  await page.goto('/');
  await login(page);
});

test('登录、创建独立项目并登记运行插件', async ({ page }) => {
  projectName = `E2E 项目 ${Date.now()}`;
  await page.getByRole('combobox', { name: '当前项目空间' }).press('ArrowDown');
  await page.getByRole('button', { name: /新建项目空间/ }).click();
  await page.getByLabel('名称').fill(projectName);
  const created = page.waitForResponse(
    (response) =>
      new URL(response.url()).pathname === '/api/v1/projects' &&
      response.request().method() === 'POST' &&
      response.ok(),
  );
  await page.getByRole('button', { name: /^创\s*建$/ }).click();
  projectId = (await (await created).json()).id;
  await expect(page.getByText('创建成功')).toBeVisible();
  await expectSelectedProject(page);

  // 新建项目的管理员应能读取监控。未知积压不能当成真实的零积压。
  const monitor = page.getByRole('region', { name: '项目监控' });
  await expect(monitor.getByText('待投递样本')).toBeVisible();
  await expect(monitor.getByText('待投递样本').locator('..').locator('dd')).toHaveText('0');

  // 插件登记按项目隔离，新建项目需从真实目录登记本次用例使用的固定算子、适配器和指标。
  await page.goto('/plugins');
  await selectProject(page);
  await page.getByRole('button', { name: '登记插件' }).click();
  const directory = page.getByRole('dialog', { name: '登记执行服务插件' });
  for (const name of ['内容精确去重', 'http-rest', 'exact-match']) {
    const entry = directory.locator('.panel').filter({
      has: page.getByText(name, { exact: true }),
    });
    const register = entry.getByRole('button', { name: '登记到当前项目' });
    await register.click();
    await expect(register).toBeDisabled();
    await expect(page.getByText('项目插件已登记').last()).toBeVisible();
  }
});

test('导入、审核并发布数据集版本', async ({ page }) => {
  test.skip(!projectName, '请先运行项目创建用例。');
  await page.goto('/datasets');
  await selectProject(page);
  datasetName = `E2E 数据集 ${Date.now()}`;
  versionName = `v-${Date.now()}`;
  await page.locator('.page-actions').getByRole('button', { name: '注册数据集' }).click();
  const register = page.getByRole('dialog', { name: '注册数据集' });
  await register.getByLabel('名称', { exact: true }).fill(datasetName);
  await register.getByRole('button', { name: /^创\s*建$/ }).click();
  await page.getByRole('link', { name: datasetName }).click();
  await page.getByRole('button', { name: '导入新版本' }).click();
  await page.locator('input[type="file"]').setInputFiles(fixture);
  await page.getByLabel('版本名称').fill(versionName);
  await page.getByRole('button', { name: '开始导入' }).click();
  await reviewAndPublish(page, versionName);
});

async function reviewAndPublish(page: Page, versionName: string) {
  const versionCell = page
    .getByRole('cell')
    .filter({ has: page.getByText(versionName, { exact: true }) });
  const row = page.locator('.ant-table-tbody .ant-table-row').filter({ has: versionCell });
  await expect(row).toBeVisible({ timeout: 120_000 });
  await row.getByRole('button', { name: '发布向导' }).click({ timeout: 120_000 });
  const wizard = page.getByRole('dialog', { name: '发布版本向导' });
  const next = wizard.getByRole('button', { name: '下一步' });
  const scan = wizard.getByRole('button', { name: /开始防泄漏扫描|重新发起扫描/ });
  await expect(scan.or(wizard.getByText('样本量', { exact: true }))).toBeVisible();
  if (!(await scan.isVisible())) {
    await expect(next).toBeEnabled({ timeout: 120_000 });
    await next.click();
  }
  await scan.click();
  await expect(next).toBeEnabled({ timeout: 120_000 });
  await next.click();
  await selectByLabel(page, '隐私复核', '通过', wizard);
  await wizard.getByRole('radio', { name: '人工确认无敏感字段' }).check();
  await wizard.getByRole('checkbox', { name: /不含 PII 敏感字段/ }).check();
  await selectByLabel(page, '防泄漏复核', '通过', wizard);
  await wizard
    .getByLabel('复核依据')
    .fill('E2E 自动化：已核对真实导入数据不含敏感字段且防泄漏通过。');
  await next.click();
  await wizard.getByRole('button', { name: '发布版本' }).click();
  await expect(row.getByText('已发布', { exact: true })).toBeVisible();
}

test('编排清洗流水线，核对产出血缘并审核发布', async ({ page }) => {
  test.skip(!versionName, '请先运行数据集导入与发布用例。');
  await page.goto('/pipelines/new');
  await selectProject(page);
  pipelineName = `E2E 流水线 ${Date.now()}`;
  await page.getByLabel('流水线名称').fill(pipelineName);
  await page.getByLabel('流水线描述').fill('E2E 自动化编排的真实清洗流水线');
  await page.getByRole('button', { name: '添加算子' }).click();
  await selectByLabel(page, '算子插件', /内容精确去重/);
  await page.getByLabel('节点名称').fill('清洗');
  await page.getByText('高级 JSON').click();
  await page.getByLabel('JSON 配置').fill('{}');
  await page.getByRole('button', { name: '添加节点' }).click();
  await page.getByRole('button', { name: '保存流水线' }).click();
  await expect(page.getByText('流水线已保存')).toBeVisible();
  await page.getByRole('button', { name: /^运\s*行$/ }).click();
  await selectByLabel(page, '输入数据集', datasetName);
  await selectByLabel(page, '输入版本', new RegExp(versionName));
  await page.getByLabel('新版本存储预算（MiB）').fill('100');
  const submitted = page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      new URL(response.url()).pathname.startsWith(`/api/v1/projects/${projectId}/pipelines/`) &&
      new URL(response.url()).pathname.endsWith('/runs'),
  );
  await page.getByRole('button', { name: '发起执行' }).click();
  await expect(page.getByText('发起执行成功')).toBeVisible();
  const response = await submitted;
  expect(response.ok()).toBeTruthy();
  const run = pipelineRunSchema.parse(await response.json());
  const row = page.getByRole('row').filter({ has: page.getByText(run.id, { exact: true }) });
  await expect(row.getByText('已完成', { exact: true })).toBeVisible({ timeout: 180_000 });
  const link = row.getByRole('link');
  await expect(link).toBeVisible();
  outputId = (await link.innerText()).trim();
  const versions = `/api/v1/projects/${projectId}/datasets/${run.datasetId}/versions`;
  const readVersion = async (id: string) => {
    const result = await page.request.get(`${versions}/${id}`);
    expect(result.ok()).toBeTruthy();
    return versionSchema.parse(await result.json());
  };
  const output = await readVersion(outputId);
  expect(output).toMatchObject({
    status: 'DRAFT',
    importComplete: true,
    sampleCount: 2,
    splits: { EVAL: 2, TRAIN: 0 },
  });
  expect(output.parentVersionIds).toHaveLength(1);
  expect(await readVersion(output.parentVersionIds[0])).toMatchObject({
    version: versionName,
    status: 'PUBLISHED',
  });
  await link.click();
  await reviewAndPublish(page, output.version);
  expect((await readVersion(outputId)).status).toBe('PUBLISHED');
  versionName = output.version;
});

test('登记 SUT 与评测套件并发起评测', async ({ page }) => {
  test.skip(!outputId, '请先运行流水线产物发布用例。');
  await page.goto('/suts');
  await selectProject(page);
  sutName = `E2E SUT ${Date.now()}`;
  await page.locator('.page-actions').getByRole('button', { name: '注册被测对象' }).click();
  await page
    .getByRole('dialog', { name: '注册被测对象' })
    .getByLabel('名称', { exact: true })
    .fill(sutName);
  await page.getByLabel('服务版本').fill(releaseSha ?? '1.0.0');
  await selectByLabel(page, '协议适配器', /http-rest/);
  await page.getByLabel('服务地址').fill(process.env.E2E_SUT_ENDPOINT!);
  await page.getByRole('button', { name: /^创\s*建$/ }).click();
  await expect(page.getByText('创建成功')).toBeVisible();

  await page.goto('/suites');
  suiteName = `E2E 套件 ${Date.now()}`;
  await page.locator('.page-actions').getByRole('button', { name: '创建评测套件' }).click();
  await page.getByLabel('套件名称').fill(suiteName);
  await selectByLabel(page, '数据集', datasetName);
  await selectByLabel(page, '已发布的评测数据版本', new RegExp(versionName));
  await selectByLabel(page, '评判器', /exact-match/);
  await page.getByRole('button', { name: /^创\s*建$/ }).click();
  await expect(page.getByText('创建成功')).toBeVisible();

  await page.goto('/evaluations');
  evaluationName = `E2E 评测 ${Date.now()}`;
  await page.locator('.page-actions').getByRole('button', { name: '发起评测' }).click();
  const wizard = page.getByRole('dialog', { name: '发起评测任务' });
  const next = wizard.getByRole('button', { name: '下一步' });
  await wizard.getByLabel('任务名称').fill(evaluationName);
  await selectByLabel(page, '评测套件', suiteName, wizard);
  await next.click();
  await selectByLabel(page, '被测对象版本（可多选）', new RegExp(sutName), wizard);
  await wizard.getByRole('combobox', { name: /被测对象版本/ }).press('Escape');
  await next.click();
  await wizard.getByLabel('每个被测版本的 Token 预算').fill('1000');
  if (releaseSha) {
    await wizard.getByLabel(/发布提交 SHA/).fill(releaseSha);
  }
  await next.click();
  await wizard.getByRole('button', { name: '发起评测', exact: true }).click();
  await expect(page.getByRole('heading', { name: evaluationName })).toBeVisible();
  evaluationId = new URL(page.url()).pathname.split('/').at(-1)!;
  await expect(page.getByRole('tab', { name: '评测报告' })).toBeVisible({ timeout: 300_000 });
});

test('查看报告、数据集 Diff 与门禁审计', async ({ page }) => {
  test.skip(!evaluationName, '请先运行评测发起用例。');
  await page.goto('/reports');
  await selectProject(page);
  await expect(page.getByRole('link', { name: evaluationName })).toBeVisible();
  await page.getByRole('link', { name: evaluationName }).click();
  await expect(page.getByRole('heading', { name: '多维评测结果' })).toBeVisible();
  await expect(page.getByRole('tab', { name: '难例与回流' })).toBeVisible();
  const exportLink = page.getByRole('link', { name: '下载逐样本 JSONL' });
  await expect(exportLink).toBeVisible();
  const file = await page.request.get(
    new URL((await exportLink.getAttribute('href'))!, page.url()).href,
  );
  expect(file.ok()).toBeTruthy();
  expect(
    (await file.text())
      .trim()
      .split('\n')
      .map((line) => JSON.parse(line).sampleId)
      .sort(),
  ).toEqual(['e2e-1', 'e2e-2']);

  await page.goto('/datasets');
  await page.getByRole('link', { name: datasetName }).click();
  await page.getByRole('tab', { name: '版本差异' }).click();
  await expect(page.getByText('版本差异')).toBeVisible();

  await page.goto('/gates');
  await page.getByRole('tab', { name: 'CI 接入' }).click();
  await expect(page.getByText('CI Webhook 绑定由部署侧配置')).toBeVisible();
  await page.getByRole('tab', { name: '判定记录' }).click();
  await expect(page.getByText('判定记录')).toBeVisible();
  const overview = await page.request.get(
    new URL(`/api/v1/projects/${projectId}/overview`, page.url()).href,
  );
  expect(overview.ok()).toBeTruthy();
  expect(await overview.json()).toMatchObject({ gateStatsAvailable: true });
});

test('发布演练覆盖放行、退化阻断、证据不足、跨项目隔离和难例复评', async ({ page }) => {
  const endpoint = process.env.E2E_REGRESSED_SUT_ENDPOINT;
  const sha = process.env.E2E_REGRESSED_SUT_SHA;
  test.skip(!releaseSha || !endpoint || !sha, '需要两个已部署的真实 SUT 版本及各自的完整提交 SHA');
  test.setTimeout(1_200_000);
  await selectProject(page);
  await verifyRelease(
    page,
    projectId,
    evaluationId,
    outputId,
    releaseSha!,
    endpoint!,
    sha!,
    reviewAndPublish,
  );
});
