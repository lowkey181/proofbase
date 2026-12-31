import { Fragment, createElement, type ReactNode } from 'react';
import type { Citation } from '@/api/types';
import { CitationBadge } from './CitationBadge';

const INLINE_SOURCE =
  '(\\*\\*[^*\\n]+\\*\\*|__[^_\\n]+__|\\*[^*\\n]+\\*|`[^`\\n]+`|\\[[^\\]\\n]+\\]\\(https?:\\/\\/[^)\\s]+\\)|\\[\\d+\\])';

function renderInline(
  text: string,
  citations: Citation[],
  onCitationClick: (citation: Citation) => void,
  keyPrefix: string,
): ReactNode[] {
  if (!text) return [];
  const pattern = new RegExp(INLINE_SOURCE, 'g');
  const out: ReactNode[] = [];
  let last = 0;
  let index = 0;
  let match: RegExpExecArray | null;
  while ((match = pattern.exec(text)) !== null) {
    if (match.index > last) {
      out.push(<Fragment key={`${keyPrefix}-t-${index++}`}>{text.slice(last, match.index)}</Fragment>);
    }
    const token = match[0];
    const key = `${keyPrefix}-x-${index++}`;
    if (token.startsWith('**') || token.startsWith('__')) {
      const inner = token.slice(2, -2);
      out.push(
        <strong key={key}>{renderInline(inner, citations, onCitationClick, `${key}-b`)}</strong>,
      );
    } else if (token.startsWith('`')) {
      out.push(<code key={key}>{token.slice(1, -1)}</code>);
    } else if (token.startsWith('*')) {
      const inner = token.slice(1, -1);
      out.push(<em key={key}>{renderInline(inner, citations, onCitationClick, `${key}-i`)}</em>);
    } else if (token.startsWith('[') && token.includes('](')) {
      const link = /^\[([^\]]+)\]\((https?:\/\/[^)\s]+)\)$/.exec(token);
      if (link) {
        out.push(
          <a key={key} href={link[2]} target="_blank" rel="noreferrer noopener">
            {renderInline(link[1], citations, onCitationClick, `${key}-a`)}
          </a>,
        );
      } else {
        out.push(<Fragment key={key}>{token}</Fragment>);
      }
    } else if (/^\[\d+\]$/.test(token)) {
      const n = Number(token.slice(1, -1));
      const citation = citations.find((c) => c.index === n);
      if (citation) {
        out.push(<CitationBadge key={key} index={n} onClick={() => onCitationClick(citation)} />);
      } else {
        out.push(<Fragment key={key}>{token}</Fragment>);
      }
    } else {
      out.push(<Fragment key={key}>{token}</Fragment>);
    }
    last = match.index + token.length;
  }
  if (last < text.length) {
    out.push(<Fragment key={`${keyPrefix}-tail`}>{text.slice(last)}</Fragment>);
  }
  return out;
}

function splitTableRow(line: string): string[] {
  let s = line.trim();
  if (s.startsWith('|')) s = s.slice(1);
  if (s.endsWith('|')) s = s.slice(0, -1);
  return s.split('|').map((cell) => cell.trim());
}

function isTableSeparator(line: string): boolean {
  const cells = splitTableRow(line);
  return cells.length > 0 && cells.every((cell) => /^:?-{2,}:?$/.test(cell));
}

function alignOf(cell: string): 'left' | 'center' | 'right' | undefined {
  const left = cell.startsWith(':');
  const right = cell.endsWith(':');
  if (left && right) return 'center';
  if (right) return 'right';
  if (left) return 'left';
  return undefined;
}

interface ListEntry {
  text: string;
  children: ReactNode[];
}

function parseList(
  lines: string[],
  start: number,
  citations: Citation[],
  onCitationClick: (citation: Citation) => void,
  keyPrefix: string,
): { node: ReactNode | null; next: number } {
  const first = /^(\s*)([-*+]|\d+[.)])\s+(.*)$/.exec(lines[start]);
  if (!first) return { node: null, next: start };
  const baseIndent = first[1].length;
  const ordered = /^\d/.test(first[2]);
  const entries: ListEntry[] = [];
  let i = start;
  while (i < lines.length) {
    const line = lines[i];
    if (!line.trim()) break;
    const m = /^(\s*)([-*+]|\d+[.)])\s+(.*)$/.exec(line);
    if (!m) {
      if (entries.length > 0 && /^\s+/.test(line)) {
        entries[entries.length - 1].text += ` ${line.trim()}`;
        i++;
        continue;
      }
      break;
    }
    const indent = m[1].length;
    if (indent < baseIndent) break;
    if (indent > baseIndent) {
      if (entries.length === 0) break;
      const nested = parseList(lines, i, citations, onCitationClick, `${keyPrefix}-n${i}`);
      if (nested.node) {
        entries[entries.length - 1].children.push(nested.node);
        i = nested.next;
        continue;
      }
      break;
    }
    const itemOrdered = /^\d/.test(m[2]);
    if (itemOrdered !== ordered) break;
    entries.push({ text: m[3], children: [] });
    i++;
  }
  const items = entries.map((entry, idx) => (
    <li key={`${keyPrefix}-li-${idx}`}>
      {renderInline(entry.text, citations, onCitationClick, `${keyPrefix}-li-${idx}`)}
      {entry.children}
    </li>
  ));
  const node = ordered ? (
    <ol key={keyPrefix} className="md-list">
      {items}
    </ol>
  ) : (
    <ul key={keyPrefix} className="md-list">
      {items}
    </ul>
  );
  return { node, next: i };
}

