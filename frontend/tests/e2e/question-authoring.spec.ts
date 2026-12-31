import { expect, test } from '@playwright/test';
import { loginAsAlice, openKb } from './helpers';

/**
 * Evaluation authoring flow: query-driven chunk suggestion -> anchor preview -> save; plus bulk draft generation
 * and JSONL validation wizard.
 */
test('评测题智能推荐切片、锚点预览与批量生成草稿', async ({ page }) => {
  await loginAsAlice(page);
  await openKb(page, '制度与手册知识库');
  await page.getByRole('link', { name: '评测中心' }).click();

  // 单题编辑器：输入问题并选择推荐分块。
  await page.getByTestId('open-question-editor').click();
  await page.getByTestId('question-query').fill('一线城市出差住宿费每晚限额是多少？');
  await expect(page.getByText('智能推荐切片（根据当前问题自动召回）')).toBeVisible();
  const addButton = page.getByRole('button', { name: '加入期望切片' }).first();
  await expect(addButton).toBeVisible({ timeout: 15_000 });
  await addButton.click();
  await expect(page.getByPlaceholder('选择切片后会自动填入建议片段，可自行修改')).not.toHaveValue('');
  await expect(page.getByText(/锚点解析成功：命中 \d+ 个叶子切片/)).toBeVisible({ timeout: 15_000 });
  await page.getByRole('button', { name: '保存题目' }).click();
  await expect(page.getByRole('cell', { name: '一线城市出差住宿费每晚限额是多少？' }).first()).toBeVisible({ timeout: 15_000 });

  // 批量生成弹窗：选章节，生成可编辑的草稿。
  await page.getByTestId('open-bulk-generate').click();
  await expect(page.getByText('从文档章节批量出题')).toBeVisible();
  await expect(page.getByText('选择文档 / 章节')).toBeVisible();
  const sectionCheckbox = page.locator('.ant-modal .ant-checkbox-wrapper').filter({ hasText: '住宿标准' }).first();
  await expect(sectionCheckbox).toBeVisible({ timeout: 15_000 });
  await sectionCheckbox.click();
  await page.getByRole('button', { name: '生成草稿' }).click();
  await expect(page.getByText(/生成草稿（\d+ 题/)).toBeVisible({ timeout: 15_000 });
  await page.getByRole('button', { name: /保存所选题目/ }).click();
  await expect(page.getByText(/已保存 \d+ 道评测题/)).toBeVisible({ timeout: 15_000 });

  // JSONL 导入向导：导入前先校验每一行。
  await page.getByRole('button', { name: '批量导入 JSONL' }).click();
  const jsonl = [
    '{"query":"一线城市出差住宿费每晚限额是多少？","category":"SEMANTIC","expected_doc_ids":["' + 'docdemo000000000000000000000001' + '"],"expected_snippet":"一线城市出差住宿费每晚不超过600元"}',
    '{"query":"不存在的题目","category":"SEMANTIC","expected_doc_ids":["docdemo000000000000000000000001"],"expected_snippet":"根本不存在的片段"}',
  ].join('\n');
  await page.getByLabel('JSONL 导入内容').fill(jsonl);
  await page.getByRole('button', { name: '解析并校验' }).click();
  await expect(page.getByText(/共校验 2 行：通过 1 题/)).toBeVisible({ timeout: 15_000 });
  await page.getByRole('button', { name: /导入所选/ }).click();
  await expect(page.getByText(/已导入 1 道评测题/)).toBeVisible({ timeout: 15_000 });
});
