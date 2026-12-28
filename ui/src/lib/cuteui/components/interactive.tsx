/* eslint-disable react-refresh/only-export-components */
import { Children, useEffect, useId, type ReactNode } from 'react';
import { Check, ChevronLeft, ChevronRight } from 'lucide-react';
import { z } from 'zod/v4';
import { Glyph } from '@/lib/cuteui/legacy/glyph';
import {
  defineComponent,
  type ComponentView,
  type RegisteredComponent,
} from '../registry';

const optionSchema = z.union([
  z.string(),
  z.object({
    value: z.string(),
    label: z.string(),
    description: z.string().optional(),
  }),
]);

/** 选择类选项：承接官方 ChipItem/OptionCard/CheckBoxItem/SwitchItem 的子项字段。 */
const choiceOptionSchema = z.union([
  z.string(),
  z.object({
    value: z.string(),
    label: z.string(),
    description: z.string().optional(),
    disabled: z.boolean().optional(),
    icon: z.string().optional(),
    name: z.string().optional(),
    defaultChecked: z.boolean().optional(),
  }),
]);

type OptionInput =
  | string
  | {
      value: string;
      label: string;
      description?: string;
      disabled?: boolean;
      icon?: string;
      name?: string;
      defaultChecked?: boolean;
    };

interface Choice {
  value: string;
  label: string;
  description?: string;
  disabled?: boolean;
  icon?: string;
  name?: string;
  defaultChecked?: boolean;
}

function ChoiceIcon({ icon }: { icon?: string }) {
  return icon ? <Glyph name={icon} size={14} /> : null;
}

function toChoices(options: readonly OptionInput[]): Choice[] {
  return options.map((option) =>
    typeof option === 'string'
      ? { value: option, label: option }
      : option,
  );
}

function Field({
  label,
  hint,
  children,
}: {
  label?: string;
  hint?: string;
  children: ReactNode;
}) {
  return (
    <div className="iui-field">
      {label ? <span className="iui-label">{label}</span> : null}
      {children}
      {hint ? <span className="iui-caption">{hint}</span> : null}
    </div>
  );
}

const FormControl = defineComponent({
  name: 'FormControl',
  description: '表单字段容器：标签 + 控件 + 可选说明',
  props: z.object({
    label: z.string().optional(),
    hint: z.string().optional(),
  }),
  component: ({ props, children }) => (
    <Field label={props.label} hint={props.hint}>
      {children}
    </Field>
  ),
});

export const SegmentedControl = defineComponent({
  name: 'SegmentedControl',
  description: '分段选择；options 为选项，点击触发 onChange({ value })',
  props: z.object({
    value: z.string().optional(),
    options: z.array(choiceOptionSchema),
    block: z.boolean().optional(),
  }),
  events: ['onChange'],
  component: ({ props, on }) => {
    const choices = toChoices(props.options);
    const value = props.value ?? choices[0]?.value ?? '';
    return (
      <div
        className={['iui-segmented', props.block ? 'iui-block' : '']
          .filter(Boolean)
          .join(' ')}
        role="radiogroup"
      >
        {choices.map((choice) => (
          <button
            key={choice.value}
            type="button"
            role="radio"
            aria-checked={choice.value === value}
            disabled={choice.disabled}
            className={choice.value === value ? 'is-selected' : undefined}
            onClick={() => on('onChange', { value: choice.value })}
          >
            <ChoiceIcon icon={choice.icon} />
            {choice.label}
          </button>
        ))}
      </div>
    );
  },
});

const radioGroupProps = z.object({
  value: z.string().optional(),
  options: z.array(choiceOptionSchema),
  label: z.string().optional(),
  variant: z.enum(['list', 'pills', 'chips', 'cards']).optional(),
});

