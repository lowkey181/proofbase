import { expect, test } from '@playwright/test';
import { loginAsAlice, openKb } from './helpers';

/**
 * Critical path 3 (spec section 9): start an evaluation run and read the comparison report with numerators,
 * denominators and false positives, then export it. Exercises F-EVAL-03/04/07.
 */
test('发起评测到带分母的对比报告（运行 → 报告 → 导出）', async ({ page }) => {
  await loginAsAlice(page);
  await openKb(page, '制度与手册知识库');
  await page.getByRole('link', { name: '评测中心' }).click();

  await page.getByTestId('open-eval-run').click();
  await page.locator('.ant-modal-footer .ant-btn-primary').click();

  // 轮询拿到运行结果后自动加载报告。
  await expect(page.getByText('回归对比矩阵（改前 / 改后）与误报口径')).toBeVisible({ timeout: 20_000 });
  await expect(page.getByText('改前对').first()).toBeVisible();
  await expect(page.getByText('改后错（回归）').first()).toBeVisible();
  await expect(page.getByText('误报条数').first()).toBeVisible();
  await expect(page.getByText('1 / 2 = 0.5000')).toBeVisible();
  await expect(page.getByText('评测闸门通过').first()).toBeVisible();

  // CSV 导出包含带分子/分母的指标和失败明细。
  const [download] = await Promise.all([page.waitForEvent('download'), page.getByTestId('export-csv').click()]);
  expect(download.suggestedFilename()).toMatch(/eval-report-.*\.csv/);
  const stream = await download.createReadStream();
  const chunks: Buffer[] = [];
  for await (const chunk of stream) chunks.push(Buffer.from(chunk));
  const csv = Buffer.concat(chunks).toString('utf-8');
  expect(csv).toContain('指标,分子,分母,数值,基线数值');
  expect(csv).toContain('Recall@K');
  expect(csv).toContain('误报条数');
});
