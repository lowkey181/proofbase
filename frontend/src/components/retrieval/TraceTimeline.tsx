import { Collapse, Popover, Space, Tag, Typography } from 'antd';
import type { StageEntry } from '@/api/types';
import { stageLabel } from '@/api/dictionaries';
import { JsonBlock } from '@/components/common/JsonBlock';
import { formatDuration } from '@/utils/format';

export interface TraceTimelineProps {
  stages: StageEntry[];
  /** Total retrieval latency reported by the backend (ms), shown at the end of the timeline. */
  totalMs?: number;
}

function stageColor(stage: StageEntry): string {
  if (stage.degraded) return '#ff4d4f';
  if (['bm25', 'dense', 'graph'].includes(stage.stage)) return '#2563eb';
  if (stage.stage === 'fusion') return '#722ed1';
  if (stage.stage === 'rerank') return '#13c2c2';
  if (stage.stage === 'assemble') return '#52c41a';
  return '#8c8c8c';
}

function stageSummary(stage: StageEntry): string {
  const parts: string[] = [];
  if (typeof stage.candidates === 'number') parts.push(`候选 ${stage.candidates}`);
  if (typeof stage.inputCandidates === 'number') parts.push(`输入 ${stage.inputCandidates} → 融合 ${stage.fusedCandidates ?? '—'}`);
  if (typeof stage.inputCount === 'number') parts.push(`精排 ${stage.inputCount} → ${stage.outputCount ?? '—'}`);
  if (typeof stage.totalTokens === 'number') parts.push(`上下文 ${stage.totalTokens} tokens`);
  if (stage.stage === 'rewrite') parts.push(stage.rewritten ? '已改写' : '未改写');
  if (stage.stage === 'routing' && stage.detail) parts.push(String(stage.detail));
  if (stage.error) parts.push(`错误：${stage.error}`);
  return parts.join(' · ');
}

/** F-SRC-06: stage timeline with proportional bars, per-stage candidate counts and expandable raw details. */
export function TraceTimeline({ stages, totalMs }: TraceTimelineProps) {
  const maxDuration = Math.max(1, ...stages.map((s) => Number(s.durationMs) || 0));
  const sumDuration = stages.reduce((acc, s) => acc + (Number(s.durationMs) || 0), 0);
  if (stages.length === 0) {
    return <Typography.Text type="secondary">本次检索没有阶段记录。</Typography.Text>;
  }
  return (
    <div data-testid="trace-timeline">
      <Space size={8} wrap style={{ marginBottom: 8 }}>
        <Typography.Text type="secondary">阶段耗时合计：{formatDuration(sumDuration)}</Typography.Text>
        {totalMs !== undefined ? <Typography.Text type="secondary">后端检索耗时：{formatDuration(totalMs)}</Typography.Text> : null}
      </Space>
      <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
        {stages.map((stage, index) => {
          const duration = Number(stage.durationMs) || 0;
          const width = Math.max(2, Math.round((duration / maxDuration) * 100));
          const summary = stageSummary(stage);
          return (
            <div key={`${stage.stage}-${index}`} data-testid={`trace-stage-${stage.stage}`}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                <div style={{ width: 110, flexShrink: 0 }}>
                  <Typography.Text strong>{stageLabel(stage.stage)}</Typography.Text>
                  <Typography.Text type="secondary" className="mono" style={{ marginLeft: 4, fontSize: 11 }}>
                    {stage.stage}
                  </Typography.Text>
                </div>
                <div style={{ flex: 1, background: 'rgba(128,128,128,0.12)', borderRadius: 4, height: 16, position: 'relative' }}>
                  <div style={{ width: `${width}%`, background: stageColor(stage), height: 16, borderRadius: 4 }} />
                </div>
                <div style={{ width: 84, textAlign: 'right', flexShrink: 0 }}>{formatDuration(duration)}</div>
                <div style={{ width: 64, flexShrink: 0 }}>
                  {stage.degraded ? <Tag color="red">降级</Tag> : null}
                </div>
                <Popover
                  trigger="click"
                  title={`${stageLabel(stage.stage)} 明细`}
                  content={<div style={{ width: 420 }}><JsonBlock value={stage} maxHeight={280} /></div>}
                >
                  <Typography.Link style={{ fontSize: 12 }}>明细</Typography.Link>
                </Popover>
              </div>
              {summary ? (
                <div style={{ marginLeft: 118, fontSize: 12 }}>
                  <Typography.Text type="secondary">{summary}</Typography.Text>
                </div>
              ) : null}
            </div>
          );
        })}
      </div>
      <Collapse
        ghost
        size="small"
        style={{ marginTop: 8 }}
        items={[
          {
            key: 'raw',
            label: '查看原始 stages JSON',
            children: <JsonBlock value={stages} maxHeight={260} />,
          },
        ]}
      />
    </div>
  );
}
