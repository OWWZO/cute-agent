import { Fragment, cloneElement, isValidElement, type CSSProperties, type ReactElement, type ReactNode } from 'react';
import { z, type ZodType } from 'zod/v4';

/** 注册层传给组件实现的东西：校验后的 props、children、以及事件回发函数 */
export interface ComponentView<P> {
  props: P;
  children: ReactNode;
  /** 触发某个事件（如 'onClick'），payload 会送回沙箱里的 handler */
  on: (
    eventName: string,
    payload?: unknown,
    source?: 'user' | 'synthetic',
  ) => void;
  /** 入场动画错峰序号（宿主内部用）：有值时给根元素补 cute-node-enter。 */
  enterIndex?: number;
}

export interface DefineComponentOptions<P extends Record<string, unknown>> {
  name: string;
  description: string;
  props: z.ZodType<P>;
  /** 声明该组件会触发的事件名，如 ['onClick']；提示词与校验共用 */
  events?: string[];
  /** 可选的结构校验：children 数量不满足契约时返回问题描述 */
  checkChildren?: (childCount: number, props: P) => string[];
  /** 可选的安全属性归一化：在校验与渲染前修正常见但等价的写法 */
  normalizeProps?: (props: Record<string, unknown>) => Record<string, unknown>;
  /** 组件目录分组；同一批移植的组件共用，缺省归入「其他」 */
  group?: string;
  /** 目录签名专用 props：只影响提示词/目录公布的签名，不影响校验与渲染（隐藏内部 variant 用） */
  catalogProps?: z.ZodType;
  component: (view: ComponentView<P>) => ReactNode;
}

export interface RegisteredComponent {
  name: string;
  description: string;
  props: z.ZodType;
  events: string[];
  normalizeProps?: (props: Record<string, unknown>) => Record<string, unknown>;
  checkChildren?: (childCount: number, props: Record<string, unknown>) => string[];
  /** 组件目录分组；缺省归入「其他」 */
  group?: string;
  catalogProps?: z.ZodType;
  component: (view: ComponentView<Record<string, unknown>>) => ReactNode;
}

export function defineComponent<P extends Record<string, unknown>>(
  options: DefineComponentOptions<P>,
): RegisteredComponent {
  return {
    name: options.name,
    description: options.description,
    props: options.props,
    events: options.events ?? [],
    normalizeProps: options.normalizeProps,
    checkChildren: options.checkChildren
      ? (childCount, props) =>
          options.checkChildren!(childCount, props as P)
      : undefined,
    group: options.group,
    catalogProps: options.catalogProps,
    component: (view) => {
      const node = options.component(view as ComponentView<P>);
      const enterIndex = (view as ComponentView<P>).enterIndex;
      if (enterIndex === undefined || !isValidElement(node) || node.type === Fragment) {
        return node;
      }
      const element = node as ReactElement<{ className?: string; style?: CSSProperties }>;
      return cloneElement(element, {
        className: element.props.className
          ? `${element.props.className} cute-node-enter`
          : 'cute-node-enter',
        style: {
          ...element.props.style,
          '--cute-enter-index': String(enterIndex),
        } as CSSProperties,
      });
    },
  };
}

/** 给一批组件统一打上目录分组，避免逐个组件重复声明 */
export function withGroup(
  group: string,
  components: RegisteredComponent[],
): RegisteredComponent[] {
  return components.map((component) => ({ ...component, group }));
}

export type ValidateResult =
  | { ok: true; value: Record<string, unknown> }
  | { ok: false; issues: string[] };

/** 组件注册表：既是渲染时的查找表，也是提示词组件目录的唯一数据源。 */
export const VALIDATE_CACHE_LIMIT = 512;

/** props 的稳定序列化（键排序）；含函数/循环引用等不可序列化值时返回 null 跳过缓存。 */
function stablePropsKey(value: unknown, depth = 0): string | null {
  if (value === null || typeof value === 'number' || typeof value === 'boolean') {
    return JSON.stringify(value);
  }
  if (typeof value === 'string') return JSON.stringify(value);
  if (Array.isArray(value)) {
    if (depth > 12) return null;
    const parts: string[] = [];
    for (const item of value) {
      const part = stablePropsKey(item, depth + 1);
      if (part === null) return null;
      parts.push(part);
    }
    return `[${parts.join(',')}]`;
  }
  if (typeof value === 'object') {
    if (depth > 12) return null;
    const entries = Object.entries(value as Record<string, unknown>)
      .filter(([, item]) => item !== undefined)
      .sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0));
    const parts: string[] = [];
    for (const [key, item] of entries) {
      const part = stablePropsKey(item, depth + 1);
      if (part === null) return null;
      parts.push(`${JSON.stringify(key)}:${part}`);
    }
    return `{${parts.join(',')}}`;
  }
  return null;
}

