import { useEffect, useRef, useState } from 'react';
import { Graph } from '@antv/g6';
import { Alert } from 'antd';

export interface GraphNodeDatum {
  id: string;
  label: string;
  type: string;
  depth?: number;
  degree?: number;
  aggregated?: boolean;
}

export interface GraphEdgeDatum {
  id: string;
  source: string;
  target: string;
  label: string;
  type: string;
  confidence?: number;
}

export interface GraphCanvasProps {
  nodes: GraphNodeDatum[];
  edges: GraphEdgeDatum[];
  colorOf: (type: string) => string;
  selectedId?: string | null;
  highlightNodeIds?: string[];
  highlightEdgeIds?: string[];
  /** Incrementing sequence requests the canvas to focus/zoom to a node without re-running layout. */
  focusRequest?: { id: string; seq: number } | null;
  /** Incrementing sequence requests fitView (reset viewport). */
  resetSignal?: number;
  showLabels?: boolean;
  onNodeClick?: (id: string) => void;
  onCanvasClick?: () => void;
  height?: number;
}

interface G6Node {
  [key: string]: unknown;
  id: string;
  data: { label: string; type: string; degree?: number; aggregated?: boolean };
  style: Record<string, unknown>;
}

interface G6Edge {
  [key: string]: unknown;
  id: string;
  source: string;
  target: string;
  data: { label: string; type: string; confidence?: number };
  style: Record<string, unknown>;
}

/**
 * AntV G6 5 canvas (F-GRAPH-01 / F-GRAPH-04).
 *
 * Rendering notes:
 * - G6's render() is async and does not guard against the instance being destroyed mid-flight (React StrictMode
 *   double-invokes effects / unmount), so renders are serialized and stale rejections are ignored.
 * - Data changes (initial load, expand, path) render with a one-shot, non-animated force layout; selection and
 *   path highlighting only update element states (no setData / layout / fitView), so clicking a node no longer
 *   makes the whole canvas jump.
 */
