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
let datasetName = '';
let versionName = '';
let pipelineName = '';
let sutName = '';
let suiteName = '';
let evaluationName = '';

test.describe.configure({ mode: 'serial' });

async function login(page: Page) {
  const loginButton = page.getByRole('banner').getByRole('button', { name: '登录', exact: true });
  const connected = page.getByText('已连接控制面', { exact: true });
  await expect(loginButton.or(connected)).toBeVisible();
  if (await loginButton.isVisible()) {
    await loginButton.click();
    const dialog = page.getByRole('dialog', { name: '登录数据·评测中心' });
    await dialog.getByLabel('账号').fill(process.env.E2E_USERNAME!);
    await dialog.getByLabel('密码').fill(process.env.E2E_PASSWORD!);
    await dialog.getByRole('button', { name: /^登\s*录$/ }).click();
    await expect(dialog).toBeHidden();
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

async function selectByLabel(page: Page, label: string, option: string | RegExp) {
  const picker = page.getByRole('combobox', { name: new RegExp(`${label}$`) });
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
  await page.getByRole('button', { name: /^创\s*建$/ }).click();
  await expect(page.getByText('创建成功')).toBeVisible();
  await expectSelectedProject(page);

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
  await page.getByRole('button', { name: '注册数据集' }).click();
  await page.getByLabel('名称').fill(datasetName);
  await page.getByRole('button', { name: /^创\s*建$/ }).click();
  await page.getByRole('link', { name: datasetName }).click();
  await page.getByRole('button', { name: '导入新版本' }).click();
  await page.locator('input[type="file"]').setInputFiles(fixture);
  await page.getByLabel('版本名称').fill(versionName);
  await page.getByRole('button', { name: '开始导入' }).click();
  const versionCell = page
    .getByRole('cell')
    .filter({ has: page.getByText(versionName, { exact: true }) });
  const row = page.locator('.ant-table-tbody .ant-table-row').filter({ has: versionCell });
  await expect(row).toBeVisible({ timeout: 120_000 });
  await row.getByRole('button', { name: '防泄漏扫描' }).click({ timeout: 120_000 });
  const scan = page.getByRole('dialog', { name: '自动防泄漏扫描' });
  await scan.getByRole('button', { name: '开始扫描' }).click();
  await expect(scan.getByText('通过', { exact: true })).toBeVisible({ timeout: 120_000 });
  await expect(scan.getByText('SUCCEEDED', { exact: true })).toBeVisible({ timeout: 120_000 });
  await scan.getByRole('button', { name: 'Close' }).click();
  await expect(scan).toBeHidden();

  await expect(row.getByRole('button', { name: '人工复核' })).toBeEnabled({
    timeout: 120_000,
  });
  await row.getByRole('button', { name: '人工复核' }).click();
  await selectByLabel(page, '隐私复核', '通过');
  await page.getByRole('checkbox', { name: /不含 PII 敏感字段/ }).check();
  await selectByLabel(page, '防泄漏复核', '通过');
  await page
    .getByLabel('复核依据')
    .fill('E2E 自动化：已核对真实导入数据不含敏感字段且防泄漏通过。');
  await page.getByRole('button', { name: '记录审核' }).click();
  const publish = row.getByRole('button', { name: /^发\s*布$/ });
  await expect(publish).toBeEnabled();
  await publish.click();
  await page.getByRole('button', { name: '发布版本' }).click();
  await expect(row.getByText('已发布', { exact: true })).toBeVisible();
});

test('编排清洗流水线并运行到终态', async ({ page }) => {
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
  await page.getByRole('button', { name: '发起执行' }).click();
  await expect(page.getByText('发起执行成功')).toBeVisible();
  await expect(page.getByText('已完成').first()).toBeVisible({ timeout: 180_000 });
});

test('登记 SUT 与评测套件并发起评测', async ({ page }) => {
  test.skip(!versionName, '请先运行数据集导入与发布用例。');
  await page.goto('/suts');
  await selectProject(page);
  sutName = `E2E SUT ${Date.now()}`;
  await page.getByRole('button', { name: '注册被测对象' }).click();
  await page.getByLabel('名称').fill(sutName);
  await page.getByLabel('服务版本').fill('1.0.0');
  await selectByLabel(page, '协议适配器', /http-rest/);
  await page.getByLabel('服务地址').fill(process.env.E2E_SUT_ENDPOINT!);
  await page.getByLabel('参数配置').fill('{}');
  await page.getByRole('button', { name: /^创\s*建$/ }).click();
  await expect(page.getByText('创建成功')).toBeVisible();

  await page.goto('/suites');
  suiteName = `E2E 套件 ${Date.now()}`;
  await page.getByRole('button', { name: '创建评测套件' }).click();
  await page.getByLabel('套件名称').fill(suiteName);
  await selectByLabel(page, '数据集', datasetName);
  await selectByLabel(page, '已发布的评测数据版本', new RegExp(versionName));
  await selectByLabel(page, '评判器', /exact-match/);
  await page.getByLabel('评判器参数与裁判配置').fill('{}');
  await page.getByRole('button', { name: /^创\s*建$/ }).click();
  await expect(page.getByText('创建成功')).toBeVisible();

  await page.goto('/evaluations');
  evaluationName = `E2E 评测 ${Date.now()}`;
  await page.getByRole('button', { name: '发起评测' }).click();
  await page.getByLabel('任务名称').fill(evaluationName);
  await selectByLabel(page, '评测套件', suiteName);
  await selectByLabel(page, '被测对象版本', new RegExp(sutName));
  await page.getByRole('combobox', { name: '被测对象版本' }).press('Escape');
  await page
    .getByRole('dialog', { name: '发起评测任务' })
    .getByRole('button', { name: '发起评测', exact: true })
    .click();
  await expect(page.getByText(evaluationName)).toBeVisible();
  await expect(page.getByText('已完成').first()).toBeVisible({ timeout: 300_000 });
});

test('查看报告、数据集 Diff 与门禁审计', async ({ page }) => {
  test.skip(!evaluationName, '请先运行评测发起用例。');
  await page.goto('/reports');
  await selectProject(page);
  await expect(page.getByRole('link', { name: evaluationName })).toBeVisible();
  await page.getByRole('link', { name: evaluationName }).click();
  await expect(page.getByText('多模型能力雷达')).toBeVisible();
  await expect(page.getByRole('tab', { name: '难例与回流' })).toBeVisible();

  await page.goto('/datasets');
  await page.getByRole('link', { name: datasetName }).click();
  await page.getByRole('tab', { name: '版本差异' }).click();
  await expect(page.getByText('版本差异')).toBeVisible();

  await page.goto('/gates');
  await page.getByRole('tab', { name: 'CI 接入' }).click();
  await expect(page.getByText('CI Webhook 绑定由部署侧配置')).toBeVisible();
  await page.getByRole('tab', { name: '判定记录' }).click();
  await expect(page.getByText('判定记录')).toBeVisible();
});
