import { describe, expect, it } from 'vitest';
import { deriveSnippet, stripSectionPrefix } from './QuestionAuthoring';

describe('question authoring helpers', () => {
  it('strips the chunk section prefix before deriving a stable snippet', () => {
    expect(stripSectionPrefix('【Java > Q13. 区别】StringBuilder 没有 synchronized 锁。')).toBe('StringBuilder 没有 synchronized 锁。');
    expect(deriveSnippet('【章节】这是一段原文。')).toBe('这是一段原文。');
  });

  it('keeps derived snippets short and cut at sentence boundaries when possible', () => {
    const long = '【章节】' + '这是一句比较长的原文内容。'.repeat(20);
    const snippet = deriveSnippet(long);
    expect(snippet.length).toBeLessThanOrEqual(101);
    expect(snippet.endsWith('。')).toBe(true);
    expect(long).toContain(snippet);
  });
});