function RadioGroupView({
  props,
  on,
}: ComponentView<z.infer<typeof radioGroupProps>>) {
  const name = useId();
  const choices = toChoices(props.options);
  const variant = props.variant ?? 'list';
  if (variant === 'chips') {
    return (
      <Field label={props.label}>
        <div className="cute-chip-row" role="radiogroup">
          {choices.map((choice) => {
            const active = choice.value === (props.value ?? '');
            return (
              <button
                key={choice.value}
                type="button"
                role="radio"
                aria-checked={active}
                disabled={choice.disabled}
                className={`cute-chip${active ? ' is-selected' : ''}`}
                onClick={() => on('onChange', { value: choice.value })}
              >
                <ChoiceIcon icon={choice.icon} />
                {choice.label}
              </button>
            );
          })}
        </div>
      </Field>
    );
  }
  return (
    <fieldset className={`iui-radio-group iui-radio-${variant}`}>
      {props.label ? <legend className="iui-label">{props.label}</legend> : null}
      <div>
        {choices.map((choice) => {
          const selected = choice.value === (props.value ?? '');
          return (
            <label
              key={choice.value}
              className={[
                variant === 'list' ? 'iui-check' : 'iui-choice',
                selected ? 'is-selected' : '',
                choice.disabled ? 'is-disabled' : '',
              ]
                .filter(Boolean)
                .join(' ')}
            >
              <input
                type="radio"
                name={choice.name ?? name}
                checked={selected}
                disabled={choice.disabled}
                onChange={() => on('onChange', { value: choice.value })}
              />
              <span className="iui-choice-text">
                <span>
                  <ChoiceIcon icon={choice.icon} />
                  {choice.label}
                </span>
                {choice.description ? (
                  <span className="iui-choice-description">{choice.description}</span>
                ) : null}
              </span>
            </label>
          );
        })}
      </div>
    </fieldset>
  );
}

const RadioGroup = defineComponent({
  name: 'RadioGroup',
  description: '单选组（列表式）；options 支持字符串或 {value,label,description,disabled,icon}，disabled 的选项灰掉不可选，icon 为 lucide 图标名；选择触发 onChange({ value })',
  props: radioGroupProps,
  catalogProps: z.object({
    value: z.string().optional(),
    options: z.array(choiceOptionSchema),
    label: z.string().optional(),
  }),
  events: ['onChange'],
  component: (view) => <RadioGroupView {...view} />,
});

function toggleChoice(selected: readonly string[], value: string): string[] {
  return selected.includes(value)
    ? selected.filter((item) => item !== value)
    : [...selected, value];
}

const CheckBoxGroup = defineComponent({
  name: 'CheckBoxGroup',
  description: '多选组；value 为已选值数组，未给 value 时用每项 defaultChecked 作初始勾选；options 每项可带 disabled（灰掉不可选）、icon（lucide 图标名）、name（透传到 onChange 的 names 与表单 name）；切换触发 onChange({ values, names })',
  props: z.object({
    value: z.array(z.string()).optional(),
    options: z.array(choiceOptionSchema),
    label: z.string().optional(),
    variant: z.enum(['list', 'chips', 'cards', 'switch']).optional(),
  }),
  events: ['onChange'],
  component: ({ props, on }) => {
    const choices = toChoices(props.options);
    const selected =
      props.value ??
      choices.filter((choice) => choice.defaultChecked).map((choice) => choice.value);
    const variant = props.variant ?? 'list';
    const emit = (values: string[]) => {
      const names = choices
        .filter((choice) => values.includes(choice.value) && choice.name)
        .map((choice) => choice.name as string);
      on('onChange', names.length ? { values, names } : { values });
    };
    if (variant === 'chips' || variant === 'cards') {
      const chips = variant === 'chips';
      return (
        <fieldset className="iui-radio-group">
          {props.label ? <legend className="iui-label">{props.label}</legend> : null}
          <div className={chips ? 'cute-chip-row' : 'cute-option-grid'}>
            {choices.map((choice) => {
              const active = selected.includes(choice.value);
              return (
                <button
                  key={choice.value}
                  type="button"
                  role="checkbox"
                  aria-checked={active}
                  disabled={choice.disabled}
                  className={chips ? `cute-chip${active ? ' is-selected' : ''}` : `cute-option-card${active ? ' is-selected' : ''}`}
                  onClick={() => emit(toggleChoice(selected, choice.value))}
                >
                  <span>
                    <ChoiceIcon icon={choice.icon} />
                    {choice.label}
                  </span>
                  {choice.description ? <span className="iui-choice-description">{choice.description}</span> : null}
                </button>
              );
            })}
          </div>
        </fieldset>
      );
    }
    return (
      <fieldset className="iui-radio-group">
        {props.label ? <legend className="iui-label">{props.label}</legend> : null}
        <div>
          {choices.map((choice) => (
            <label
              key={choice.value}
              className={`iui-check${choice.disabled ? ' is-disabled' : ''}`}
            >
              <input
                className={variant === 'switch' ? 'iui-switch-input' : undefined}
                type="checkbox"
                role={variant === 'switch' ? 'switch' : undefined}
                name={choice.name}
                checked={selected.includes(choice.value)}
                disabled={choice.disabled}
                onChange={() => emit(toggleChoice(selected, choice.value))}
              />
              <span className="iui-choice-text">
                <span>
                  <ChoiceIcon icon={choice.icon} />
                  {choice.label}
                </span>
                {choice.description ? <span className="iui-choice-description">{choice.description}</span> : null}
              </span>
            </label>
          ))}
        </div>
      </fieldset>
    );
  },
});

