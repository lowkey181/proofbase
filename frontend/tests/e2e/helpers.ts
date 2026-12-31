import { expect, type Page } from '@playwright/test';

/** Logs in with the demo alice account through POST /api/auth/login (password from KB_E2E_PASSWORD). */
export async function loginAsAlice(page: Page): Promise<void> {
  await page.goto('/login');
  await expect(page.getByText('演示账号：alice')).toBeVisible();
  await page.getByText('演示账号：alice').click();
  await page.getByTestId('login-password').fill(process.env.KB_E2E_PASSWORD ?? 'demo-password');
  await page.getByTestId('login-submit').click();
  await expect(page).toHaveURL(/\/kbs/);
  await expect(page.getByRole('heading', { name: '知识空间' })).toBeVisible();
}

/** Opens a knowledge base card from the list and returns its id from the URL. */
export async function openKb(page: Page, name: string): Promise<string> {
  await page.getByTestId(`kb-card-${name}`).click();
  await expect(page).toHaveURL(/\/kbs\/[^/]+\/documents/);
  const match = /\/kbs\/([^/]+)\//.exec(page.url());
  if (!match) throw new Error(`cannot parse kbId from ${page.url()}`);
  return match[1];
}

/** Clicks the primary button of the currently open Ant Design confirm dialog. */
export async function confirmDialog(page: Page): Promise<void> {
  await page.locator('.ant-modal-confirm-btns .ant-btn-primary').click();
}
