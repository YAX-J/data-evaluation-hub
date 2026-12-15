import { expect, type Locator, type Page } from '@playwright/test';

export async function login(page: Page) {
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

/** 通过 combobox 的 ARIA 关联确定弹层，再定位虚拟列表实际渲染的选项。 */
export async function visibleOption(page: Page, picker: Locator, option: string | RegExp) {
  await expect(picker).toHaveAttribute('aria-expanded', 'true');
  const listId = await picker.getAttribute('aria-controls');
  expect(listId).toBeTruthy();
  return page
    .locator('.ant-select-dropdown')
    .filter({ has: page.locator(`[id="${listId}"]`) })
    .locator('.ant-select-item-option')
    .filter({ has: page.getByText(option, { exact: typeof option === 'string' }) });
}

export async function selectByLabel(
  page: Page,
  label: string,
  option: string | RegExp,
  scope?: Locator,
) {
  const picker = (scope ?? page).getByRole('combobox', { name: new RegExp(`${label}$`) });
  await expect(picker).toBeEnabled();
  await picker.press('ArrowDown');
  await (await visibleOption(page, picker, option)).click();
}

export async function reviewAndPublish(page: Page, versionName: string) {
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
