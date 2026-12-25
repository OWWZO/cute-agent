/* eslint-disable react-refresh/only-export-components */
import type { JsonValue, ViewNode } from '@/lib/cuteui/protocol';
import { componentRegistry } from '@/lib/cuteui/component-registry';
import type { ComponentRegistry, RegisteredComponent } from '@/lib/cuteui/registry';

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
  const validated = registry.validate(node.tag, node.props);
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
}

/**
 * 把视图树渲染成宿主真组件：
 * 查注册表 → Zod 校验 props → 渲染；校验不过不渲染该节点，只报诊断。
 */
export function ViewTree({ node, onEvent, registry = componentRegistry, onDiagnostic }: ViewTreeProps) {
  if (typeof node === 'string') return <>{node}</>;

  const children = node.children.map((child, index) => (
    <ViewTree
      key={typeof child === 'string' ? `t${index}` : (child.key ?? `n${index}`)}
      node={child}
      onEvent={onEvent}
      registry={registry}
      onDiagnostic={onDiagnostic}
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
    return <div data-cute-invalid={node.tag}>{children}</div>;
  }

  return (
    <>
      {check.component.component({
        props: check.props,
        children,
        on: (eventName, payload, source) =>
          fire(eventName)((payload ?? {}) as JsonValue, source),
      })}
    </>
  );
}
