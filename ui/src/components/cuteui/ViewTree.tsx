/* eslint-disable react-refresh/only-export-components */
import {
  Fragment,
  cloneElement,
  createContext,
  isValidElement,
  useContext,
  useEffect,
  useRef,
  useState,
  type CSSProperties,
  type ReactElement,
  type ReactNode,
} from 'react';
import type { JsonValue, ViewNode } from '@/lib/cuteui/protocol';
import { componentRegistry } from '@/lib/cuteui/component-registry';
import type { ComponentRegistry, RegisteredComponent } from '@/lib/cuteui/registry';

const ENTER_STAGGER_LIMIT = 8;
/** 同一批新节点的时间窗：窗内按出现顺序错峰，窗外重新从 0 错峰。 */
const ENTER_BATCH_WINDOW_MS = 60;


export type ViewEventHandler = (
  handlerId: string,
  event: JsonValue,
  source?: 'user' | 'synthetic',
) => void;

export interface ViewDiagnostic {
  errorType: 'props' | 'unknown-component';
  message: string;
}

export type ViewNodeCheck =
  | { ok: true; component: RegisteredComponent; props: Record<string, unknown> }
  | { ok: false; unknown: true; tag: string }
  | { ok: false; unknown: false; tag: string; issues: string[] };

export function checkViewNode(
  node: ViewNode,
  registry: ComponentRegistry = componentRegistry,
): ViewNodeCheck {
  const component = registry.get(node.tag);
  if (!component) return { ok: false, unknown: true, tag: node.tag };
  const hasTextContent =
    (node.tag === 'Title' || node.tag === 'Caption') &&
    node.props.text === undefined && node.children.length > 0 &&
    node.children.every((child) => typeof child === 'string');
  const props = hasTextContent ? { ...node.props, text: node.children.join('') } : node.props;
  const validated = registry.validate(node.tag, props);
  if (!validated.ok) {
    return { ok: false, unknown: false, tag: node.tag, issues: validated.issues };
  }
  const childIssues =
    component.checkChildren?.(node.children.length, validated.value) ?? [];
  if (childIssues.length > 0) {
    return { ok: false, unknown: false, tag: node.tag, issues: childIssues };
  }
  return { ok: true, component, props: validated.value };
}

/** 遍历整棵视图树收集宿主侧校验诊断，供界面块展示并交给 Autofix。 */
export function collectViewDiagnostics(
  node: ViewNode | string,
  registry: ComponentRegistry = componentRegistry,
): ViewDiagnostic[] {
  const diagnostics: ViewDiagnostic[] = [];
  const visit = (current: ViewNode | string): void => {
    if (typeof current === 'string') return;
    const check = checkViewNode(current, registry);
    if (!check.ok) {
      if (check.unknown) {
        diagnostics.push({
          errorType: 'unknown-component',
          message: `未知组件: ${current.tag}`,
        });
      } else {
        for (const issue of check.issues) {
          diagnostics.push({
            errorType: 'props',
            message: `${current.tag} 校验失败: ${issue}`,
          });
        }
      }
    }
    for (const child of current.children) visit(child);
  };
  visit(node);
  return diagnostics;
}

export interface ViewTreeProps {
  node: ViewNode | string;
  onEvent?: ViewEventHandler;
  registry?: ComponentRegistry;
  onDiagnostic?: (message: string) => void;
  streaming?: boolean;
  incomplete?: boolean;
  /** 结构路径（内部用）：稳定 key 与入场动画去重的身份，根节点不传。 */
  nodePath?: string;
}

/**
 * 稳定结构 key：按「父路径 + 标签 + 同标签兄弟序号」生成，
 * 模型自写的 key 优先。partial 与 final 结构一致时 key 不变，
 * 整树替换不会让旧节点重挂、动画重放、图表重画；
 * 插入不同标签的兄弟也不会让后面的节点错位。
 */
export function structuralChildKeys(
  children: Array<ViewNode | string>,
  parentPath: string,
): string[] {
  const counts = new Map<string, number>();
  const nextOccurrence = (identity: string): number => {
    const occurrence = counts.get(identity) ?? 0;
    counts.set(identity, occurrence + 1);
    return occurrence;
  };
  return children.map((child) => {
    if (typeof child === 'string') {
      return `${parentPath}/#text${nextOccurrence('#text')}`;
    }
    if (child.key) {
      const occurrence = nextOccurrence(`k:${child.key}`);
      return occurrence === 0
        ? `${parentPath}/k:${child.key}`
        : `${parentPath}/k:${child.key}#${occurrence}`;
    }
    return `${parentPath}/${child.tag}#${nextOccurrence(child.tag)}`;
  });
}

interface EnterRegistry {
  register: (identity: string) => number | undefined;
  release: (identity: string) => void;
}

