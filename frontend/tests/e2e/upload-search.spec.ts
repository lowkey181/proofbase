import { fileURLToPath } from 'node:url';
import { expect, test } from '@playwright/test';
import { confirmDialog, loginAsAlice, openKb } from './helpers';

/**
 * Critical path 1 (spec section 9): upload a document → build → publish → retrieval debugger hit.
 * Exercises F-DOC-02/03, F-BLD-01/02, F-DEP-01, F-SRC-02/03/06.
 */
test('上传文档到检索命中（上传 → 构建 → 发布 → 检索调试台）', async ({ page }) => {
  await loginAsAlice(page);

  const kbName = `E2E 空间 ${Date.now()}`;
  await page.getByTestId('create-kb-button').click();
  await page.getByTestId('create-kb-name').fill(kbName);
  await page.locator('.ant-modal-footer .ant-btn-primary').click();
  await expect(page.getByTestId(`kb-card-${kbName}`)).toBeVisible();

  await openKb(page, kbName);
  await page.getByTestId('open-upload').click();
  await page.locator('input[type=file]').setInputFiles(fileURLToPath(new URL('./fixtures/policy.md', import.meta.url)));
  await expect(page.getByText(/成功 · 已就绪/)).toBeVisible();
  const uploadModal = page.locator('.ant-modal-wrap').filter({ hasText: '上传文档' });
  await uploadModal.getByRole('button', { name: /关\s*闭/ }).click();
  await expect(uploadModal).toBeHidden();
  await expect(page.getByText('policy').first()).toBeVisible();

  // 构建：每 2 秒轮询一次六个阶段，直到 SUCCEEDED。
  await page.getByRole('link', { name: '构建与快照' }).click();
  await page.getByTestId('start-build-button').click();
  await confirmDialog(page);
  await expect(page.getByText(/构建完成，快照已通过评测闸门/)).toBeVisible({ timeout: 25_000 });

  // 发布新快照。
  await page.getByRole('link', { name: '发布管理' }).click();
  await page.getByTestId('open-publish').click();
  await page.getByTestId('publish-snapshot-select').click();
  await page.locator('.ant-select-item-option').first().click();
  await page.locator('.ant-modal-footer .ant-btn-primary').click();
  await confirmDialog(page);
  await expect(page.getByText(/发布成功/)).toBeVisible();
  await expect(page.getByText('当前生效版本').first()).toBeVisible();
  await expect(page.locator('.ant-descriptions').getByText('v1', { exact: true }).first()).toBeVisible();

  // 检索调试：三路召回候选、融合表和 trace 时间线。
  await page.getByRole('link', { name: '检索调试台' }).click();
  await page.getByTestId('search-input').fill('一线城市出差住宿费每晚限额是多少？');
  await page.getByTestId('search-input').press('Enter');
  await expect(page.getByTestId('path-card-bm25')).toBeVisible();
  await expect(page.getByTestId('path-card-dense')).toBeVisible();
  await expect(page.getByTestId('path-card-graph')).toBeVisible();
  await expect(page.getByText('600元').first()).toBeVisible();
  await expect(page.getByTestId('trace-timeline')).toBeVisible();
  await expect(page.getByTestId('trace-stage-fusion')).toBeVisible();
  await expect(page.getByTestId('trace-stage-rerank')).toBeVisible();
});
