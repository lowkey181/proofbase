import { Typography } from 'antd';

/** Read-only pretty-printed JSON block (plain text, safe for untrusted content). */
export function JsonBlock({ value, maxHeight = 320 }: { value: unknown; maxHeight?: number }) {
  let text: string;
  try {
    text = typeof value === 'string' ? value : JSON.stringify(value, null, 2);
  } catch {
    text = String(value);
  }
  return (
    <pre
      className="mono"
      style={{
        margin: 0,
        padding: 12,
        maxHeight,
        overflow: 'auto',
        borderRadius: 6,
        background: 'rgba(128,128,128,0.08)',
        whiteSpace: 'pre-wrap',
        wordBreak: 'break-word',
      }}
    >
      {text}
    </pre>
  );
}

export function RawText({ text, maxHeight }: { text: string | null | undefined; maxHeight?: number }) {
  return (
    <Typography.Paragraph
      className="raw-text"
      style={maxHeight ? { maxHeight, overflow: 'auto', marginBottom: 0 } : { marginBottom: 0 }}
    >
      {text || '（空）'}
    </Typography.Paragraph>
  );
}