export function legacyChoiceComponent(variant: 'chips' | 'cards') {
  return ({ props, on }: ComponentView<Record<string, unknown>>) => {
    const multiple = props.multiple === true;
    const selected = Array.isArray(props.value)
      ? props.value.filter((value): value is string => typeof value === 'string')
      : typeof props.value === 'string' && props.value
        ? [props.value]
        : [];
    const options = Array.isArray(props.options) ? toChoices(props.options as OptionInput[]) : [];
    const chips = variant === 'chips';
    return (
      <Field label={typeof props.label === 'string' ? props.label : undefined}>
        <div
          className={chips ? 'cute-chip-row' : 'cute-option-grid'}
          role={multiple ? 'group' : 'radiogroup'}
        >
          {options.map((choice) => {
            const active = selected.includes(choice.value);
            return (
              <button
                key={choice.value}
                type="button"
                role={multiple ? 'checkbox' : 'radio'}
                aria-checked={active}
                disabled={choice.disabled}
                className={chips
                  ? `cute-chip${active ? ' is-selected' : ''}`
                  : `cute-option-card${active ? ' is-selected' : ''}`}
                onClick={() =>
                  on('onChange', {
                    value: multiple
                      ? toggleChoice(selected, choice.value)
                      : choice.value,
                  })
                }
              >
                <span>
                  <ChoiceIcon icon={choice.icon} />
                  {choice.label}
                </span>
                {!chips && choice.description ? (
                  <span className="iui-choice-description">{choice.description}</span>
                ) : null}
              </button>
            );
          })}
        </div>
      </Field>
    );
  };
}

const DATE = /^\d{4}-\d{2}-\d{2}$/;

const DatePicker = defineComponent({
  name: 'DatePicker',
  description: '日期选择；日期格式 YYYY-MM-DD，选择触发 onChange({ value })',
  props: z.object({
    value: z.string().optional(),
    label: z.string().optional(),
    min: z.string().optional(),
    max: z.string().optional(),
  }),
  events: ['onChange'],
  component: ({ props, on }) => (
    <Field label={props.label}>
      <input
        className="iui-input iui-date"
        type="date"
        value={props.value && DATE.test(props.value) ? props.value : ''}
        min={props.min && DATE.test(props.min) ? props.min : undefined}
        max={props.max && DATE.test(props.max) ? props.max : undefined}
        onChange={(event) => on('onChange', { value: event.target.value })}
      />
    </Field>
  ),
});

const Tabs = defineComponent({
  name: 'Tabs',
  description: '标签页；items 为标签，children 按顺序对应每个标签内容，切换触发 onChange({ value })',
  props: z.object({
    value: z.string().optional(),
    items: z.array(optionSchema),
  }),
  events: ['onChange'],
  checkChildren: (count, props) =>
    count === props.items.length
      ? []
      : [`children 数量(${count})与 items 数量(${props.items.length})不一致`],
  component: ({ props, children, on }) => {
    const items = toChoices(props.items);
    const value = props.value ?? items[0]?.value ?? '';
    const index = Math.max(0, items.findIndex((item) => item.value === value));
    const panels = Children.toArray(children);
    return (
      <div className="cute-tabs">
        <div className="cute-tab-list" role="tablist">
          {items.map((item) => (
            <button
              key={item.value}
              type="button"
              role="tab"
              aria-selected={item.value === value}
              className={item.value === value ? 'is-selected' : undefined}
              onClick={() => on('onChange', { value: item.value })}
            >
              {item.label}
            </button>
          ))}
        </div>
        <div className="cute-tab-panel" role="tabpanel">
          {panels[index] ?? null}
        </div>
      </div>
    );
  },
});

