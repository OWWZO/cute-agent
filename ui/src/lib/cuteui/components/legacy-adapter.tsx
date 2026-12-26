/* eslint-disable react-refresh/only-export-components */
import type { ReactNode } from 'react';
import type { ZodType } from 'zod/v4';
import type { ComponentView, RegisteredComponent } from '../registry';

interface LegacyRenderContext {
  props: Record<string, unknown>;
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
}: {
  definition: LegacyComponentDefinition;
  props: Record<string, unknown>;
}) {
  return (
    <>
      {definition.component({
        props,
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
 * 依赖 renderNode 的组件必须先改成显式 children 或数据 props，不在适配层兜底。
 */
export function adaptLegacyComponent(
  input: unknown,
  options: {
    events?: string[];
    description?: string;
    render?: (view: ComponentView<Record<string, unknown>>) => ReactNode;
    normalizeProps?: (props: Record<string, unknown>) => Record<string, unknown>;
  } = {},
): RegisteredComponent {
  const definition = input as LegacyComponentDefinition;
  return {
    name: definition.name,
    description: options.description ?? definition.description ?? '',
    props: definition.props,
    events: options.events ?? [],
    normalizeProps: options.normalizeProps,
    component: options.render
      ? (view) => <CustomLegacyView render={options.render!} view={view} />
      : ({ props }) => (
          <LegacyView
            definition={definition}
            props={options.normalizeProps ? options.normalizeProps(props) : props}
          />
        ),
  };
}
