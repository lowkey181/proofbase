import { expect, test } from '@playwright/test';
import { loginAsAlice, openKb } from './helpers';

/**
 * Critical path 2 (spec section 9): ask a question → streaming answer with citation → click citation → evidence
 * drawer → raw text view with highlighted chunk. Exercises F-CHAT-02/03/04, F-CHK-03.
 */
test('问答流式渲染、引用点击跳转原文（问答 → 引用 → 证据 → 原文高亮）', async ({ page }) => {
  await loginAsAlice(page);
  await openKb(page, '制度与手册知识库');
  await page.getByRole('link', { name: '问答会话' }).click();

  await page.getByTestId('chat-input').fill('一线城市出差住宿费每晚限额是多少？');
  await page.getByTestId('chat-send').click();

  const assistant = page.getByTestId('message-assistant').last();
  await expect(assistant).toContainText('600元', { timeout: 15_000 });
  await expect(assistant.getByText(/tokens：/)).toBeVisible();
  await expect(page.getByTestId('message-user').first()).toContainText('一线城市出差住宿费每晚限额是多少？');

  // 点击引用角标打开证据抽屉。
  await assistant.getByRole('button', { name: '引用 1' }).click();
  await expect(page.getByText('证据 [1]')).toBeVisible();
  await expect(page.getByText('原文片段（quote）')).toBeVisible();
  await expect(page.getByText('住宿标准').first()).toBeVisible();

  // 跳到原文：纯文本高亮（mark），不注入 HTML。
  await page.getByRole('button', { name: /查看原文/ }).click();
  await expect(page.getByTestId('raw-text-view')).toBeVisible();
  await expect(page.getByTestId('raw-highlight').first()).toContainText('600元');
  await expect(page.getByText('原文视图')).toBeVisible();
});
