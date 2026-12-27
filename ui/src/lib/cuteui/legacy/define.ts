import { createContext, type ReactNode } from "react";
import type { z } from "zod/v4";

/**
 * 旧组件定义的本地换源：原 @openuidev/react-lang defineComponent 只做登记，
 * cuteui 适配层只需要 name/description/props/component 四件套。
 * renderNode 在 JS 链路不存在（children 走 React children），给空实现兜底。
 */
export interface LegacyComponentContext<P> {
  props: P;
  renderNode: (node: unknown) => ReactNode;
  statementId: string;
}

export interface LegacyComponentDefinition<S extends z.ZodType = z.ZodType> {
  name: string;
  description?: string;
  props: S;
  component: (context: LegacyComponentContext<z.infer<S>>) => ReactNode;
}

export function defineComponent<S extends z.ZodType>(
  definition: LegacyComponentDefinition<S>,
): LegacyComponentDefinition<S> {
  return definition;
}

/** 表单名字上下文（原 react-lang 提供，本地等价实现）。 */
export const FormNameContext = createContext<string>("");
