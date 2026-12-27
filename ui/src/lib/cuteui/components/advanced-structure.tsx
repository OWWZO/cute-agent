import { useMemo, useState, type ReactNode } from 'react';
import { ChevronDown, ChevronRight, Dot, Minus, Plus } from 'lucide-react';
import { z } from 'zod/v4';
import {
  defineComponent,
  type ComponentView,
  type RegisteredComponent,
} from '../registry';

type TreeNode = {
  id: string;
  label: string;
  badge?: string;
  children?: TreeNode[];
};

const treeNodeSchema: z.ZodType<TreeNode> = z.lazy(() =>
  z.object({
    id: z.string(),
    label: z.string(),
    badge: z.string().optional(),
    children: z.array(treeNodeSchema).optional(),
  }),
);

function TreeViewView({
  props,
  on,
}: ComponentView<{ nodes: TreeNode[]; defaultExpanded?: string[] }>) {
  const [expanded, setExpanded] = useState<Set<string>>(() => new Set(props.defaultExpanded ?? []));
  const toggle = (id: string) => {
    setExpanded((current) => {
      const next = new Set(current);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  };
  const renderNodes = (nodes: TreeNode[], depth = 0): ReactNode =>
    depth > 8 ? null : (
      <ul className="cute-tree-list" role={depth === 0 ? 'tree' : 'group'}>
        {nodes.map((node) => {
          const open = expanded.has(node.id);
          const hasChildren = Boolean(node.children?.length);
          return (
            <li key={node.id} role="treeitem" aria-expanded={hasChildren ? open : undefined}>
              <div className="cute-tree-row" style={{ paddingLeft: 8 + depth * 18 }}>
                <button
                  type="button"
                  className="cute-tree-toggle"
                  aria-label={open ? '折叠' : '展开'}
                  disabled={!hasChildren}
                  onClick={() => toggle(node.id)}
                >
                  {hasChildren ? (
                    open ? <ChevronDown size={14} aria-hidden /> : <ChevronRight size={14} aria-hidden />
                  ) : (
                    <Dot size={16} aria-hidden />
                  )}
                </button>
                <button
                  type="button"
                  className="cute-tree-label"
                  onClick={() => on('onSelect', { id: node.id, label: node.label })}
                >
                  {node.label}
                </button>
                {node.badge ? <span className="iui-badge">{node.badge}</span> : null}
              </div>
              {hasChildren && open ? renderNodes(node.children!, depth + 1) : null}
            </li>
          );
        })}
      </ul>
    );
  return <div className="cute-tree">{renderNodes(props.nodes)}</div>;
}

const TreeView = defineComponent({
  name: 'TreeView',
  description:
    '树形视图；nodes 为递归 {id,label,badge?,children?}，展开/折叠在宿主本地完成，选择节点触发 onSelect({id,label})',
  props: z.object({
    nodes: z.array(treeNodeSchema),
    defaultExpanded: z.array(z.string()).optional(),
  }),
  events: ['onSelect'],
  component: (view) => <TreeViewView {...view} />,
});

type TimelineEvent = {
  id: string;
  time: string;
  title: string;
  description?: string;
  color?: string;
};

function TimelineViewView({
  props,
  on,
}: ComponentView<{ events: TimelineEvent[]; title?: string }>) {
  const [zoom, setZoom] = useState(1);
  return (
    <div className="cute-timeline-view">
      <div className="cute-timeline-toolbar">
        {props.title ? <strong>{props.title}</strong> : <span />}
        <div>
          <button type="button" onClick={() => setZoom((value) => Math.max(0.7, value - 0.15))} aria-label="缩小时间线">
            <Minus size={14} aria-hidden />
          </button>
          <span>{Math.round(zoom * 100)}%</span>
          <button type="button" onClick={() => setZoom((value) => Math.min(2, value + 0.15))} aria-label="放大时间线">
            <Plus size={14} aria-hidden />
          </button>
        </div>
      </div>
      <ol className="cute-timeline-list" style={{ gap: `${18 * zoom}px` }}>
        {props.events.map((event) => (
          <li key={event.id}>
            <span className="cute-timeline-dot" style={{ background: event.color ?? 'var(--iui-info)' }} />
            <button type="button" onClick={() => on('onItemClick', { id: event.id, event })}>
              <span className="cute-timeline-time">{event.time}</span>
              <strong>{event.title}</strong>
              {event.description ? <span>{event.description}</span> : null}
            </button>
          </li>
        ))}
      </ol>
    </div>
  );
}

const TimelineView = defineComponent({
  name: 'TimelineView',
  description:
    '可缩放时间线；events 为 {id,time,title,description?,color?}，宿主本地缩放，点击事件触发 onItemClick({id,event})',
  props: z.object({
    events: z.array(
      z.object({
        id: z.string(),
        time: z.string(),
        title: z.string(),
        description: z.string().optional(),
        color: z.string().optional(),
      }),
    ),
    title: z.string().optional(),
  }),
  events: ['onItemClick'],
  component: (view) => <TimelineViewView {...view} />,
});

type DiffRow = { type: 'same' | 'add' | 'remove'; text: string };

function lineDiff(before: string, after: string): DiffRow[] {
  const left = before.replace(/\r\n/g, '\n').split('\n');
  const right = after.replace(/\r\n/g, '\n').split('\n');
  const maxLines = 800;
  const a = left.slice(0, maxLines);
  const b = right.slice(0, maxLines);
  const dp = Array.from({ length: a.length + 1 }, () => new Array<number>(b.length + 1).fill(0));
  for (let i = a.length - 1; i >= 0; i--) {
    for (let j = b.length - 1; j >= 0; j--) {
      dp[i][j] = a[i] === b[j] ? dp[i + 1][j + 1] + 1 : Math.max(dp[i + 1][j], dp[i][j + 1]);
    }
  }
  const rows: DiffRow[] = [];
  let i = 0;
  let j = 0;
  while (i < a.length && j < b.length) {
    if (a[i] === b[j]) {
      rows.push({ type: 'same', text: a[i] });
      i++;
      j++;
    } else if (dp[i + 1][j] >= dp[i][j + 1]) {
      rows.push({ type: 'remove', text: a[i++] });
    } else {
      rows.push({ type: 'add', text: b[j++] });
    }
  }
  while (i < a.length) rows.push({ type: 'remove', text: a[i++] });
  while (j < b.length) rows.push({ type: 'add', text: b[j++] });
  return rows;
}

function parsePatch(patch: string): DiffRow[] {
  return patch
    .replace(/\r\n/g, '\n')
    .split('\n')
    .filter((line) => !line.startsWith('---') && !line.startsWith('+++') && !line.startsWith('@@'))
    .slice(0, 1200)
    .map((line) => {
      if (line.startsWith('+')) return { type: 'add' as const, text: line.slice(1) };
      if (line.startsWith('-')) return { type: 'remove' as const, text: line.slice(1) };
      return { type: 'same' as const, text: line.startsWith(' ') ? line.slice(1) : line };
    });
}

function DiffViewView({
  props,
}: ComponentView<{
  before?: string;
  after?: string;
  patch?: string;
  mode?: 'unified' | 'split';
  title?: string;
  height?: number;
}>) {
  const rows = useMemo(
    () => (props.patch ? parsePatch(props.patch) : lineDiff(props.before ?? '', props.after ?? '')),
    [props.before, props.after, props.patch],
  );
  const height = Math.min(720, Math.max(180, props.height ?? 320));
  const mode = props.mode ?? 'unified';
  const splitRows = useMemo(() => {
    const left: DiffRow[] = [];
    const right: DiffRow[] = [];
    rows.forEach((row) => {
      if (row.type === 'same') {
        left.push(row);
        right.push(row);
      } else if (row.type === 'remove') left.push(row);
      else right.push(row);
    });
    return { left, right };
  }, [rows]);
  return (
    <div className="cute-diff" style={{ height }}>
      {props.title ? <div className="cute-diff-head">{props.title}</div> : null}
      {mode === 'split' ? (
        <div className="cute-diff-split">
          <pre>
            {splitRows.left.map((row, index) => (
              <span key={index} className={`is-${row.type}`}>{row.text || ' '}</span>
            ))}
          </pre>
          <pre>
            {splitRows.right.map((row, index) => (
              <span key={index} className={`is-${row.type}`}>{row.text || ' '}</span>
            ))}
          </pre>
        </div>
      ) : (
        <pre>
          {rows.map((row, index) => (
            <span key={index} className={`is-${row.type}`}>
              <i aria-hidden>{row.type === 'add' ? '+' : row.type === 'remove' ? '-' : ' '}</i>
              {row.text || ' '}
            </span>
          ))}
        </pre>
      )}
    </div>
  );
}

const DiffView = defineComponent({
  name: 'DiffView',
  description:
    '代码/文本 Diff 视图；可传 before+after 或 unified patch，mode 为 unified/split，最多展示 800 行避免卡顿',
  props: z.object({
    before: z.string().optional(),
    after: z.string().optional(),
    patch: z.string().optional(),
    mode: z.enum(['unified', 'split']).optional(),
    title: z.string().optional(),
    height: z.number().optional(),
  }),
  component: (view) => <DiffViewView {...view} />,
});

export const advancedStructureComponents: RegisteredComponent[] = [
  TreeView,
  TimelineView,
  DiffView,
];
