import { Button, Tooltip } from 'antd';

export interface CitationBadgeProps {
  index: number;
  onClick?: (index: number) => void;
}

/** Superscript citation badge (6.6): the number matches the evidence panel and the prompt evidence numbering. */
export function CitationBadge({ index, onClick }: CitationBadgeProps) {
  return (
    <Tooltip title={`查看引用 [${index}] 的证据`}>
      <button
        type="button"
        className="citation-badge"
        aria-label={`引用 ${index}`}
        onClick={(e) => {
          e.stopPropagation();
          onClick?.(index);
        }}
      >
        {index}
      </button>
    </Tooltip>
  );
}

export function CitationInline({ index, onClick }: CitationBadgeProps) {
  return (
    <Button type="link" size="small" style={{ paddingInline: 2, height: 'auto' }} onClick={() => onClick?.(index)}>
      [{index}]
    </Button>
  );
}