function createEnterRegistry(): EnterRegistry {
  const seen = new Map<string, number>();
  let batchCount = 0;
  let lastNewAt = 0;
  return {
    register(identity) {
      // 同一身份重复登记（StrictMode 双调用初始化器等）返回同一错峰序号，不重复计数。
      const existing = seen.get(identity);
      if (existing !== undefined) return existing;
      const now = Date.now();
      if (now - lastNewAt > ENTER_BATCH_WINDOW_MS) batchCount = 0;
      lastNewAt = now;
      const index = Math.min(batchCount++, ENTER_STAGGER_LIMIT);
      seen.set(identity, index);
      return index;
    },
    release(identity) {
      seen.delete(identity);
    },
  };
}

const EnterContext = createContext<EnterRegistry | null>(null);

/** 给新挂载节点的根元素补入场动画 class；DOM 结构不变，避免破坏布局的直接子选择器。 */
function withEnterAnimation(node: ReactNode, enterIndex: number | undefined): ReactNode {
  if (enterIndex === undefined || !isValidElement(node) || node.type === Fragment) {
    return node;
  }
  const element = node as ReactElement<{ className?: string; style?: CSSProperties }>;
  const style = {
    ...element.props.style,
    '--cute-enter-index': String(enterIndex),
  } as CSSProperties;
  const className = element.props.className
    ? `${element.props.className} cute-node-enter`
    : 'cute-node-enter';
  return cloneElement(element, { className, style });
}

/**
 * 把视图树渲染成宿主真组件：
 * 查注册表 → Zod 校验 props → 渲染；校验不过不渲染该节点，只报诊断。
 * 入场动画只播真正新出现的节点（按结构路径去重），旧节点整树替换时不重放。
 */
export function ViewTree(props: ViewTreeProps) {
  const registryRef = useRef<EnterRegistry | null>(null);
  if (props.nodePath === undefined && !registryRef.current) {
    registryRef.current = createEnterRegistry();
  }
  if (props.nodePath === undefined) {
    return (
      <EnterContext.Provider value={registryRef.current}>
        <ViewNodeView {...props} nodePath="r" isRoot />
      </EnterContext.Provider>
    );
  }
  return <ViewNodeView {...props} nodePath={props.nodePath} />;
}

function ViewNodeView({
  node,
  onEvent,
  registry = componentRegistry,
  onDiagnostic,
  streaming = false,
  incomplete = false,
  nodePath,
  isRoot = false,
}: ViewTreeProps & { nodePath: string; isRoot?: boolean }) {
  const enterRegistry = useContext(EnterContext);
  // 挂载时决定是否播入场动画：身份没见过才播，错峰序号按出现顺序；
  // 实例靠稳定 key 存活，class 不摘，动画只播一次。
  const [enterIndex] = useState<number | undefined>(() =>
    isRoot || typeof node === 'string'
      ? undefined
      : enterRegistry?.register(nodePath),
  );
  useEffect(
    () => () => {
      if (!isRoot) enterRegistry?.release(nodePath);
    },
    [enterRegistry, isRoot, nodePath],
  );

  if (typeof node === 'string') return <>{node}</>;
  if (incomplete && node.tag === 'HtmlView') {
    // 内嵌页面没写完先不占位，写完直接长出来。
    return null;
  }

  const childKeys = structuralChildKeys(node.children, nodePath);
  const children = node.children.map((child, index) => (
    <ViewTree
      key={childKeys[index]}
      node={child}
      onEvent={onEvent}
      registry={registry}
      onDiagnostic={onDiagnostic}
      streaming={streaming}
      incomplete={incomplete}
      nodePath={childKeys[index]}
    />
  ));
  const fire = (
    eventName: string,
  ) => (payload: JsonValue, source?: 'user' | 'synthetic') => {
    const handlerId = node.handlers?.[eventName];
    if (!handlerId || !onEvent) return;
    if (source === 'synthetic') onEvent(handlerId, payload, source);
    else onEvent(handlerId, payload);
  };

  const check = checkViewNode(node, registry);
  if (!check.ok) {
    if (check.unknown) {
      onDiagnostic?.(`未知组件: ${node.tag}`);
      return (
        <div
          data-cute-tag={node.tag}
          title={`未知组件: ${node.tag}`}
          style={{ display: 'contents' }}
        >
          {children}
        </div>
      );
    }
    for (const issue of check.issues) {
      onDiagnostic?.(`${node.tag} 校验失败: ${issue}`);
    }
    // 流式中 props 还没写完的节点先隐藏，不报错、不闪烁；
    // 已长出来的子节点保留（display:contents 不占布局盒），写完后整节点入场。
    if (streaming && children.length === 0) return null;
    return (
      <div data-cute-invalid={node.tag} style={{ display: 'contents' }}>
        {children}
      </div>
    );
  }

  return withEnterAnimation(
    check.component.component({
      props: check.props,
      children,
      on: (eventName, payload, source) =>
        fire(eventName)((payload ?? {}) as JsonValue, source),
    }),
    enterIndex,
  );
}
