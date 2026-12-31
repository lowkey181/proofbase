/**
 * Plain-text highlight helper (F-CHK-03, F-CHAT-04, 6.6). Returns text slices with a match flag so the view can
 * render <mark> elements — never HTML injection.
 */
export interface HighlightSlice {
  text: string;
  match: boolean;
}

interface MatchRange {
  start: number;
  end: number;
}

function exactRanges(source: string, target: string, caseSensitive: boolean): MatchRange[] {
  const haystack = caseSensitive ? source : source.toLowerCase();
  const query = caseSensitive ? target : target.toLowerCase();
  const ranges: MatchRange[] = [];
  let from = 0;
  let idx = haystack.indexOf(query, from);
  while (idx !== -1) {
    ranges.push({ start: idx, end: idx + query.length });
    from = idx + query.length;
    idx = haystack.indexOf(query, from);
  }
  return ranges;
}

function normalizedRanges(source: string, target: string, caseSensitive: boolean): MatchRange[] {
  const lowerSource = caseSensitive ? source : source.toLowerCase();
  const lowerTarget = caseSensitive ? target : target.toLowerCase();
  let haystack = '';
  const map: number[] = [];
  for (let i = 0; i < lowerSource.length; i += 1) {
    const ch = lowerSource[i];
    if (/\s/.test(ch)) continue;
    haystack += ch;
    map.push(i);
  }
  let query = '';
  for (let i = 0; i < lowerTarget.length; i += 1) {
    const ch = lowerTarget[i];
    if (/\s/.test(ch)) continue;
    query += ch;
  }
  if (!query) return [];
  const ranges: MatchRange[] = [];
  let from = 0;
  let idx = haystack.indexOf(query, from);
  while (idx !== -1) {
    ranges.push({ start: map[idx], end: map[idx + query.length - 1] + 1 });
    from = idx + query.length;
    idx = haystack.indexOf(query, from);
  }
  return ranges;
}

function highlightCandidates(needle: string): string[] {
  const trimmed = needle.trim();
  if (!trimmed) return [];
  const candidates = [trimmed];
  const withoutSectionPrefix = trimmed.replace(/^【[^】]*】\s*/, '').trim();
  if (withoutSectionPrefix && withoutSectionPrefix !== trimmed) candidates.push(withoutSectionPrefix);
  return candidates;
}

export function splitHighlight(text: string, needle: string | null | undefined, caseSensitive = false): HighlightSlice[] {
  const source = text ?? '';
  const candidates = highlightCandidates(needle ?? '');
  if (candidates.length === 0) return [{ text: source, match: false }];
  let ranges: MatchRange[] = [];
  for (const candidate of candidates) {
    ranges = exactRanges(source, candidate, caseSensitive);
    if (ranges.length > 0) break;
  }
  if (ranges.length === 0) {
    for (const candidate of candidates) {
      ranges = normalizedRanges(source, candidate, caseSensitive);
      if (ranges.length > 0) break;
    }
  }
  if (ranges.length === 0) return [{ text: source, match: false }];
  const slices: HighlightSlice[] = [];
  let from = 0;
  for (const range of ranges) {
    if (range.start > from) slices.push({ text: source.slice(from, range.start), match: false });
    slices.push({ text: source.slice(range.start, range.end), match: true });
    from = range.end;
  }
  if (from < source.length) slices.push({ text: source.slice(from), match: false });
  return slices;
}

/** Finds the surrounding paragraph/window of a match so the raw view can centre on it. */
export function contextWindow(text: string, needle: string, radius = 600): { text: string; offset: number } {
  const source = text ?? '';
  const idx = source.indexOf(needle);
  if (idx === -1) return { text: source.slice(0, radius * 2), offset: 0 };
  const start = Math.max(0, idx - radius);
  const end = Math.min(source.length, idx + needle.length + radius);
  return { text: source.slice(start, end), offset: start };
}