export function GraphCanvas({
  nodes,
  edges,
  colorOf,
  selectedId,
  highlightNodeIds,
  highlightEdgeIds,
  focusRequest,
  resetSignal,
  showLabels = true,
  onNodeClick,
  onCanvasClick,
  height = 560,
}: GraphCanvasProps) {
  const containerRef = useRef<HTMLDivElement>(null);
  const graphRef = useRef<Graph | null>(null);
  const clickRef = useRef(onNodeClick);
  const canvasClickRef = useRef(onCanvasClick);
  const colorRef = useRef(colorOf);
  const showLabelsRef = useRef(showLabels);
  const nodeIdsRef = useRef<string[]>([]);
  const edgeIdsRef = useRef<string[]>([]);
  const renderSeq = useRef(0);
  const renderQueue = useRef<Promise<void>>(Promise.resolve());
  const [ready, setReady] = useState(0);
  const [error, setError] = useState<string | null>(null);
  clickRef.current = onNodeClick;
  canvasClickRef.current = onCanvasClick;
  colorRef.current = colorOf;
  showLabelsRef.current = showLabels;

  useEffect(() => {
    const container = containerRef.current;
    if (!container) return;
    let graph: Graph | null = null;
    try {
      graph = new Graph({
        container,
        autoResize: true,
        data: { nodes: [], edges: [] },
        layout: {
          type: 'force',
          linkDistance: 120,
          nodeStrength: -220,
          preventOverlap: true,
          nodeSize: 28,
          gravity: 6,
          animate: false,
          maxIteration: 300,
          minMovement: 1,
        },
        node: {
          style: {
            size: (d: unknown) => {
              const datum = d as G6Node;
              if (datum.data?.aggregated) return 42;
              const degree = datum.data?.degree ?? 0;
              return 18 + Math.min(degree, 8) * 2.5;
            },
            fill: (d: unknown) => colorRef.current((d as G6Node).data?.type || '未分类'),
            stroke: '#ffffff',
            lineWidth: 1.5,
            labelText: (d: unknown) => {
              const datum = d as G6Node;
              if (!showLabelsRef.current) return '';
              const label = datum.data?.label || datum.id;
              return label.length > 12 ? `${label.slice(0, 12)}…` : label;
            },
            labelPlacement: 'bottom',
            labelFontSize: 10,
            labelFill: '#6b7280',
            labelMaxWidth: 110,
            labelEllipsis: true,
            labelBackground: true,
            labelBackgroundFill: '#ffffff',
            labelBackgroundOpacity: 0.72,
            labelPadding: [1, 3],
            cursor: 'pointer',
          },
          state: {
            selected: {
              stroke: '#111827',
              lineWidth: 3.5,
              shadowColor: '#2563eb',
              shadowBlur: 12,
            },
            highlighted: {
              stroke: '#f59e0b',
              lineWidth: 4,
            },
          },
        },
        edge: {
          style: {
            stroke: '#94a3b8',
            lineWidth: 1.3,
            endArrow: true,
            labelText: (d: unknown) => (d as G6Edge).data?.label || '',
            labelFontSize: 9,
            labelFill: '#6b7280',
            labelBackground: true,
            labelBackgroundFill: '#ffffff',
            labelBackgroundOpacity: 0.7,
          },
          state: {
            highlighted: {
              stroke: '#f59e0b',
              lineWidth: 2.8,
              endArrow: true,
            },
          },
        },
        behaviors: ['drag-canvas', 'zoom-canvas', 'drag-element'],
      });
      graph.on('node:click', (evt: unknown) => {
        const target = (evt as { target?: { id?: string } }).target;
        if (target?.id) clickRef.current?.(target.id);
      });
      graph.on('canvas:click', () => canvasClickRef.current?.());
      graphRef.current = graph;
      setError(null);
      setReady((n) => n + 1);
    } catch (err) {
      setError(err instanceof Error ? err.message : '图引擎初始化失败');
    }
    return () => {
      renderSeq.current += 1;
      graphRef.current = null;
      try {
        graph?.destroy();
      } catch {
        // 画布已卸载时销毁报错可以忽略
      }
    };
  }, []);

  // 数据渲染：只在节点/边/标签配置变化时执行，选中状态变化不触发。
  useEffect(() => {
    if (ready === 0) return;
    const g6Nodes: G6Node[] = nodes.map((n) => ({
      id: n.id,
      data: { label: n.label, type: n.type, degree: n.degree, aggregated: n.aggregated },
      style: {},
    }));
    const g6Edges: G6Edge[] = edges.map((e) => ({
      id: e.id,
      source: e.source,
      target: e.target,
      data: { label: e.label, type: e.type, confidence: e.confidence },
      style: {},
    }));
    nodeIdsRef.current = g6Nodes.map((n) => n.id);
    edgeIdsRef.current = g6Edges.map((e) => e.id);
    const seq = ++renderSeq.current;
    renderQueue.current = renderQueue.current.then(async () => {
      const graph = graphRef.current;
      if (!graph || graph.destroyed || seq !== renderSeq.current) return;
      try {
        graph.setData({ nodes: g6Nodes, edges: g6Edges });
        await graph.render();
        if (seq !== renderSeq.current || graph.destroyed || graphRef.current !== graph) return;
        setError(null);
        try {
          graph.fitView();
        } catch {
          // fitView 尽力而为
        }
      } catch (err) {
        if (seq !== renderSeq.current || graph.destroyed || graphRef.current !== graph) return;
        setError(err instanceof Error ? err.message : '图渲染失败');
      }
    });
  }, [nodes, edges, showLabels, ready]);

  // 选中 / 路径高亮：只改元素状态，不 setData、不重新布局、不 fitView。
  useEffect(() => {
    if (ready === 0) return;
    const selected = selectedId && nodeIdsRef.current.includes(selectedId) ? selectedId : null;
    const highlightNodes = new Set((highlightNodeIds ?? []).filter((id) => nodeIdsRef.current.includes(id)));
    const highlightEdges = new Set((highlightEdgeIds ?? []).filter((id) => edgeIdsRef.current.includes(id)));
    const seq = renderSeq.current;
    renderQueue.current = renderQueue.current.then(async () => {
      const graph = graphRef.current;
      if (!graph || graph.destroyed || seq !== renderSeq.current) return;
      try {
        const states: Record<string, string[]> = {};
        for (const id of nodeIdsRef.current) {
          const state: string[] = [];
          if (id === selected) state.push('selected');
          if (highlightNodes.has(id)) state.push('highlighted');
          states[id] = state;
        }
        for (const id of edgeIdsRef.current) {
          states[id] = highlightEdges.has(id) ? ['highlighted'] : [];
        }
        if (Object.keys(states).length > 0) {
          await graph.setElementState(states, false);
        }
      } catch {
        // 元素状态设置失败不影响主流程（比如元素已被并发的数据渲染移除）
      }
    });
  }, [selectedId, highlightNodeIds, highlightEdgeIds, ready]);

  // 通过搜索或列表定位节点，不触发布局重算。
  useEffect(() => {
    if (ready === 0 || !focusRequest?.id) return;
    const seq = renderSeq.current;
    renderQueue.current = renderQueue.current.then(async () => {
      const graph = graphRef.current;
      if (!graph || graph.destroyed || seq !== renderSeq.current) return;
      if (!nodeIdsRef.current.includes(focusRequest.id)) return;
      try {
        await graph.focusElement(focusRequest.id);
      } catch {
        // 聚焦失败忽略
      }
    });
  }, [focusRequest, ready]);

  // 重置视口（fitView），不重新布局。
  useEffect(() => {
    if (ready === 0 || !resetSignal) return;
    renderQueue.current = renderQueue.current.then(async () => {
      const graph = graphRef.current;
      if (!graph || graph.destroyed) return;
      try {
        await graph.fitView();
      } catch {
        // 忽略
      }
    });
  }, [resetSignal, ready]);

  return (
    <div>
      {error ? (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 8 }}
          message="图谱渲染不可用，已降级为列表视图"
          description={`${error}。下方实体列表与节点详情仍可正常使用。`}
        />
      ) : null}
      <div
        ref={containerRef}
        style={{ width: '100%', height, border: '1px solid rgba(128,128,128,0.2)', borderRadius: 8 }}
        data-testid="graph-canvas"
      />
    </div>
  );
}