export class ComponentRegistry {
  private components = new Map<string, RegisteredComponent>();
  private aliases = new Map<string, RegisteredComponent>();
  /**
   * 校验结果 LRU 缓存：流式每帧整树替换，未变化节点的 props 内容相同，
   * 命中缓存就不用每帧对全树跑 Zod。有上限，防长会话泄漏。
   */
  private validateCache = new Map<string, ValidateResult>();

  register(component: RegisteredComponent): this {
    if (this.components.has(component.name)) {
      throw new Error(`组件重复注册: ${component.name}`);
    }
    if (this.aliases.has(component.name)) {
      throw new Error(`组件名与别名冲突: ${component.name}`);
    }
    this.components.set(component.name, component);
    return this;
  }

  /**
   * 注册只用于渲染历史消息的隐藏别名：不进入组件目录和模型提示词，
   * 但沙箱与视图树可以按旧标签名解析到新组件。
   */
  registerAlias(
    alias: string,
    target: RegisteredComponent,
    options: {
      normalizeProps?: (props: Record<string, unknown>) => Record<string, unknown>;
      component?: RegisteredComponent['component'];
      props?: ZodType;
    } = {},
  ): this {
    if (this.components.has(alias) || this.aliases.has(alias)) {
      throw new Error(`组件重复注册: ${alias}`);
    }
    const normalizeProps = options.normalizeProps
      ? (props: Record<string, unknown>) =>
          target.normalizeProps
            ? target.normalizeProps(options.normalizeProps!(props))
            : options.normalizeProps!(props)
      : target.normalizeProps;
    this.aliases.set(alias, {
      ...target,
      name: alias,
      props: options.props ?? target.props,
      normalizeProps,
      component: options.component ?? target.component,
    });
    return this;
  }

  get(name: string): RegisteredComponent | undefined {
    return this.components.get(name) ?? this.aliases.get(name);
  }

  has(name: string): boolean {
    return this.components.has(name) || this.aliases.has(name);
  }

  names(): string[] {
    return [...this.components.keys()];
  }

  aliasNames(): string[] {
    return [...this.aliases.keys()];
  }

  list(): RegisteredComponent[] {
    return [...this.components.values()];
  }

  validate(name: string, props: Record<string, unknown>): ValidateResult {
    const component = this.get(name);
    if (!component) {
      return { ok: false, issues: [`未知组件: ${name}`] };
    }
    const propsKey = stablePropsKey(props);
    const cacheKey = propsKey === null ? null : `${name}\0${propsKey}`;
    if (cacheKey !== null) {
      const hit = this.validateCache.get(cacheKey);
      if (hit) {
        // LRU：命中挪到队尾。
        this.validateCache.delete(cacheKey);
        this.validateCache.set(cacheKey, hit);
        return hit;
      }
    }
    const normalized = component.normalizeProps ? component.normalizeProps(props) : props;
    const parsed = component.props.safeParse(normalized);
    const result: ValidateResult = parsed.success
      ? { ok: true, value: parsed.data as Record<string, unknown> }
      : {
          ok: false,
          issues: parsed.error.issues.map(
            (issue) => `${issue.path.join('.') || '(root)'}: ${issue.message}`,
          ),
        };
    if (cacheKey !== null) {
      this.validateCache.set(cacheKey, result);
      while (this.validateCache.size > VALIDATE_CACHE_LIMIT) {
        const oldest = this.validateCache.keys().next().value;
        if (oldest === undefined) break;
        this.validateCache.delete(oldest);
      }
    }
    return result;
  }

  get validateCacheSize(): number {
    return this.validateCache.size;
  }
}

