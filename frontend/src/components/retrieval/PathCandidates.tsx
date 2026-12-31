import { Card, Col, Row, Space, Tag, Tooltip, Typography } from 'antd';
import type { Candidate, StageEntry } from '@/api/types';
import { truncateText } from '@/utils/format';

const PATHS = [
  { key: 'bm25', label: 'BM25 召回' },
  { key: 'dense', label: 'Dense 向量召回' },
  { key: 'graph', label: '图谱召回' },
];

export interface PathCandidatesProps {
  candidates: Candidate[];
  stages: StageEntry[];
}

/**
 * F-SRC-02 three-path candidates. The backend returns only the fused candidate pool (each item keeps the path it
 * came from plus pathRank / pathScore), not the raw per-path lists; this view groups that pool by path and shows
 * the per-path candidate counts recorded in the stages.
 */
export function PathCandidates({ candidates, stages }: PathCandidatesProps) {
  return (
    <div>
      <Typography.Paragraph type="secondary" style={{ marginBottom: 8 }}>
        后端 /api/search 只返回进入融合池的候选（含来源路径、路内名次与路内得分），不返回三路原始完整列表；以下按来源路径分组展示，并附 Trace 中每路的候选数。
      </Typography.Paragraph>
      <Row gutter={[8, 8]}>
        {PATHS.map((path) => {
          const stage = stages.find((s) => s.stage === path.key);
          const list = candidates.filter((c) => c.path === path.key).sort((a, b) => a.pathRank - b.pathRank);
          const degraded = stage?.degraded === true;
          return (
            <Col span={8} key={path.key}>
              <Card
                size="small"
                title={
                  <Space size={6}>
                    <span>{path.label}</span>
                    <Tag>{stage?.candidates !== undefined ? `候选 ${stage.candidates}` : '无阶段记录'}</Tag>
                    {degraded ? <Tag color="red">降级</Tag> : null}
                  </Space>
                }
                data-testid={`path-card-${path.key}`}
              >
                {degraded ? (
                  <Typography.Text type="danger" style={{ fontSize: 12 }}>
                    该路召回失败：{stage?.error || '超时或依赖不可用'}
                  </Typography.Text>
                ) : null}
                {list.length === 0 ? (
                  <Typography.Text type="secondary">无候选进入融合池</Typography.Text>
                ) : (
                  <Space direction="vertical" size={6} style={{ width: '100%' }}>
                    {list.map((c) => (
                      <div key={c.chunkId} style={{ padding: 6, borderRadius: 6, background: 'rgba(128,128,128,0.07)' }}>
                        <Space size={6} wrap>
                          <Tag color="blue">#{c.pathRank}</Tag>
                          <Typography.Text strong>score {Number(c.pathScore).toFixed(4)}</Typography.Text>
                          {c.exactMatch ? <Tag color="gold">精确匹配</Tag> : null}
                          <Typography.Text type="secondary" className="mono" style={{ fontSize: 11 }}>
                            {c.chunkId.slice(0, 8)}
                          </Typography.Text>
                        </Space>
                        <div style={{ fontSize: 12, marginTop: 2 }}>
                          <Tooltip title={c.title || c.documentId}>
                            <span>{c.title || c.documentId}</span>
                          </Tooltip>
                        </div>
                        <Typography.Paragraph style={{ marginBottom: 0, fontSize: 12 }} ellipsis={{ rows: 2 }}>
                          {c.content}
                        </Typography.Paragraph>
                        <Typography.Text type="secondary" style={{ fontSize: 11 }}>
                          命中原因：{c.path === 'exact' ? '精确匹配' : `${path.label}第 ${c.pathRank} 名`} · {truncateText(c.sectionPath || '无章节', 30)}
                        </Typography.Text>
                      </div>
                    ))}
                  </Space>
                )}
              </Card>
            </Col>
          );
        })}
      </Row>
    </div>
  );
}
