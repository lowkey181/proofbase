import { useState } from 'react';
import { Button, Typography, message } from 'antd';
import { CopyOutlined } from '@ant-design/icons';
import { copyText } from '@/utils/download';

export interface CopyableTextProps {
  text: string;
  label?: string;
  className?: string;
}

/** Copy-to-clipboard text with a toast confirmation; used for traceIds, chunk ids and error details. */
export function CopyableText({ text, label, className }: CopyableTextProps) {
  const [copied, setCopied] = useState(false);
  const onCopy = async () => {
    const ok = await copyText(text);
    if (ok) {
      setCopied(true);
      void message.success(`已复制${label || ''}`);
      setTimeout(() => setCopied(false), 1500);
    } else {
      void message.error('复制失败，请手动选择文本复制');
    }
  };
  return (
    <span className={className} style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
      <Typography.Text className="mono" copyable={false}>
        {text}
      </Typography.Text>
      <Button
        type="text"
        size="small"
        aria-label={`复制${label || ''}`}
        icon={<CopyOutlined />}
        onClick={onCopy}
        title={copied ? '已复制' : `复制${label || ''}`}
      />
    </span>
  );
}