const Accordion = defineComponent({
  name: 'Accordion',
  description: '折叠面板；items 为标题，children 按顺序对应内容，value 为展开值数组',
  props: z.object({
    value: z.array(z.string()).optional(),
    items: z.array(optionSchema),
    multiple: z.boolean().optional(),
  }),
  events: ['onChange'],
  checkChildren: (count, props) =>
    count === props.items.length
      ? []
      : [`children 数量(${count})与 items 数量(${props.items.length})不一致`],
  component: ({ props, children, on }) => {
    const items = toChoices(props.items);
    const open = props.value ?? [];
    const panels = Children.toArray(children);
    return (
      <div className="cute-accordion">
        {items.map((item, index) => {
          const expanded = open.includes(item.value);
          return (
            <section key={item.value} className="cute-accordion-item">
              <button
                type="button"
                className="cute-accordion-trigger"
                aria-expanded={expanded}
                onClick={() => {
                  const next = expanded
                    ? open.filter((value) => value !== item.value)
                    : props.multiple
                      ? [...open, item.value]
                      : [item.value];
                  on('onChange', { value: next });
                }}
              >
                <span>{item.label}</span>
                <span aria-hidden>{expanded ? '−' : '+'}</span>
              </button>
              {expanded ? (
                <div className="cute-accordion-content">{panels[index] ?? null}</div>
              ) : null}
            </section>
          );
        })}
      </div>
    );
  },
});

/** Steps 容错：模型常写 steps、字符串数组、label/description、0 起 current，
 * 或把 onChange 说明误塞进 details；统一归一到 {items:[{title,details}],current}，
 * 避免整节点校验失败只剩空框。目录签名不变。 */
