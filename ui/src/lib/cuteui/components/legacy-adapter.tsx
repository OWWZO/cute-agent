/* eslint-disable react-refresh/only-export-components */
import type { ReactNode } from 'react';
import { z, type ZodType } from 'zod/v4';
import type { ComponentView, RegisteredComponent } from '../registry';

interface LegacyRenderContext {
  props: Record<string, unknown>;
  renderNode: (node: unknown) => ReactNode;
  statementId: string;
}

interface LegacyComponentDefinition {
  name: string;
  description?: string;
  props: ZodType;
  component: (context: LegacyRenderContext) => ReactNode;
}

function LegacyView({
  definition,
  props,
  children,
}: {
  definition: LegacyComponentDefinition;
  props: Record<string, unknown>;
  children: ReactNode;
}) {
  return (
    <>
      {definition.component({
        props,
        renderNode: () => children,
        statementId: '',
      })}
    </>
  );
}

function CustomLegacyView({
  render,
  view,
}: {
  render: (view: ComponentView<Record<string, unknown>>) => ReactNode;
  view: ComponentView<Record<string, unknown>>;
}) {
  return <>{render(view)}</>;
}

/**
 * 复用旧组件库里不依赖 OpenUI 运行时上下文的纯 React 实现。
 * 子节点已经由 JS 链路渲染成 ReactNode，这里只补齐旧组件签名里的 renderNode。
 */
export function adaptLegacyComponent(
  input: unknown,
  options: {
    events?: string[];
    render?: (view: ComponentView<Record<string, unknown>>) => ReactNode;
    normalizeProps?: (props: Record<string, unknown>) => Record<string, unknown>;
  } = {},
): RegisteredComponent {
  const definition = input as LegacyComponentDefinition;
  const propsSchema =
    definition.props instanceof z.ZodObject &&
    Object.prototype.hasOwnProperty.call(definition.props.shape, 'children')
      ? definition.props.extend({ children: z.unknown().optional() })
      : definition.props;
  return {
    name: definition.name,
    description: definition.description ?? '',
    props: propsSchema,
    events: options.events ?? [],
    component: options.render
      ? (view) => <CustomLegacyView render={options.render!} view={view} />
      : ({ props, children }) => (
          <LegacyView
            definition={definition}
            props={options.normalizeProps ? options.normalizeProps(props) : props}
            children={children}
          />
        ),
  };
}
