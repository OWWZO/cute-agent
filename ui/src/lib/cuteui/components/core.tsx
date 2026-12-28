/* eslint-disable react-refresh/only-export-components */
import { Children, useEffect, useRef, useState, type CSSProperties, type ReactElement } from 'react';
import { Glyph } from '@/lib/cuteui/legacy/glyph';
import { z } from 'zod/v4';
import { ComponentRegistry, defineComponent } from '../registry';

const alignMap: Record<string, CSSProperties['alignItems']> = {
  start: 'flex-start',
  center: 'center',
  end: 'flex-end',
  stretch: 'stretch',
};
const justifyMap: Record<string, CSSProperties['justifyContent']> = {
  start: 'flex-start',
  center: 'center',
  end: 'flex-end',
  between: 'space-between',
};

const Stack = defineComponent({
  name: 'Stack',
  description: '纵向布局容器；gap 为子元素间距（px）',
  props: z.object({
    gap: z.number().optional(),
    align: z.enum(['start', 'center', 'end', 'stretch']).optional(),
  }),
  component: ({ props, children }) => (
    <div
      className="iui-col"
      style={{ gap: props.gap ?? 8, alignItems: props.align ? alignMap[props.align] : undefined }}
    >
      {children}
    </div>
  ),
});

const Row = defineComponent({
  name: 'Row',
  description: '横向布局容器；gap 为间距（px）',
  props: z.object({
    gap: z.number().optional(),
    align: z.enum(['start', 'center', 'end', 'stretch']).optional(),
    justify: z.enum(['start', 'center', 'end', 'between']).optional(),
  }),
  component: ({ props, children }) => (
    <div
      className="iui-row"
      style={{
        gap: props.gap ?? 8,
        alignItems: props.align ? alignMap[props.align] : undefined,
        justifyContent: props.justify ? justifyMap[props.justify] : undefined,
      }}
    >
      {children}
    </div>
  ),
});

