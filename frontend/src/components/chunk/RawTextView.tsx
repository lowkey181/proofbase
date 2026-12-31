import { useEffect, useRef } from 'react';
import { splitHighlight } from '@/utils/highlight';

export interface RawTextViewProps {
  /** Full plain text of the raw context (untrusted document content — rendered as text nodes only). */
  text: string;
  /** Optional substring to highlight (e.g. the selected chunk content). */
  highlight?: string | null;
  maxHeight?: number;
}

/**
 * Raw document view (F-CHK-03 / 6.6): the highlight is produced by splitting the plain text into slices and
 * wrapping matches in <mark>. No HTML from the backend ever reaches the DOM as markup.
 */
export function RawTextView({ text, highlight, maxHeight = 460 }: RawTextViewProps) {
  const containerRef = useRef<HTMLDivElement>(null);
  const slices = splitHighlight(text, highlight);

  useEffect(() => {
    const container = containerRef.current;
    if (!container) return;
    const scrollToHighlight = () => {
      const mark = container.querySelector<HTMLElement>('mark.raw-highlight');
      if (!mark) {
        container.scrollTop = 0;
        return;
      }
      const markRect = mark.getBoundingClientRect();
      const containerRect = container.getBoundingClientRect();
      if (markRect.width === 0 && markRect.height === 0) return;
      const target = container.scrollTop + (markRect.top - containerRect.top) - container.clientHeight / 2 + markRect.height / 2;
      container.scrollTop = Math.max(0, target);
    };
    scrollToHighlight();
    const raf = typeof requestAnimationFrame === 'function' ? requestAnimationFrame(scrollToHighlight) : 0;
    const timer = window.setTimeout(scrollToHighlight, 0);
    return () => {
      if (raf) cancelAnimationFrame(raf);
      window.clearTimeout(timer);
    };
  }, [text, highlight]);

  return (
    <div ref={containerRef} className="raw-text" style={{ maxHeight, overflow: 'auto', padding: 12, borderRadius: 6, background: 'rgba(128,128,128,0.06)' }} data-testid="raw-text-view">
      {slices.map((slice, index) =>
        slice.match ? (
          <mark key={index} className="raw-highlight" data-testid="raw-highlight">
            {slice.text}
          </mark>
        ) : (
          <span key={index}>{slice.text}</span>
        ),
      )}
    </div>
  );
}