function jsonTypeOf(schema: Record<string, unknown>, depth = 0): string {
  if (Array.isArray(schema.enum)) {
    return schema.enum.map((value) => JSON.stringify(value)).join(' | ');
  }
  if (typeof schema.const === 'string' || typeof schema.const === 'number') {
    return JSON.stringify(schema.const);
  }
  if (schema.anyOf || schema.oneOf) {
    const variants = (schema.anyOf ?? schema.oneOf) as Record<string, unknown>[];
    return variants.map((variant) => jsonTypeOf(variant, depth)).join(' | ');
  }
  const type = schema.type;
  if (Array.isArray(type)) return type.join(' | ');
  if (type === 'array') {
    const items = schema.items as Record<string, unknown> | undefined;
    if (!items || depth >= 3) return 'array';
    return `array<${jsonTypeOf(items, depth + 1)}>`;
  }
  if (type === 'object') {
    const properties = schema.properties as Record<string, Record<string, unknown>> | undefined;
    if (properties && depth < 4) {
      const required = new Set<string>((schema.required as string[] | undefined) ?? []);
      const fields = Object.entries(properties).map(
        ([key, value]) => `${key}${required.has(key) ? '' : '?'}: ${jsonTypeOf(value, depth + 1)}`,
      );
      if (fields.length > 0) return `{ ${fields.join(', ')} }`;
    }
    const additional = schema.additionalProperties as Record<string, unknown> | undefined;
    if (additional && typeof additional === 'object' && depth < 4) {
      return `Record<string, ${jsonTypeOf(additional, depth + 1)}>`;
    }
    return 'object';
  }
  if (typeof type === 'string') return type;
  return 'any';
}

/** 把 Zod schema 转成提示词里的一行签名，如：`MetricCard(title: string, value: string, delta?: number)` */
export function formatComponentSignature(component: RegisteredComponent): string {
  const jsonSchema = z.toJSONSchema(component.catalogProps ?? component.props, { io: 'input' }) as Record<string, unknown>;
  const properties = (jsonSchema.properties ?? {}) as Record<string, Record<string, unknown>>;
  const required = new Set<string>((jsonSchema.required as string[] | undefined) ?? []);
  const args = Object.entries(properties).map(
    ([key, schema]) => `${key}${required.has(key) ? '' : '?'}: ${jsonTypeOf(schema)}`,
  ).filter((signature) => !signature.startsWith('children'));
  const events = component.events.length > 0 ? `；事件: ${component.events.join(', ')}` : '';
  return `${component.name}(${args.join(', ')}) — ${component.description}${events}`;
}

export function buildComponentCatalog(registry: ComponentRegistry): string {
  return registry
    .list()
    .map((component) => formatComponentSignature(component))
    .join('\n');
}

/** 组件签名，去掉描述，供组件索引这类紧凑目录使用 */
export function compactComponentSignature(component: RegisteredComponent): string {
  return formatComponentSignature(component).split(' — ')[0];
}

/**
 * 名单里的一句用途：取描述的第一个分句并限长。
 * 描述原文是给完整契约看的（带 props 细节和事件形状），名单只需要能选对组件。
 */
export function shortComponentPurpose(component: RegisteredComponent): string {
  let purpose = component.description.split(/[；。：:;.]/)[0].trim();
  if (purpose.length > 32) {
    const cut = purpose.slice(0, 32);
    const boundary = Math.max(
      cut.lastIndexOf(' '),
      cut.lastIndexOf('，'),
      cut.lastIndexOf(','),
    );
    purpose = (boundary > 10 ? cut.slice(0, boundary) : cut).trim();
  }
  // 截断会留下悬空的介词/冠词和半截括号，名单里看着像没写完，逐个剥掉。
  let previous = '';
  while (purpose !== previous) {
    previous = purpose;
    purpose = purpose
      .replace(/\s*\([^)]*$/, '')
      .replace(/[\s,，、;；:：]+$/, '')
      .replace(/\s+(e|a|an|the|for|with|in|of|or|and|to|by|new)$/i, '')
      .trim();
  }
  return purpose;
}

/**
 * 扩展组件名单：一组一行，只有名字 + 一句用途，没有参数。
 * 常驻进系统提示词，让模型开局就知道有哪些零件；参数仍按需用
 * get_ui_components 按名字一次批量查，不把完整目录塞进每一轮对话。
 */
export function buildExtensionRoster(
  registry: ComponentRegistry,
  residentNames: ReadonlySet<string>,
): string {
  const lines: string[] = [];
  for (const [group, components] of groupComponents(registry)) {
    const extension = components.filter((component) => !residentNames.has(component.name));
    if (extension.length === 0) continue;
    const entries = extension.map((component) => {
      const purpose = shortComponentPurpose(component);
      return purpose ? `${component.name} ${purpose}` : component.name;
    });
    lines.push(`${group}：${entries.join('、')}`);
  }
  return lines.join('\n');
}

/** 按目录分组，保持注册顺序 */
export function groupComponents(
  registry: ComponentRegistry,
): Map<string, RegisteredComponent[]> {
  const groups = new Map<string, RegisteredComponent[]>();
  for (const component of registry.list()) {
    const name = component.group ?? '其他';
    const list = groups.get(name);
    if (list) list.push(component);
    else groups.set(name, [component]);
  }
  return groups;
}