/**
 * Safe, dependency-free Markdown renderer for assistant answers: headings, paragraphs, bold/italic, inline code,
 * fenced code blocks, ordered/unordered (nested) lists, tables, blockquotes, links and clickable [n] citations.
 * React elements are built directly (never dangerouslySetInnerHTML), so model/evidence text cannot inject HTML.
 */
export function renderMarkdown(
  content: string,
  citations: Citation[],
  onCitationClick: (citation: Citation) => void,
): ReactNode {
  const lines = (content || '').replace(/\r\n?/g, '\n').split('\n');
  const blocks: ReactNode[] = [];
  let i = 0;
  let blockKey = 0;
  while (i < lines.length) {
    const raw = lines[i];
    const trimmed = raw.trim();
    if (!trimmed) {
      i++;
      continue;
    }
    const key = `md-${blockKey++}`;
    if (/^```/.test(trimmed)) {
      const language = trimmed.slice(3).trim();
      const codeLines: string[] = [];
      i++;
      while (i < lines.length && !/^```/.test(lines[i].trim())) {
        codeLines.push(lines[i]);
        i++;
      }
      if (i < lines.length) i++;
      blocks.push(
        <pre key={key} className="md-code-block">
          <code className={language ? `language-${language}` : undefined}>{codeLines.join('\n')}</code>
        </pre>,
      );
      continue;
    }
    const heading = /^(#{1,6})\s+(.*)$/.exec(trimmed);
    if (heading) {
      const level = heading[1].length;
      blocks.push(
        createElement(
          `h${level}`,
          { key, className: `md-h md-h${level}` },
          renderInline(heading[2], citations, onCitationClick, `${key}-h`),
        ),
      );
      i++;
      continue;
    }
    if (/^([-*_])(\s*\1){2,}$/.test(trimmed)) {
      blocks.push(<hr key={key} />);
      i++;
      continue;
    }
    if (trimmed.includes('|') && i + 1 < lines.length && isTableSeparator(lines[i + 1])) {
      const headers = splitTableRow(raw);
      const separators = splitTableRow(lines[i + 1]);
      const alignments = headers.map((_, idx) => alignOf(separators[idx] || ''));
      i += 2;
      const rows: string[][] = [];
      while (i < lines.length && lines[i].trim() && lines[i].includes('|')) {
        const cells = splitTableRow(lines[i]);
        rows.push(headers.map((_, idx) => cells[idx] ?? ''));
        i++;
      }
      blocks.push(
        <div key={key} className="md-table-wrap">
          <table className="md-table">
            <thead>
              <tr>
                {headers.map((cell, idx) => (
                  <th key={`${key}-th-${idx}`} style={alignments[idx] ? { textAlign: alignments[idx] } : undefined}>
                    {renderInline(cell, citations, onCitationClick, `${key}-th-${idx}`)}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {rows.map((cells, rowIdx) => (
                <tr key={`${key}-tr-${rowIdx}`}>
                  {cells.map((cell, idx) => (
                    <td key={`${key}-td-${rowIdx}-${idx}`} style={alignments[idx] ? { textAlign: alignments[idx] } : undefined}>
                      {renderInline(cell, citations, onCitationClick, `${key}-td-${rowIdx}-${idx}`)}
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>,
      );
      continue;
    }
    if (/^>\s?/.test(trimmed)) {
      const quoteLines: string[] = [];
      while (i < lines.length && /^>\s?/.test(lines[i].trim())) {
        quoteLines.push(lines[i].trim().replace(/^>\s?/, ''));
        i++;
      }
      blocks.push(
        <blockquote key={key} className="md-quote">
          {quoteLines.map((line, idx) => (
            <Fragment key={`${key}-q-${idx}`}>
              {idx > 0 ? <br /> : null}
              {renderInline(line, citations, onCitationClick, `${key}-q-${idx}`)}
            </Fragment>
          ))}
        </blockquote>,
      );
      continue;
    }
    if (/^(\s*)([-*+]|\d+[.)])\s+/.test(raw)) {
      const parsed = parseList(lines, i, citations, onCitationClick, key);
      if (parsed.node) {
        blocks.push(parsed.node);
        i = parsed.next;
        continue;
      }
    }
    const paragraphLines: string[] = [trimmed];
    i++;
    while (i < lines.length) {
      const nextRaw = lines[i];
      const next = nextRaw.trim();
      if (!next) break;
      if (
        /^```/.test(next) ||
        /^#{1,6}\s+/.test(next) ||
        /^>\s?/.test(next) ||
        /^([-*_])(\s*\1){2,}$/.test(next) ||
        /^(\s*)([-*+]|\d+[.)])\s+/.test(nextRaw) ||
        (next.includes('|') && i + 1 < lines.length && isTableSeparator(lines[i + 1]))
      ) {
        break;
      }
      paragraphLines.push(next);
      i++;
    }
    blocks.push(
      <p key={key}>
        {paragraphLines.map((line, idx) => (
          <Fragment key={`${key}-p-${idx}`}>
            {idx > 0 ? <br /> : null}
            {renderInline(line, citations, onCitationClick, `${key}-p-${idx}`)}
          </Fragment>
        ))}
      </p>,
    );
  }
  return <div className="markdown-body">{blocks}</div>;
}