const Grid = defineComponent({
  name: 'Grid',
  description: '网格布局；columns 为列数（默认 2），gap 为间距（px）',
  props: z.object({
    columns: z.number().optional(),
    gap: z.number().optional(),
  }),
  component: ({ props, children }) => {
    const columns = Math.min(12, Math.max(1, Math.round(props.columns ?? 2)));
    return (
      <div
        className="iui-grid"
        style={{ gap: props.gap ?? 12, gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))` }}
      >
        {children}
      </div>
    );
  },
});

const Card = defineComponent({
  name: 'Card',
  description: '带边框的面板容器',
  props: z.object({
    padding: z.number().optional(),
    gap: z.number().optional(),
  }),
  component: ({ props, children }) => {
    const hasContent = Array.isArray(children) ? children.length > 0 : Boolean(children);
    if (!hasContent) return null;
    return (
      <section className="iui-card" style={{ padding: props.padding, gap: props.gap }}>
        {children}
      </section>
    );
  },
});

const Text = defineComponent({
  name: 'Text',
  description: '正文文字',
  props: z.object({
    size: z.enum(['xs', 'sm', 'md', 'lg']).optional(),
    weight: z.enum(['normal', 'medium', 'semibold']).optional(),
    tone: z.enum(['default', 'muted']).optional(),
  }),
  component: ({ props, children }) => (
    <p
      className={[
        'iui-text',
        props.size && props.size !== 'md' ? `iui-text-${props.size}` : '',
        props.weight ? `iui-weight-${props.weight}` : '',
        props.tone === 'muted' ? 'iui-text-muted' : '',
      ]
        .filter(Boolean)
        .join(' ')}
    >
      {children}
    </p>
  ),
});

const Heading = defineComponent({
  name: 'Heading',
  description: '标题；level 1–4（默认 3），subtitle 为可选副标题行',
  props: z.object({
    level: z.number().min(1).max(4).optional(),
    subtitle: z.string().optional(),
  }),
  component: ({ props, children }) => {
    const level = props.level ?? 3;
    return (
      <div>
        <div
          role="heading"
          aria-level={level}
          className={`iui-title iui-title-${level <= 2 ? 'lg' : 'md'}`}
        >
          {children}
        </div>
        {props.subtitle ? (
          <div className="iui-text iui-text-sm iui-text-muted">{props.subtitle}</div>
        ) : null}
      </div>
    );
  },
});

const Button = defineComponent({
  name: 'Button',
  description: '按钮；文字可写 children 或 label（无 children 时 label 显示为按钮文字，动态 label 同样生效），icon 可选 lucide 图标名，只有 icon 时 label 作为无障碍名称；点击触发 onClick',
  props: z.object({
    variant: z.enum(['solid', 'outline', 'soft', 'ghost']).optional(),
    color: z.enum(['primary', 'danger', 'success']).optional(),
    size: z.enum(['sm', 'md', 'lg']).optional(),
    disabled: z.boolean().optional(),
    icon: z.string().optional(),
    label: z.string().optional(),
  }),
  events: ['onClick'],
  component: ({ props, children, on }) => {
    // ViewTree 恒传 children 数组（无子节点时为 []），不能用 ?? 回退 label，
    // 否则 label-only 按钮只剩一个无文字的黑圆。
    const hasChildren = Children.count(children) > 0;
    const iconOnly = !!props.icon && !hasChildren;
    const label = hasChildren ? children : props.label;
    const empty = !iconOnly && !hasChildren && !props.label;
    return (
      <button
        type="button"
        className={
          iconOnly
            ? `iui-icon-button iui-icon-button-${props.variant ?? 'outline'}`
            : [
                'iui-button',
                `iui-button-${props.variant ?? 'solid'}`,
                props.color && props.color !== 'primary' ? `iui-button-${props.color}` : '',
                `iui-button-${props.size ?? 'md'}`,
              ]
                .filter(Boolean)
                .join(' ')
        }
        aria-label={iconOnly ? props.label ?? props.icon : empty ? '按钮' : undefined}
        title={iconOnly ? props.label : undefined}
        disabled={props.disabled}
        onClick={() => on('onClick', {})}
      >
        {props.icon ? <Glyph name={props.icon} size={props.size === 'sm' ? 14 : 16} /> : null}
        {iconOnly ? null : empty ? '按钮' : label}
      </button>
    );
  },
});

const fieldLabel = (label: string | undefined, content: ReactElement) =>
  label ? (
    <label className="iui-field">
      <span className="iui-label">{label}</span>
      {content}
    </label>
  ) : (
    content
  );

interface ControlledTextFieldProps {
  value: string;
  onChange: (value: string) => void;
  placeholder?: string;
  inputMode?: 'decimal';
  rows?: number;
  multiline?: boolean;
}

function ControlledTextField({
  value,
  onChange,
  placeholder,
  inputMode,
  rows,
  multiline = false,
}: ControlledTextFieldProps) {
  const [draft, setDraft] = useState<string | null>(null);
  const composingRef = useRef(false);
  const lastPropRef = useRef(value);
  const lastSentRef = useRef(value);

  useEffect(() => {
    if (lastPropRef.current === value) return;
    lastPropRef.current = value;
    lastSentRef.current = value;
    if (!composingRef.current) setDraft(null);
  }, [value]);

  const emit = (next: string) => {
    if (next === lastSentRef.current) return;
    lastSentRef.current = next;
    onChange(next);
  };

  const finishComposition = (next: string) => {
    composingRef.current = false;
    setDraft(next);
    emit(next);
  };

  const shared = {
    className: multiline ? 'iui-input iui-textarea' : 'iui-input',
    value: draft ?? value,
    placeholder,
    onCompositionStart: (event: { currentTarget: { value: string } }) => {
      composingRef.current = true;
      setDraft(event.currentTarget.value);
    },
    onCompositionEnd: (event: { currentTarget: { value: string } }) => {
      lastPropRef.current = value;
      finishComposition(event.currentTarget.value);
    },
    onBlur: (event: { currentTarget: { value: string } }) => {
      if (composingRef.current) finishComposition(event.currentTarget.value);
    },
  };

  if (multiline) {
    return (
      <textarea
        {...shared}
        rows={rows}
        onChange={(event) => {
          const next = event.target.value;
          setDraft(next);
          if (!composingRef.current) emit(next);
        }}
      />
    );
  }

  return (
    <input
      {...shared}
      type="text"
      inputMode={inputMode}
      onChange={(event) => {
        const next = event.target.value;
        setDraft(next);
        if (!composingRef.current) emit(next);
      }}
    />
  );
}

const Input = defineComponent({
  name: 'Input',
  description: '单行输入框；输入触发 onChange({ value })',
  props: z.object({
    value: z.union([z.string(), z.number()]).optional(),
    label: z.string().optional(),
    placeholder: z.string().optional(),
    type: z.enum(['text', 'number']).optional(),
  }),
  events: ['onChange'],
  component: ({ props, on }) =>
    fieldLabel(
      props.label,
      <ControlledTextField
        value={props.value === undefined || props.value === null ? '' : String(props.value)}
        inputMode={props.type === 'number' ? 'decimal' : undefined}
        placeholder={props.placeholder}
        onChange={(text) => {
          if (props.type === 'number') {
            const parsed = Number(text.replace(/,/g, ''));
            on('onChange', { value: text.trim() === '' ? null : Number.isFinite(parsed) ? parsed : text });
          } else {
            on('onChange', { value: text });
          }
        }}
      />,
    ),
});

const Textarea = defineComponent({
  name: 'Textarea',
  description: '多行输入框；输入触发 onChange({ value })',
  props: z.object({
    value: z.string().optional(),
    label: z.string().optional(),
    placeholder: z.string().optional(),
    rows: z.number().optional(),
  }),
  events: ['onChange'],
  component: ({ props, on }) =>
    fieldLabel(
      props.label,
      <ControlledTextField
        multiline
        value={props.value ?? ''}
        rows={Math.min(20, Math.max(2, Math.round(props.rows ?? 3)))}
        placeholder={props.placeholder}
        onChange={(value) => on('onChange', { value })}
      />,
    ),
});

const optionSchema = z.union([
  z.string(),
  z.object({
    value: z.string(),
    label: z.string(),
    disabled: z.boolean().optional(),
  }),
]);

const Select = defineComponent({
  name: 'Select',
  description: '下拉选择；options 为字符串数组或 {value,label,disabled} 数组，disabled 的选项灰掉不可选；选择触发 onChange({ value })',
  props: z.object({
    value: z.string().optional(),
    options: z.array(optionSchema),
    label: z.string().optional(),
    placeholder: z.string().optional(),
  }),
  events: ['onChange'],
  component: ({ props, on }) => {
    const choices = props.options.map((option) =>
      typeof option === 'string' ? { value: option, label: option } : option,
    );
    const value = props.value ?? '';
    return fieldLabel(
      props.label,
      <select
        className="iui-input iui-select"
        value={value}
        onChange={(event) => on('onChange', { value: event.target.value })}
      >
        {props.placeholder && (
          <option value="" disabled>
            {props.placeholder}
          </option>
        )}
        {choices.map((choice) => (
          <option key={choice.value} value={choice.value} disabled={choice.disabled}>
            {choice.label}
          </option>
        ))}
      </select>,
    );
  },
});

const Slider = defineComponent({
  name: 'Slider',
  description: '滑杆；拖动触发 onChange({ value })',
  props: z.object({
    value: z.number().optional(),
    min: z.number().optional(),
    max: z.number().optional(),
    step: z.number().optional(),
    label: z.string().optional(),
    unit: z.string().optional(),
  }),
  events: ['onChange'],
  component: ({ props, on }) => {
    const min = props.min ?? 0;
    const max = props.max ?? 100;
    const value = props.value ?? min;
    return (
      <div className="iui-slider">
        {(props.label || props.unit) && (
          <div className="iui-slider-head">
            <label>{props.label}</label>
            <output>
              {value}
              {props.unit ?? ''}
            </output>
          </div>
        )}
        <input
          className="iui-range"
          type="range"
          min={min}
          max={max}
          step={props.step ?? 1}
          value={value}
          onChange={(event) => on('onChange', { value: Number(event.target.value) })}
        />
      </div>
    );
  },
});

const Switch = defineComponent({
  name: 'Switch',
  description: '开关；切换触发 onChange({ checked })',
  props: z.object({ checked: z.boolean().optional(), label: z.string().optional() }),
  events: ['onChange'],
  component: ({ props, on }) => (
    <label className="iui-check iui-switch">
      <input
        className="iui-switch-input"
        type="checkbox"
        role="switch"
        checked={props.checked === true}
        onChange={(event) => on('onChange', { checked: event.target.checked })}
      />
      <span>{props.label ?? ''}</span>
    </label>
  ),
});

const Checkbox = defineComponent({
  name: 'Checkbox',
  description: '复选框；勾选触发 onChange({ checked })',
  props: z.object({ checked: z.boolean().optional(), label: z.string().optional() }),
  events: ['onChange'],
  component: ({ props, on }) => (
    <label className="iui-check">
      <input
        type="checkbox"
        checked={props.checked === true}
        onChange={(event) => on('onChange', { checked: event.target.checked })}
      />
      <span>{props.label ?? ''}</span>
    </label>
  ),
});

const metricCardProps = z.object({
  title: z.string().optional(),
  value: z.union([z.string(), z.number()]),
  delta: z.number().optional(),
  unit: z.string().optional(),
  subtext: z.string().optional(),
  previousValue: z.string().optional(),
  trend: z
    .object({ direction: z.enum(['up', 'down']), value: z.number() })
    .optional(),
  // 隐藏变体：旧 MetricIndicator 回放注入，inline 单行 / strikethrough 带旧值删除线，
  // 不进公开签名（catalogProps），模型只写卡片形态。
  variant: z.enum(['inline', 'strikethrough']).optional(),
});

const MetricCard = defineComponent({
  name: 'MetricCard',
  description: '数据指标卡：标题 + 数值 + 可选涨跌',
  props: metricCardProps,
  catalogProps: metricCardProps.omit({ variant: true }),
  component: ({ props }) => {
    const trend = props.trend ? (
      <span
        style={{
          color: props.trend.direction === 'up' ? 'var(--apple-success-text)' : 'var(--iui-danger)',
          fontSize: 12.5,
          fontWeight: 600,
        }}
      >
        {props.trend.direction === 'up' ? '↑' : '↓'} {props.trend.value}%
      </span>
    ) : null;
    if (props.variant === 'inline') {
      return (
        <span style={{ display: 'inline-flex', flexWrap: 'wrap', alignItems: 'baseline', gap: 8, minWidth: 0, maxWidth: '100%' }}>
          <span style={{ fontSize: 20, fontWeight: 700 }}>
            {props.value}
            {props.unit ?? ''}
          </span>
          {trend}
          {props.subtext ? (
            <span style={{ color: 'var(--apple-label-2)', fontSize: 12.5 }}>
              {props.subtext}
            </span>
          ) : null}
        </span>
      );
    }
    if (props.variant === 'strikethrough' || (!props.title && (props.previousValue || props.trend))) {
      return (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 2 }}>
          <span style={{ display: 'inline-flex', flexWrap: 'wrap', alignItems: 'baseline', gap: 8, minWidth: 0, maxWidth: '100%' }}>
            <span style={{ fontSize: 24, fontWeight: 700 }}>
              {props.value}
              {props.unit ?? ''}
            </span>
            {props.previousValue ? (
              <span
                style={{
                  color: 'var(--apple-label-2)',
                  fontSize: 15,
                  textDecoration: 'line-through',
                }}
              >
                {props.previousValue}
              </span>
            ) : null}
            {trend}
          </span>
          {props.subtext ? (
            <span style={{ color: 'var(--apple-label-2)', fontSize: 12.5 }}>
              {props.subtext}
            </span>
          ) : null}
        </div>
      );
    }
    return (
      <section className="iui-card">
        {props.title ? <div className="iui-text iui-text-sm">{props.title}</div> : null}
        <div className="iui-title iui-title-2xl">
          {props.value}
          {props.unit ?? ''}
        </div>
        {props.delta !== undefined && (
          <div className="iui-caption" style={{ color: props.delta >= 0 ? 'var(--iui-success)' : 'var(--iui-danger)' }}>
            {props.delta >= 0 ? '+' : ''}
            {props.delta}%
          </div>
        )}
        {props.delta === undefined ||
        !props.trend ||
        Math.abs(props.delta) !== Math.abs(props.trend.value)
          ? trend
          : null}
        {props.subtext ? <div className="iui-caption">{props.subtext}</div> : null}
      </section>
    );
  },
});

const Table = defineComponent({
  name: 'Table',
  description:
    '表格；columns 为表头，rows 为二维单元格数组；点击某行触发 onItemClick({ index, row })',
  props: z.object({
    columns: z.array(z.string()),
    rows: z.array(z.array(z.union([z.string(), z.number()]))),
  }),
  events: ['onItemClick'],
  component: ({ props, on }) => (
    <div className="iui-table-scroll">
      <table className="iui-table">
        <thead>
          <tr>
            {props.columns.map((column, index) => (
              <th key={index}>{column}</th>
            ))}
          </tr>
        </thead>
        <tbody>
          {props.rows.map((row, rowIndex) => (
            <tr
              key={rowIndex}
              onClick={() => on('onItemClick', { index: rowIndex, row })}
            >
              {row.map((cell, cellIndex) => (
                <td key={cellIndex} className={typeof cell === 'number' ? 'is-numeric' : undefined}>{cell}</td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  ),
});

export const coreRegistry = new ComponentRegistry()
  .register(Stack)
  .register(Row)
  .register(Grid)
  .register(Card)
  .register(Text)
  .register(Heading)
  .register(Button)
  .register(Input)
  .register(Textarea)
  .register(Select)
  .register(Slider)
  .register(Switch)
  .register(Checkbox)
  .register(MetricCard)
  .register(Table);

/** 与注册表保持一致的沙箱标签名列表（传给 QuickJS 沙箱） */
export const CORE_TAGS = coreRegistry.names();
