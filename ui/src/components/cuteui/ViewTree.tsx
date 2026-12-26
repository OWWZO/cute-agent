/* eslint-disable react-refresh/only-export-components */
import {
  Fragment,
  cloneElement,
  isValidElement,
  useEffect,
  useState,
  type CSSProperties,
  type ReactElement,
  type ReactNode,
} from 'react';
import type { JsonValue, ViewNode } from '@/lib/cuteui/protocol';
import { componentRegistry } from '@/lib/cuteui/component-registry';
import type { ComponentRegistry, RegisteredComponent } from '@/lib/cuteui/registry';

const ENTER_STAGGER_LIMIT = 6;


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
  /** 同层兄弟中的序号（0 起），用于错峰入场；根节点不传，交给块级动画 */
  enterIndex?: number;
  streaming?: boolean;
  incomplete?: boolean;
}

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
 */
function useVisibleChildren(total: number, streaming: boolean) {
  const [visible, setVisible] = useState(() => streaming ? Math.min(total, ENTER_STAGGER_LIMIT) : total);
  useEffect(() => {
    if (!streaming || total <= ENTER_STAGGER_LIMIT || visible >= total) return;
    if (typeof requestAnimationFrame !== 'function' || window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) {
      setVisible(total);
      return;
    }
    const frame = requestAnimationFrame(() => {
      setVisible((count) => Math.min(total, count + Math.max(4, Math.ceil((total - count) / 3))));
    });
    return () => cancelAnimationFrame(frame);
  }, [streaming, total, visible]);
  return streaming ? Math.min(total, Math.max(ENTER_STAGGER_LIMIT, visible)) : total;
}

export function ViewTree({
  node,
  onEvent,
  registry = componentRegistry,
  onDiagnostic,
  enterIndex,
  streaming = false,
  incomplete = false,
}: ViewTreeProps) {
  const layout = typeof node !== 'string' && (node.tag === 'Stack' || node.tag === 'Grid' || node.tag === 'Row');
  const total = typeof node === 'string' ? 0 : node.children.length;
  const visible = useVisibleChildren(total, streaming && layout);
  if (typeof node === 'string') return <>{node}</>;
  if (incomplete && node.tag === 'HtmlView') {
    return <div className="cute-skeleton h-12" role="status" aria-label="正在生成内嵌页面" />;
  }

  const shown = visible === total ? node.children : node.children.slice(0, visible);
  const children = shown.map((child, index) => (
    <ViewTree
      key={typeof child === 'string' ? `t${index}` : (child.key ?? `n${index}`)}
      node={child}
      onEvent={onEvent}
      registry={registry}
      onDiagnostic={onDiagnostic}
      streaming={streaming}
      incomplete={incomplete}
      enterIndex={Math.min(index, ENTER_STAGGER_LIMIT)}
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
        <div data-cute-tag={node.tag} title={`未知组件: ${node.tag}`}>
          {children}
        </div>
      );
    }
    for (const issue of check.issues) {
      onDiagnostic?.(`${node.tag} 校验失败: ${issue}`);
    }
    if (streaming && children.length === 0) return null;
    return <div data-cute-invalid={node.tag}>{children}</div>;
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