function cleanStepDetails(value: unknown): string | undefined {
  if (typeof value !== 'string') return undefined;
  const text = value.trim();
  if (!text || /onChange\s*\(/.test(text)) return undefined;
  return text;
}

function normalizeStepsProps(
  props: Record<string, unknown>,
): Record<string, unknown> {
  const rawItems = Array.isArray(props.items)
    ? props.items
    : Array.isArray(props.steps)
      ? props.steps
      : Array.isArray(props.options)
        ? props.options
        : [];
  const items = rawItems.map((item, index) => {
    if (typeof item === 'string' || typeof item === 'number') {
      return { title: String(item) };
    }
    if (item && typeof item === 'object') {
      const record = item as Record<string, unknown>;
      const title = [record.title, record.label, record.name, record.text, record.heading].find(
        (value) => typeof value === 'string' && value.trim(),
      );
      const details = cleanStepDetails(
        record.details ?? record.description ?? record.desc ?? record.subtitle ?? record.content,
      );
      return {
        title: typeof title === 'string' ? title : `步骤 ${index + 1}`,
        ...(details ? { details } : {}),
      };
    }
    return { title: `步骤 ${index + 1}` };
  });
  const rawCurrent = [props.current, props.active, props.value, props.step].find(
    (value) =>
      (typeof value === 'number' && Number.isFinite(value)) ||
      (typeof value === 'string' && value.trim() !== '' && Number.isFinite(Number(value))),
  );
  const current =
    rawCurrent === undefined ? 1 : Math.max(1, Math.floor(Number(rawCurrent)));
  return { items, current };
}
const Steps = defineComponent({
  name: 'Steps',
  description: '步骤条或多步向导；items 为 {title, details}，current 从 1 开始；提供等量 children 时显示当前步骤内容和翻页按钮，切换触发 onChange({ step })，step 从 1 开始',
  props: z.object({
    items: z.array(
      z.object({
        title: z.string(),
        details: z.string().optional(),
      }),
    ),
    current: z.number().optional(),
  }),
  events: ['onChange'],
  normalizeProps: normalizeStepsProps,
  // children 与 items 等量时是向导面板；不等量时当附加说明渲染在步骤条下方，
  // 不再整节点判 invalid（模型常塞一句说明文字当唯一 child）。
  checkChildren: () => [],
  component: ({ props, children, on }) => {
    const current = Math.min(
      props.items.length || 1,
      Math.max(1, Math.floor(props.current ?? 1)),
    );
    const panels = Children.toArray(children);
    if (props.items.length === 0) return <div>{panels}</div>;
    const hasPanels = panels.length > 0 && panels.length === props.items.length;
    return (
      <div className={hasPanels ? 'cute-wizard' : undefined}>
        <ol className={hasPanels ? 'cute-wizard-steps' : 'cute-steps'}>
          {props.items.map((item, index) => {
            const step = index + 1;
            const state = step < current ? 'done' : step === current ? 'current' : 'todo';
            return (
              <li
                key={`${step}-${item.title}`}
                className={hasPanels ? (step === current ? 'is-current' : step < current ? 'is-done' : undefined) : `cute-step is-${state}`}
              >
                {hasPanels ? (
                  <>
                    <span className="cute-wizard-step-index">
                      {state === 'done' ? <Check size={13} aria-hidden /> : step}
                    </span>
                    <span className="cute-wizard-step-text">
                      <span className="cute-wizard-step-title">{item.title}</span>
                      {item.details ? (
                        <small className="cute-wizard-step-details">{item.details}</small>
                      ) : null}
                    </span>
                  </>
                ) : (
                  <>
                    <span className="cute-step-index">
                      {state === 'done' ? <Check size={14} aria-hidden /> : step}
                    </span>
                    <span className="cute-step-text">
                      <strong>{item.title}</strong>
                      {item.details ? <span>{item.details}</span> : null}
                    </span>
                  </>
                )}
              </li>
            );
          })}
        </ol>
        {hasPanels ? (
          <>
            <div className="cute-wizard-panel">{panels[current - 1] ?? null}</div>
            <div className="cute-wizard-actions">
              <button
                type="button"
                className="iui-button iui-button-ghost iui-button-sm"
                disabled={current <= 1}
                onClick={() => on('onChange', { step: current - 1 })}
              >
                <ChevronLeft size={15} aria-hidden />
                上一步
              </button>
              <button
                type="button"
                className="iui-button iui-button-solid iui-button-sm"
                disabled={current >= props.items.length}
                onClick={() => on('onChange', { step: current + 1 })}
              >
                <ChevronRight size={15} aria-hidden />
                下一步
              </button>
            </div>
          </>
        ) : panels.length > 0 ? (
          <div className="cute-steps-extra">{panels}</div>
        ) : null}
      </div>
    );
  },
});

const modalProps = z.object({
  title: z.string(),
  open: z.boolean().optional(),
  size: z.enum(['sm', 'md', 'lg']).optional(),
  closeOnBackdrop: z.boolean().optional(),
});

function ModalView({
  props,
  children,
  on,
}: ComponentView<z.infer<typeof modalProps>>) {
  useEffect(() => {
    if (!props.open) return undefined;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') on('onClose', {});
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [props.open, on]);

  if (!props.open) return null;
  return (
    <div
      className="cute-modal-backdrop"
      onClick={(event) => {
        if (
          props.closeOnBackdrop !== false &&
          event.target === event.currentTarget
        ) {
          on('onClose', {});
        }
      }}
    >
      <div
        className={`cute-modal cute-modal-${props.size ?? 'md'}`}
        role="dialog"
        aria-modal="true"
        aria-label={props.title}
      >
        <div className="cute-modal-head">
          <strong>{props.title}</strong>
          <button
            type="button"
            className="cute-modal-close"
            aria-label="关闭"
            onClick={() => on('onClose', {})}
          >
            ×
          </button>
        </div>
        <div className="cute-modal-body">{children}</div>
      </div>
    </div>
  );
}

const Modal = defineComponent({
  name: 'Modal',
  description: '弹窗；open 为 true 时显示，关闭按钮、遮罩或 Escape 触发 onClose',
  props: modalProps,
  events: ['onClose'],
  component: (view) => <ModalView {...view} />,
});

const tableCell = z.union([z.string(), z.number()]);

const EditableTable = defineComponent({
  name: 'EditableTable',
  description: '可编辑表格；columns 为列定义，rows 为按 key 组织的行对象，编辑触发 onChange({ rows })',
  props: z.object({
    columns: z.array(
      z.object({
        key: z.string(),
        label: z.string(),
        type: z.enum(['text', 'number', 'date', 'url', 'select']).optional(),
        options: z.array(optionSchema).optional(),
        width: z.number().optional(),
      }),
    ),
    rows: z.array(z.record(z.string(), tableCell)).optional(),
  }),
  events: ['onChange'],
  component: ({ props, on }) => {
    const rows = props.rows ?? [];
    const update = (
      rowIndex: number,
      key: string,
      value: string | number,
    ) => {
      on('onChange', {
        rows: rows.map((row, index) =>
          index === rowIndex ? { ...row, [key]: value } : row,
        ),
      });
    };
    return (
      <div className="iui-table-scroll">
        <table className="iui-table cute-editable-table">
          <thead>
            <tr>
              {props.columns.map((column) => (
                <th key={column.key} style={{ width: column.width }}>
                  {column.label}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {rows.map((row, rowIndex) => (
              <tr key={rowIndex}>
                {props.columns.map((column) => {
                  const value = row[column.key] ?? '';
                  const type = column.type ?? 'text';
                  if (type === 'select') {
                    return (
                      <td key={column.key}>
                        <select
                          className="iui-input cute-table-input"
                          value={String(value)}
                          onChange={(event) =>
                            update(rowIndex, column.key, event.target.value)
                          }
                        >
                          {(column.options ?? []).map((option) => {
                            const choice = toChoices([option])[0];
                            return (
                              <option key={choice.value} value={choice.value}>
                                {choice.label}
                              </option>
                            );
                          })}
                        </select>
                      </td>
                    );
                  }
                  return (
                    <td key={column.key}>
                      <input
                        className="iui-input cute-table-input"
                        type={type === 'number' ? 'number' : type}
                        value={String(value)}
                        onChange={(event) => {
                          const next = event.target.value;
                          update(
                            rowIndex,
                            column.key,
                            type === 'number' && next !== ''
                              ? Number(next)
                              : next,
                          );
                        }}
                      />
                    </td>
                  );
                })}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    );
  },
});

const calloutProps = z.object({
  variant: z
    .enum(['info', 'success', 'warning', 'danger', 'neutral', 'quote'])
    .optional(),
  title: z.string().optional(),
  description: z.string().optional(),
  cite: z.string().optional(),
});

const Callout = defineComponent({
  name: 'Callout',
  description: '提示条；variant 控制语气，可带标题和说明；引用原文用 variant="quote" 并可用 cite 标出处',
  props: calloutProps,
  component: ({ props, children }) =>
    props.variant === 'quote' ? (
      <blockquote className="iui-quote">
        <p>{props.description ?? props.title ?? ''}</p>
        {children}
        {props.cite ? <cite>{props.cite}</cite> : null}
      </blockquote>
    ) : (
      <div className={`openui-callout is-${props.variant ?? 'neutral'}`} role="note">
        {props.title ? <strong>{props.title}</strong> : null}
        {props.description ? <span>{props.description}</span> : null}
        {children}
        {props.cite ? <span>{props.cite}</span> : null}
      </div>
    ),
});

const Separator = defineComponent({
  name: 'Separator',
  description: '分隔线；orientation 为 horizontal 或 vertical',
  props: z.object({
    orientation: z.enum(['horizontal', 'vertical']).optional(),
  }),
  component: ({ props }) =>
    props.orientation === 'vertical' ? (
      <span className="cute-separator-vertical" role="separator" aria-orientation="vertical" />
    ) : (
      <hr className="iui-divider" />
    ),
});

export const interactiveComponents: RegisteredComponent[] = [
  FormControl,
  RadioGroup,
  CheckBoxGroup,
  DatePicker,
  Tabs,
  Accordion,
  Steps,
  Modal,
  EditableTable,
  Callout,
  Separator,
];
