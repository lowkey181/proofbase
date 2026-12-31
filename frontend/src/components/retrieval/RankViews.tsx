import { Space, Table, Tag, Typography } from 'antd';
import type { Candidate, RankChange, StageEntry } from '@/api/types';

export interface FusionRankTableProps {
  candidates: Candidate[];
}

/** F-SRC-03: RRF fusion order and per-path rank vs final rank, flagging rank jumps. */
export function FusionRankTable({ candidates }: FusionRankTableProps) {
  const sorted = [...candidates].sort((a, b) => (a.finalRank ?? Number.MAX_SAFE_INTEGER) - (b.finalRank ?? Number.MAX_SAFE_INTEGER));
  return (
    <div>
      <Typography.Paragraph type="secondary" style={{ marginBottom: 8 }}>
        融合只用名次：每路贡献 1/(k+rank)，k 默认 60；表内展示路内名次、融合得分与最终名次，标出相对路内名次的跃升与下降条目。
      </Typography.Paragraph>
      <Table<Candidate>
        size="small"
        rowKey="chunkId"
        pagination={false}
        dataSource={sorted}
        scroll={{ x: 900, y: 360 }}
        columns={[
          {
            title: '最终名次',
            dataIndex: 'finalRank',
            width: 84,
            render: (v: number | null) => (v ? <Tag color="blue">#{v}</Tag> : '—'),
          },
          {
            title: '切片',
            dataIndex: 'chunkId',
            width: 220,
            render: (v: string, r) => (
              <Space direction="vertical" size={0}>
                <span className="mono" style={{ fontSize: 11 }}>{v.slice(0, 10)}</span>
                <Typography.Text style={{ fontSize: 12 }} ellipsis={{ tooltip: r.title }}>
                  {r.title || r.documentId}
                </Typography.Text>
              </Space>
            ),
          },
          { title: '来源路径', dataIndex: 'path', width: 90, render: (v: string) => <Tag>{v}</Tag> },
          { title: '路内名次', dataIndex: 'pathRank', width: 86 },
          { title: '路内得分', dataIndex: 'pathScore', width: 100, render: (v: number) => Number(v).toFixed(4) },
          { title: '融合得分', dataIndex: 'fusedScore', width: 100, render: (v: number) => Number(v).toFixed(4) },
          {
            title: '名次变化',
            key: 'delta',
            width: 130,
            render: (_, r) => {
              if (r.finalRank === null) return '—';
              if (r.exactMatch) return <Tag color="gold">精确置顶</Tag>;
              const delta = r.pathRank - r.finalRank;
              if (delta > 0) return <Tag color="green">↑ 跃升 {delta} 位</Tag>;
              if (delta < 0) return <Tag color="orange">↓ 下降 {-delta} 位</Tag>;
              return <Tag>持平</Tag>;
            },
          },
          { title: '精确匹配', dataIndex: 'exactMatch', width: 90, render: (v: boolean) => (v ? <Tag color="gold">是</Tag> : '否') },
        ]}
      />
    </div>
  );
}

export interface RerankCompareProps {
  candidates: Candidate[];
  stages: StageEntry[];
}

/** F-SRC-04: rerank before/after using the rerank stage rankChanges (falls back to fusion rank vs final rank). */
export function RerankCompare({ candidates, stages }: RerankCompareProps) {
  const rerankStage = stages.find((s) => s.stage === 'rerank');
  const changes: RankChange[] = rerankStage?.rankChanges ?? [];
  const rows =
    changes.length > 0
      ? changes.map((c) => ({
          chunkId: c.chunkId,
          before: c.before,
          after: c.after,
          fusedScore: c.fusedScore,
          rerankScore: c.rerankScore,
          pinned: c.pinned,
          exactMatch: c.exactMatch,
        }))
      : [...candidates]
          .sort((a, b) => (a.finalRank ?? 999) - (b.finalRank ?? 999))
          .map((c) => ({
            chunkId: c.chunkId,
            before: c.finalRank ?? 0,
            after: c.finalRank ?? 0,
            fusedScore: c.fusedScore,
            rerankScore: c.rerankScore ?? 0,
            pinned: false,
            exactMatch: c.exactMatch,
          }));
  return (
    <div>
      <Space size={8} wrap style={{ marginBottom: 8 }}>
        <Typography.Text type="secondary">
          精排输入 Top-N：{String(rerankStage?.inputCount ?? '—')} → 输出 Top-K：{String(rerankStage?.outputCount ?? '—')}
        </Typography.Text>
        <Typography.Text type="secondary">模型：{String(rerankStage?.model ?? '—')}</Typography.Text>
        {rerankStage?.degraded ? <Tag color="red">精排降级，按融合顺序返回</Tag> : null}
      </Space>
      <Table
        size="small"
        rowKey="chunkId"
        pagination={false}
        dataSource={rows}
        scroll={{ x: 780, y: 360 }}
        columns={[
          { title: '切片', dataIndex: 'chunkId', width: 240, render: (v: string) => <span className="mono" style={{ fontSize: 11 }}>{v.slice(0, 12)}</span> },
          { title: '精排前名次', dataIndex: 'before', width: 100, render: (v: number) => `#${v}` },
          { title: '精排后名次', dataIndex: 'after', width: 100, render: (v: number) => <Tag color="blue">#{v}</Tag> },
          {
            title: '变化',
            key: 'delta',
            width: 120,
            render: (_, r) => {
              const delta = r.before - r.after;
              if (delta > 0) return <Tag color="green">↑ 提升 {delta} 位</Tag>;
              if (delta < 0) return <Tag color="orange">↓ 下降 {-delta} 位</Tag>;
              return <Tag>不变</Tag>;
            },
          },
          { title: '融合得分', dataIndex: 'fusedScore', width: 100, render: (v: number) => Number(v).toFixed(4) },
          { title: '精排得分', dataIndex: 'rerankScore', width: 100, render: (v: number) => Number(v).toFixed(4) },
          { title: '标记', key: 'flags', render: (_, r) => <Space size={4}>{r.pinned ? <Tag color="gold">精确置顶</Tag> : null}{r.exactMatch ? <Tag>精确</Tag> : null}</Space> },
        ]}
      />
    </div>
  );
}
