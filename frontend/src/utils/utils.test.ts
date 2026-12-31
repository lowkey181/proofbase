import { describe, expect, it } from 'vitest';
import { queryKeys } from './queryKeys';
import { filtersKey, sanitizeFilters, serializeFilters } from './filters';
import { formatCost, formatDuration, formatRate, formatSeconds, truncateText } from './format';
import { splitHighlight } from './highlight';

describe('query keys', () => {
  it('follows the [resource, kbId, filters, page] convention with serialisable filters', () => {
    const key = queryKeys.documents('kb-1', { status: 'READY', tag: '制度' }, { page: 0, size: 10 });
    expect(key[0]).toBe('documents');
    expect(key[1]).toBe('kb-1');
    expect(key[2]).toEqual({ status: 'READY', tag: '制度' });
    expect(key[3]).toEqual({ page: 0, size: 10 });
  });

  it('normalises filter key order so equivalent filters produce identical keys', () => {
    const a = queryKeys.documents('kb-1', { a: '1', b: '2' });
    const b = queryKeys.documents('kb-1', { b: '2', a: '1' });
    expect(a).toEqual(b);
    expect(queryKeys.documents('kb-1', {})).toEqual(queryKeys.documents('kb-1'));
    expect(queryKeys.chunks('doc-1', { strategyVersion: 'v1' })[0]).toBe('chunks');
  });
});

describe('filters', () => {
  it('serialises filters deterministically', () => {
    expect(serializeFilters({ b: 2, a: 'x' })).toBe('a=x&b=2');
    expect(serializeFilters({ a: undefined, b: null })).toBe('');
    expect(serializeFilters(null)).toBe('');
    expect(filtersKey({ b: '', a: 1 })).toEqual({ a: 1 });
  });

  it('rejects nested structures and keeps scalars', () => {
    expect(sanitizeFilters({ docId: 'd1', version: 2, flag: true })).toEqual({ docId: 'd1', version: 2, flag: true });
    expect(() => sanitizeFilters({ tags: ['a'] })).toThrow();
    expect(() => sanitizeFilters({ nested: { a: 1 } })).toThrow();
  });
});

describe('formatters', () => {
  it('formats rates with value and percentage', () => {
    expect(formatRate(0.9918)).toBe('0.9918（99.18%）');
    expect(formatRate(null)).toBe('—');
  });

  it('formats durations, seconds and costs', () => {
    expect(formatDuration(28)).toBe('28 ms');
    expect(formatDuration(1500)).toBe('1.50 s');
    expect(formatDuration(65_000)).toBe('1 分 5 秒');
    expect(formatSeconds(0.4)).toBe('400 ms');
    expect(formatSeconds(90)).toBe('1.5 min');
    expect(formatCost(0.012)).toBe('¥0.012000');
    expect(truncateText('abcdef', 3)).toBe('abc…');
  });
});

describe('highlight', () => {
  it('splits text into plain and highlighted slices without HTML', () => {
    const slices = splitHighlight('一线城市每晚不超过600元，600元封顶', '600元');
    expect(slices).toEqual([
      { text: '一线城市每晚不超过', match: false },
      { text: '600元', match: true },
      { text: '，', match: false },
      { text: '600元', match: true },
      { text: '封顶', match: false },
    ]);
    expect(splitHighlight('<script>alert(1)</script>', 'script')[0]).toEqual({ text: '<', match: false });
  });

  it('returns a single non-match slice when the needle is absent or empty', () => {
    expect(splitHighlight('abc', 'zzz')).toEqual([{ text: 'abc', match: false }]);
    expect(splitHighlight('abc', '')).toEqual([{ text: 'abc', match: false }]);
  });

  it('matches raw document text when the chunk carries a sectionPath prefix', () => {
    const slices = splitHighlight('整理自面试录音\n答案要点', '【Java 面试题】整理自面试录音\n答案要点');
    expect(slices).toEqual([{ text: '整理自面试录音\n答案要点', match: true }]);
  });

  it('falls back to whitespace-insensitive matching for chunks joined from blocks', () => {
    const slices = splitHighlight('第一段内容\n\n第二段内容，结束', '第一段内容 第二段内容');
    expect(slices).toEqual([
      { text: '第一段内容\n\n第二段内容', match: true },
      { text: '，结束', match: false },
    ]);
  });
});
