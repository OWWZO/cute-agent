/* eslint-disable react-refresh/only-export-components */
import {
  Component,
  type ReactNode,
  useEffect,
  useRef,
  useState,
} from 'react';
import { createRoot } from 'react-dom/client';
import { z } from 'zod/v4';
import '@/lib/openui/disableDevtools';
import '@/global.css';
import './cuteui.css';
import { loadOpenUiStyles } from '@/lib/openui/loadOpenUiStyles';
import { ViewTree } from '@/components/cuteui/ViewTree';
import { componentRegistry } from './component-registry';
import type { JsonValue, ViewNode } from './protocol';
import type { RegisteredComponent } from './registry';

type JsonSchema = Record<string, unknown>;
const SAMPLE_IMAGE =
  'data:image/svg+xml,%3Csvg xmlns=%22http://www.w3.org/2000/svg%22 width=%22120%22 height=%2280%22%3E%3Crect width=%22120%22 height=%2280%22 fill=%22%23dbeafe%22/%3E%3Ccircle cx=%2260%22 cy=%2240%22 r=%2218%22 fill=%22%233b82f6%22/%3E%3C/svg%3E';
const SERIES_CHARTS = new Set([
  'RadarChart',
]);

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function sampleValue(schema: unknown, key: string): unknown {
  if (!isRecord(schema)) return undefined;
  if (Array.isArray(schema.enum)) return schema.enum[0];
  const variants = (schema.anyOf ?? schema.oneOf) as unknown[] | undefined;
  if (Array.isArray(variants) && variants.length > 0) {
    for (const variant of variants) {
      const value = sampleValue(variant, key);
      if (value !== undefined) return value;
    }
    return undefined;
  }
  switch (schema.type) {
    case 'string':
      if (key === 'html') return '<p>hello</p>';
      if (key === 'd') return 'M0 0 L10 10';
      if (key === 'points') return '0,0 10,10';
      if (key === 'viewBox') return '0 0 100 100';
      if (key === 'src' || key === 'bgImageSrc' || key === 'imageSrc') return 'https://example.com/a.png';
      if (key === 'url') return 'https://example.com';
      if (key === 'icon') return 'map-pin';
      return '文本';
    case 'number':
    case 'integer':
      return 1;
    case 'boolean':
      return false;
    case 'array':
      return [sampleValue(schema.items, key)];
    case 'object': {
      const properties = isRecord(schema.properties) ? schema.properties : {};
      const required = Array.isArray(schema.required) ? (schema.required as string[]) : [];
      const out: Record<string, unknown> = {};
      for (const name of required) {
        const value = sampleValue(properties[name], name);
        if (value !== undefined) out[name] = value;
      }
      return out;
    }
    default:
      return undefined;
  }
}

function sampleProps(component: RegisteredComponent): Record<string, JsonValue> {
  const jsonSchema = z.toJSONSchema(component.props, { io: 'input' }) as JsonSchema;
  const properties = isRecord(jsonSchema.properties) ? jsonSchema.properties : {};
  const required = Array.isArray(jsonSchema.required) ? (jsonSchema.required as string[]) : [];
  const props: Record<string, JsonValue> = {};
  for (const name of required) {
    if (name === 'children') continue;
    const value = sampleValue(properties[name], name);
    if (value !== undefined) props[name] = value as JsonValue;
  }
  return props;
}

function auditProps(component: RegisteredComponent): Record<string, JsonValue> {
  const name = component.name;
  const props = sampleProps(component);
  if (name === 'Icon') return { ...props, name: 'map-pin' };
  if (name === 'Image' || name === 'ImageText') {
    return { ...props, src: SAMPLE_IMAGE };
  }
  if (name === 'ImageGallery') {
    return { ...props, images: [{ src: SAMPLE_IMAGE, alt: '示例图片' }] };
  }
  if (name === 'YouTube') return { ...props, video: 'dQw4w9WgXcQ' };
  if (name === 'CardHeader') {
    return { ...props, title: '本周概览', subtitle: '关键指标更新' };
  }
  if (name === 'Callout') {
    return { ...props, variant: 'info', title: '提示', description: '这是一条示例提示。' };
  }
  if (name === 'TreeView') {
    return {
      ...props,
      nodes: [
        {
          id: 'root',
          label: '根节点',
          children: [{ id: 'child', label: '子节点' }],
        },
      ],
    };
  }
  if (name === 'EntityList') {
    return {
      ...props,
      rows: [
        { left: '总访问', right: '48,200' },
        { left: '转化率', right: '12.4%' },
      ],
    };
  }
  if (name === 'Modal') return { ...props, open: true };
  if (name === 'Celebration') return { ...props, when: true };
  if (SERIES_CHARTS.has(name)) {
    return {
      ...props,
      labels: ['一月', '二月', '三月'],
      series: [
        { category: '访问量', values: [12, 18, 15] },
        { category: '转化量', values: [4, 7, 6] },
      ],
    };
  }
  if (name === 'Chart') {
    return {
      ...props,
      type: 'line',
      data: [
        { 月份: '一月', 访问量: 12 },
        { 月份: '二月', 访问量: 18 },
        { 月份: '三月', 访问量: 15 },
      ],
      x: '月份',
      series: ['访问量'],
    };
  }
  if (name === 'HeatmapChart') {
    return {
      ...props,
      categoryKey: '时段',
      data: [
        { 时段: '09', 周一: 2, 周二: 4 },
        { 时段: '12', 周一: 5, 周二: 3 },
      ],
    };
  }
  if (name === 'FunnelChart') {
    return {
      ...props,
      categoryKey: '阶段',
      dataKey: '人数',
      data: [
        { 阶段: '访问', 人数: 100 },
        { 阶段: '咨询', 人数: 60 },
        { 阶段: '下单', 人数: 20 },
      ],
    };
  }
  if (name === 'CalendarHeatmap') {
    return {
      ...props,
      data: [
        { date: '2026-12-01', value: 1 },
        { date: '2026-12-02', value: 3 },
        { date: '2026-12-03', value: 5 },
        { date: '2026-12-05', value: 2 },
        { date: '2026-12-08', value: 4 },
      ],
    };
  }
  if (name === 'Sparkline') {
    return { ...props, data: [12, 18, 9, 22, 16] };
  }
  return props;
}

function svgChild(component: RegisteredComponent): ViewNode | null {
  if (component.name === 'Svg') {
    return {
      tag: 'Svg',
      props: { viewBox: '0 0 100 100', width: 140, height: 90 },
      children: [
        { tag: 'Rect', props: { x: 8, y: 10, width: 84, height: 80, rx: 10, fill: 'info', opacity: 0.15 }, children: [] },
        { tag: 'Circle', props: { cx: 50, cy: 50, r: 24, fill: 'info' }, children: [] },
      ],
    };
  }
  if (component.name === 'G') {
    return {
      tag: 'Svg',
      props: { viewBox: '0 0 100 100', width: 140, height: 90 },
      children: [
        {
          tag: 'G',
          props: { opacity: 0.8 },
          children: [
            { tag: 'Circle', props: { cx: 35, cy: 50, r: 22, fill: 'info' }, children: [] },
            { tag: 'Rect', props: { x: 55, y: 28, width: 30, height: 44, rx: 6, fill: 'info', opacity: 0.5 }, children: [] },
          ],
        },
      ],
    };
  }
  const shapes: Record<string, Record<string, JsonValue>> = {
    Circle: { cx: 50, cy: 50, r: 28, fill: 'info' },
    Ellipse: { cx: 50, cy: 50, rx: 38, ry: 24, fill: 'info', opacity: 0.6 },
    Rect: { x: 15, y: 20, width: 70, height: 60, rx: 10, fill: 'info' },
    Line: { x1: 10, y1: 80, x2: 90, y2: 20, stroke: 'info', strokeWidth: 4 },
    Path: { d: 'M10 80 L40 35 L65 65 L90 20', stroke: 'info', strokeWidth: 4, fill: 'none' },
    Polyline: { points: '10,80 40,35 65,65 90,20', stroke: 'info', strokeWidth: 4, fill: 'none' },
    Polygon: { points: '50,10 85,85 15,85', fill: 'info', opacity: 0.5 },
    SvgText: { text: 'SVG', x: 50, y: 52, size: 24, fill: 'info', anchor: 'middle' },
  };
  if (!(component.name in shapes)) return null;
  return {
    tag: 'Svg',
    props: { viewBox: '0 0 100 100', width: 140, height: 90 },
    children: [{ tag: component.name, props: shapes[component.name], children: [] }],
  };
}

class AuditBoundary extends Component<
  { name: string; children: ReactNode; onError: (name: string, message: string) => void },
  { failed: boolean }
> {
  state = { failed: false };

  static getDerivedStateFromError(): { failed: boolean } {
    return { failed: true };
  }

  componentDidCatch(error: Error): void {
    this.props.onError(this.props.name, error.message);
  }

  render(): ReactNode {
    if (this.state.failed) return <div data-cute-audit-error="render">render error</div>;
    return this.props.children;
  }
}

interface AuditResult {
  name: string;
  group: string;
  events: string[];
  width: number;
  height: number;
  textLength: number;
  visual: boolean;
  empty: boolean;
}

function ComponentsAudit({
  components,
  total,
  theme,
}: {
  components: RegisteredComponent[];
  total: number;
  theme: 'light' | 'dark';
}) {
  const root = useRef<HTMLDivElement>(null);
  const errors = useRef<string[]>([]);

  useEffect(() => {
    document.documentElement.classList.toggle('dark', theme === 'dark');
    document.documentElement.dataset.theme = theme;
    document.documentElement.dataset.openuiTheme = theme;
    const timer = window.setTimeout(() => {
      const results: AuditResult[] = [];
      for (const component of components) {
        const card = root.current?.querySelector<HTMLElement>(
          `[data-cute-audit-name="${component.name}"]`,
        );
        const surface = card?.querySelector<HTMLElement>('[data-cute-audit-surface]');
        if (!card || !surface) continue;
        const rect = surface.getBoundingClientRect();
        const visual = Boolean(
          surface.querySelector(
            'svg,canvas,img,video,iframe,input,textarea,select,button,[role],hr,table',
          ),
        );
        const textLength = (surface.innerText ?? '').trim().length;
        results.push({
          name: component.name,
          group: component.group ?? '其他',
          events: component.events,
          width: Math.round(rect.width),
          height: Math.round(rect.height),
          textLength,
          visual,
          empty: textLength === 0 && !visual && rect.height === 0,
        });
      }
      const result = {
        registryTotal: total,
        results,
        errors: errors.current,
        pageOverflowX: document.documentElement.scrollWidth > window.innerWidth + 1,
      };
      const output = document.getElementById('result');
      if (output) output.textContent = JSON.stringify(result);
      document.title = 'done';
    }, 800);
    return () => window.clearTimeout(timer);
  }, [components, theme, total]);

  return (
    <main ref={root} className="cuteui-audit-grid">
      {components.map((component) => (
        <article
          key={component.name}
          className="cuteui-audit-card"
          data-cute-audit-name={component.name}
        >
          <header>
            <strong>{component.name}</strong>
            <span>{component.group ?? '其他'}</span>
            {component.events.length > 0 && <small>{component.events.join(', ')}</small>}
          </header>
          <div className="cuteui-audit-surface" data-cute-audit-surface>
            <AuditBoundary
              name={component.name}
              onError={(name, message) => errors.current.push(`${name}: ${message}`)}
            >
              <ViewTree
                node={
                  svgChild(component) ?? {
                    tag: component.name,
                    props: auditProps(component),
                    children: ['子'],
                  }
                }
                onDiagnostic={(message) => errors.current.push(`${component.name}: ${message}`)}
              />
            </AuditBoundary>
          </div>
        </article>
      ))}
    </main>
  );
}

function ImeHarness() {
  const [value, setValue] = useState('');
  const [textarea, setTextarea] = useState('');
  const [tableRow, setTableRow] = useState('旧值');
  const [revision, setRevision] = useState(0);
  const inputRef = useRef<HTMLDivElement>(null);
  const events = useRef<string[]>([]);

  useEffect(() => {
    const input = inputRef.current?.querySelector('input');
    if (!input) return undefined;
    const record = (event: Event) => events.current.push(event.type);
    for (const type of ['compositionstart', 'compositionupdate', 'compositionend', 'input']) {
      input.addEventListener(type, record);
    }
    return () => {
      for (const type of ['compositionstart', 'compositionupdate', 'compositionend', 'input']) {
        input.removeEventListener(type, record);
      }
    };
  }, []);

  useEffect(() => {
    const input = inputRef.current?.querySelector('input');
    const result = {
      inputValue: input?.value ?? '',
      committed: value,
      revision,
      focused: document.activeElement === input,
      events: events.current,
    };
    const output = document.getElementById('result');
    if (output) output.textContent = JSON.stringify(result);
  }, [value, revision]);

  return (
    <main className="cuteui-ime-harness">
      <div data-ime-field="input">
        <div ref={inputRef}>
          <ViewTree
            node={{
              tag: 'Input',
              props: { value, label: '中文输入', placeholder: '请输入' },
              children: [],
              handlers: { onChange: 'ime-change' },
            }}
            onEvent={(_, payload) => {
              if (isRecord(payload) && typeof payload.value === 'string') {
                setValue(payload.value);
              }
            }}
          />
        </div>
        <output id="committed">{value}</output>
      </div>
      <div data-ime-field="textarea">
        <ViewTree
          node={{
            tag: 'Textarea',
            props: { value: textarea, label: '多行中文输入', placeholder: '请输入' },
            children: [],
            handlers: { onChange: 'ime-textarea-change' },
          }}
          onEvent={(_, payload) => {
            if (isRecord(payload) && typeof payload.value === 'string') {
              setTextarea(payload.value);
            }
          }}
        />
        <output id="committed-textarea">{textarea}</output>
      </div>
      <div data-ime-field="editable-table">
        <ViewTree
          node={{
            tag: 'EditableTable',
            props: {
              columns: [{ key: 'name', label: '中文输入' }],
              rows: [{ name: tableRow }],
            },
            children: [],
            handlers: { onChange: 'ime-table-change' },
          }}
          onEvent={(_, payload) => {
            if (
              isRecord(payload) &&
              Array.isArray(payload.rows) &&
              isRecord(payload.rows[0]) &&
              typeof payload.rows[0].name === 'string'
            ) {
              setTableRow(payload.rows[0].name);
            }
          }}
        />
        <output id="committed-table">{tableRow}</output>
      </div>
      <output id="revision">{revision}</output>
      <button id="force-rerender" type="button" onClick={() => setRevision((next) => next + 1)}>
        重渲染
      </button>
    </main>
  );
}

interface InteractionState {
  button: number;
  text: string;
  textarea: string;
  select: string;
  slider: number;
  switch: boolean;
  checkbox: boolean;
}

function InteractionHarness() {
  const [state, setState] = useState<InteractionState>({
    button: 0,
    text: '',
    textarea: '',
    select: 'A',
    slider: 20,
    switch: false,
    checkbox: false,
  });

  useEffect(() => {
    const output = document.getElementById('result');
    if (output) output.textContent = JSON.stringify(state);
  }, [state]);

  const onEvent = (handlerId: string, payload: JsonValue) => {
    const value = isRecord(payload) ? payload : {};
    if (handlerId === 'button-click') {
      setState((current) => ({ ...current, button: current.button + 1 }));
    } else if (handlerId === 'input-change' && typeof value.value === 'string') {
      setState((current) => ({ ...current, text: value.value as string }));
    } else if (handlerId === 'textarea-change' && typeof value.value === 'string') {
      setState((current) => ({ ...current, textarea: value.value as string }));
    } else if (handlerId === 'select-change' && typeof value.value === 'string') {
      setState((current) => ({ ...current, select: value.value as string }));
    } else if (handlerId === 'slider-change' && typeof value.value === 'number') {
      setState((current) => ({ ...current, slider: value.value as number }));
    } else if (handlerId === 'switch-change' && typeof value.checked === 'boolean') {
      setState((current) => ({ ...current, switch: value.checked as boolean }));
    } else if (handlerId === 'checkbox-change' && typeof value.checked === 'boolean') {
      setState((current) => ({ ...current, checkbox: value.checked as boolean }));
    }
  };

  return (
    <main className="cuteui-ime-harness">
      <div data-interaction="button">
        <ViewTree
          node={{
            tag: 'Button',
            props: {},
            children: ['加一'],
            handlers: { onClick: 'button-click' },
          }}
          onEvent={onEvent}
        />
      </div>
      <div data-interaction="text">
        <ViewTree
          node={{
            tag: 'Input',
            props: { value: state.text, label: '单行输入' },
            children: [],
            handlers: { onChange: 'input-change' },
          }}
          onEvent={onEvent}
        />
      </div>
      <div data-interaction="textarea">
        <ViewTree
          node={{
            tag: 'Textarea',
            props: { value: state.textarea, label: '多行输入' },
            children: [],
            handlers: { onChange: 'textarea-change' },
          }}
          onEvent={onEvent}
        />
      </div>
      <div data-interaction="select">
        <ViewTree
          node={{
            tag: 'Select',
            props: { value: state.select, options: ['A', 'B'], label: '下拉' },
            children: [],
            handlers: { onChange: 'select-change' },
          }}
          onEvent={onEvent}
        />
      </div>
      <div data-interaction="slider">
        <ViewTree
          node={{
            tag: 'Slider',
            props: { value: state.slider, min: 0, max: 100, label: '滑杆' },
            children: [],
            handlers: { onChange: 'slider-change' },
          }}
          onEvent={onEvent}
        />
      </div>
      <div data-interaction="switch">
        <ViewTree
          node={{
            tag: 'Switch',
            props: { checked: state.switch, label: '开关' },
            children: [],
            handlers: { onChange: 'switch-change' },
          }}
          onEvent={onEvent}
        />
      </div>
      <div data-interaction="checkbox">
        <ViewTree
          node={{
            tag: 'Checkbox',
            props: { checked: state.checkbox, label: '复选框' },
            children: [],
            handlers: { onChange: 'checkbox-change' },
          }}
          onEvent={onEvent}
        />
      </div>
    </main>
  );
}

interface ExtendedInteractionCase {
  name: string;
  node: ViewNode;
  run: (root: HTMLElement) => void;
  expected: JsonValue;
}

function setNativeValue(element: HTMLInputElement | HTMLSelectElement, value: string) {
  const prototype =
    element instanceof HTMLSelectElement
      ? HTMLSelectElement.prototype
      : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(prototype, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event('input', { bubbles: true }));
  element.dispatchEvent(new Event('change', { bubbles: true }));
}

function ExtendedInteractionHarness() {
  const root = useRef<HTMLElement>(null);
  const events = useRef(new Map<string, JsonValue[]>());
  const chartTypes = ['bar', 'line', 'area', 'horizontalBar', 'radial', 'singleStackedBar', 'pie', 'donut', 'scatter'] as const;
  const sparklineTypes = ['bar', 'line', 'area'] as const;

  useEffect(() => {
    const options = [
      { value: 'a', label: '甲' },
      { value: 'b', label: '乙' },
    ];
    const cards = [
      { id: 'i1', title: '项目', subtitle: '说明', value: '42', body: '内容', actionLabel: '查看' },
    ];
    const cases: ExtendedInteractionCase[] = [
      {
        name: 'SegmentedControl',
        node: {
          tag: 'SegmentedControl',
          props: { value: 'a', options },
          children: [],
          handlers: { onChange: 'expect:SegmentedControl' },
        },
        run: (item) => (item.querySelectorAll('button')[1] as HTMLButtonElement).click(),
        expected: { value: 'b' },
      },
      {
        name: 'RadioGroup',
        node: {
          tag: 'RadioGroup',
          props: { value: 'a', options },
          children: [],
          handlers: { onChange: 'expect:RadioGroup' },
        },
        run: (item) => (item.querySelectorAll('input')[1] as HTMLInputElement).click(),
        expected: { value: 'b' },
      },
      {
        name: 'CheckBoxGroup',
        node: {
          tag: 'CheckBoxGroup',
          props: { value: ['a'], options },
          children: [],
          handlers: { onChange: 'expect:CheckBoxGroup' },
        },
        run: (item) => (item.querySelectorAll('input')[1] as HTMLInputElement).click(),
        expected: { values: ['a', 'b'] },
      },
      {
        name: 'RadioGroup:chips',
        node: { tag: 'RadioGroup', props: { value: 'a', options, variant: 'chips' }, children: [], handlers: { onChange: 'expect:RadioGroup:chips' } },
        run: (item) => (item.querySelectorAll('button')[1] as HTMLButtonElement).click(),
        expected: { value: 'b' },
      },
      {
        name: 'CheckBoxGroup:chips',
        node: { tag: 'CheckBoxGroup', props: { value: ['a'], options, variant: 'chips' }, children: [], handlers: { onChange: 'expect:CheckBoxGroup:chips' } },
        run: (item) => (item.querySelectorAll('button')[1] as HTMLButtonElement).click(),
        expected: { values: ['a', 'b'] },
      },
      {
        name: 'CheckBoxGroup:cards',
        node: { tag: 'CheckBoxGroup', props: { value: ['a'], options, variant: 'cards' }, children: [], handlers: { onChange: 'expect:CheckBoxGroup:cards' } },
        run: (item) => (item.querySelectorAll('button')[1] as HTMLButtonElement).click(),
        expected: { values: ['a', 'b'] },
      },
      {
        name: 'CheckBoxGroup:switch',
        node: { tag: 'CheckBoxGroup', props: { value: ['a'], options, variant: 'switch' }, children: [], handlers: { onChange: 'expect:CheckBoxGroup:switch' } },
        run: (item) => (item.querySelectorAll('input')[1] as HTMLInputElement).click(),
        expected: { values: ['a', 'b'] },
      },
      {
        name: 'Steps:panels',
        node: {
          tag: 'Steps',
          props: { items: [{ title: '填写' }, { title: '确认' }], current: 1 },
          children: [{ tag: 'Text', props: {}, children: ['填写'] }, { tag: 'Text', props: {}, children: ['确认'] }],
          handlers: { onChange: 'expect:Steps:panels' },
        },
        run: (item) => (item.querySelectorAll('button')[1] as HTMLButtonElement).click(),
        expected: { step: 2 },
      },
      ...chartTypes.map((type): ExtendedInteractionCase => ({
        name: `Chart:${type}`,
        node: {
          tag: 'Chart',
          props: {
            type,
            data: [{ category: '一月', value: 12 }, { category: '二月', value: 18 }],
            x: 'category',
            series: ['value'],
          },
          children: [],
        },
        run: (item) => {
          const rendered = Boolean(item.querySelector('svg,[role="img"]'));
          events.current.set(`Chart:${type}`, [...(events.current.get(`Chart:${type}`) ?? []), { rendered }]);
        },
        expected: { rendered: true },
      })),
      ...sparklineTypes.map((type): ExtendedInteractionCase => ({
        name: `Sparkline:${type}`,
        node: { tag: 'Sparkline', props: { type, data: [12, 18, 9] }, children: [] },
        run: (item) => {
          const rendered = Boolean(item.querySelector('svg,[role="img"]'));
          events.current.set(`Sparkline:${type}`, [...(events.current.get(`Sparkline:${type}`) ?? []), { rendered }]);
        },
        expected: { rendered: true },
      })),
      {
        name: 'DatePicker',
        node: {
          tag: 'DatePicker',
          props: { value: '2026-12-01' },
          children: [],
          handlers: { onChange: 'expect:DatePicker' },
        },
        run: (item) =>
          setNativeValue(item.querySelector('input') as HTMLInputElement, '2026-12-24'),
        expected: { value: '2026-12-24' },
      },
      {
        name: 'Tabs',
        node: {
          tag: 'Tabs',
          props: { value: 'a', items: options },
          children: [
            { tag: 'Text', props: {}, children: ['内容 A'] },
            { tag: 'Text', props: {}, children: ['内容 B'] },
          ],
          handlers: { onChange: 'expect:Tabs' },
        },
        run: (item) => (item.querySelectorAll('button')[1] as HTMLButtonElement).click(),
        expected: { value: 'b' },
      },
      {
        name: 'Accordion',
        node: {
          tag: 'Accordion',
          props: { value: [], items: options },
          children: [
            { tag: 'Text', props: {}, children: ['内容 A'] },
            { tag: 'Text', props: {}, children: ['内容 B'] },
          ],
          handlers: { onChange: 'expect:Accordion' },
        },
        run: (item) => (item.querySelector('button') as HTMLButtonElement).click(),
        expected: { value: ['a'] },
      },
      {
        name: 'Modal',
        node: {
          tag: 'Modal',
          props: { title: '弹窗', open: true },
          children: ['内容'],
          handlers: { onClose: 'expect:Modal' },
        },
        run: (item) => (item.querySelector('.cute-modal-close') as HTMLButtonElement).click(),
        expected: {},
      },
      {
        name: 'EditableTable',
        node: {
          tag: 'EditableTable',
          props: { columns: [{ key: 'name', label: '名称' }], rows: [{ name: '旧值' }] },
          children: [],
          handlers: { onChange: 'expect:EditableTable' },
        },
        run: (item) => {
          const input = item.querySelector('input') as HTMLInputElement;
          Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(
            input,
            '新值',
          );
          input.dispatchEvent(new InputEvent('input', { bubbles: true, data: '新值' }));
        },
        expected: { rows: [{ name: '新值' }] },
      },
      {
        name: 'Button:icon',
        node: {
          tag: 'Button',
          props: { icon: 'star', label: '收藏' },
          children: [],
          handlers: { onClick: 'expect:Button:icon' },
        },
        run: (item) => (item.querySelector('button') as HTMLButtonElement).click(),
        expected: {},
      },
      {
        name: 'Pressable',
        node: {
          tag: 'Pressable',
          props: {},
          children: ['点击'],
          handlers: { onClick: 'expect:Pressable' },
        },
        run: (item) => (item.querySelector('[role="button"]') as HTMLElement).click(),
        expected: {},
      },
      ...[
        { name: 'ListBlock', props: { items: cards } },
        ...(['snippet', 'overview', 'context', 'composite', 'visual'] as const).map(
          (variant) => ({
            name: `CardGrid:${variant}`,
            props: { items: cards, variant },
          }),
        ),
      ].map(
        ({ name, props }): ExtendedInteractionCase => ({
          name,
          node: {
            tag: name.startsWith('CardGrid:') ? 'CardGrid' : name,
            props,
            children: [],
            handlers: { onAction: `expect:${name}` },
          },
          run: (item) => (item.querySelector('button') as HTMLButtonElement).click(),
          expected: { id: 'i1', index: 0 },
        }),
      ),
      {
        name: 'Timer',
        node: {
          tag: 'Timer',
          props: { seconds: 1 },
          children: [],
          handlers: { onChange: 'expect:Timer' },
        },
        run: (item) => (item.querySelector('button') as HTMLButtonElement).click(),
        expected: { seconds: 0 },
      },
    ];

    const timer = window.setTimeout(() => {
      for (const item of cases) {
        const element = root.current?.querySelector<HTMLElement>(
          `[data-interaction-matrix="${item.name}"]`,
        );
        if (element) item.run(element);
      }
    }, 60);
    const finish = window.setTimeout(() => {
      const results = cases.map((item) => {
        const actual = events.current.get(item.name)?.at(-1);
        return {
          name: item.name,
          passed: JSON.stringify(actual) === JSON.stringify(item.expected),
          expected: item.expected,
          actual: actual ?? null,
        };
      });
      const result = {
        total: results.length,
        passed: results.filter((item) => item.passed).length,
        results,
      };
      const output = document.getElementById('result');
      if (output) output.textContent = JSON.stringify(result);
      document.title = 'done';
    }, 1300);

    return () => {
      window.clearTimeout(timer);
      window.clearTimeout(finish);
    };
  }, []);

  const options = [
    { value: 'a', label: '甲' },
    { value: 'b', label: '乙' },
  ];
  const cards = [
    { id: 'i1', title: '项目', subtitle: '说明', value: '42', body: '内容', actionLabel: '查看' },
  ];
  const nodes: [string, ViewNode][] = [
    ['SegmentedControl', { tag: 'SegmentedControl', props: { value: 'a', options }, children: [], handlers: { onChange: 'expect:SegmentedControl' } }],
    ['RadioGroup', { tag: 'RadioGroup', props: { value: 'a', options }, children: [], handlers: { onChange: 'expect:RadioGroup' } }],
    ['CheckBoxGroup', { tag: 'CheckBoxGroup', props: { value: ['a'], options }, children: [], handlers: { onChange: 'expect:CheckBoxGroup' } }],
      ['RadioGroup:chips', { tag: 'RadioGroup', props: { value: 'a', options, variant: 'chips' }, children: [], handlers: { onChange: 'expect:RadioGroup:chips' } }],
      ['CheckBoxGroup:chips', { tag: 'CheckBoxGroup', props: { value: ['a'], options, variant: 'chips' }, children: [], handlers: { onChange: 'expect:CheckBoxGroup:chips' } }],
      ['CheckBoxGroup:cards', { tag: 'CheckBoxGroup', props: { value: ['a'], options, variant: 'cards' }, children: [], handlers: { onChange: 'expect:CheckBoxGroup:cards' } }],
      ['CheckBoxGroup:switch', { tag: 'CheckBoxGroup', props: { value: ['a'], options, variant: 'switch' }, children: [], handlers: { onChange: 'expect:CheckBoxGroup:switch' } }],
      ['Steps:panels', { tag: 'Steps', props: { items: [{ title: '填写' }, { title: '确认' }], current: 1 }, children: [{ tag: 'Text', props: {}, children: ['填写'] }, { tag: 'Text', props: {}, children: ['确认'] }], handlers: { onChange: 'expect:Steps:panels' } }],
      ...chartTypes.map((type): [string, ViewNode] => [
        `Chart:${type}`,
        {
          tag: 'Chart',
          props: { type, data: [{ category: '一月', value: 12 }, { category: '二月', value: 18 }], x: 'category', series: ['value'] },
          children: [],
        },
      ]),
      ...sparklineTypes.map((type): [string, ViewNode] => [
        `Sparkline:${type}`,
        { tag: 'Sparkline', props: { type, data: [12, 18, 9] }, children: [] },
      ]),
    ['DatePicker', { tag: 'DatePicker', props: { value: '2026-12-01' }, children: [], handlers: { onChange: 'expect:DatePicker' } }],
    ['Tabs', { tag: 'Tabs', props: { value: 'a', items: options }, children: [{ tag: 'Text', props: {}, children: ['A'] }, { tag: 'Text', props: {}, children: ['B'] }], handlers: { onChange: 'expect:Tabs' } }],
    ['Accordion', { tag: 'Accordion', props: { value: [], items: options }, children: [{ tag: 'Text', props: {}, children: ['A'] }, { tag: 'Text', props: {}, children: ['B'] }], handlers: { onChange: 'expect:Accordion' } }],
    ['Modal', { tag: 'Modal', props: { title: '弹窗', open: true }, children: ['内容'], handlers: { onClose: 'expect:Modal' } }],
    ['EditableTable', { tag: 'EditableTable', props: { columns: [{ key: 'name', label: '名称' }], rows: [{ name: '旧值' }] }, children: [], handlers: { onChange: 'expect:EditableTable' } }],
      ['Button:icon', { tag: 'Button', props: { icon: 'star', label: '收藏' }, children: [], handlers: { onClick: 'expect:Button:icon' } }],
    ['Pressable', { tag: 'Pressable', props: {}, children: ['点击'], handlers: { onClick: 'expect:Pressable' } }],
    ['ListBlock', { tag: 'ListBlock', props: { items: cards }, children: [], handlers: { onAction: 'expect:ListBlock' } }],
    ...(['snippet', 'overview', 'context', 'composite', 'visual'] as const).map(
      (variant): [string, ViewNode] => [
        `CardGrid:${variant}`,
        {
          tag: 'CardGrid',
          props: { items: cards, variant },
          children: [],
          handlers: { onAction: `expect:CardGrid:${variant}` },
        },
      ],
    ),
    ['Timer', { tag: 'Timer', props: { seconds: 1 }, children: [], handlers: { onChange: 'expect:Timer' } }],
  ];

  return (
    <main ref={root} className="cuteui-ime-harness">
      {nodes.map(([name, node]) => (
        <div key={name} data-interaction-matrix={name}>
          <ViewTree
            node={node}
            onEvent={(handlerId, payload) => {
              const key = handlerId.replace('expect:', '');
              events.current.set(key, [...(events.current.get(key) ?? []), payload]);
            }}
          />
        </div>
      ))}
    </main>
  );
}

async function main(): Promise<void> {
  const params = new URLSearchParams(location.search);
  const suite = params.get('suite') ?? 'components';
  const root = document.getElementById('root');
  if (!root) throw new Error('root element missing');
  await Promise.all([loadOpenUiStyles(), import('./cuteui.css')]);

  if (suite === 'ime') {
    createRoot(root).render(<ImeHarness />);
    requestAnimationFrame(() => {
      document.title = 'ready';
    });
    return;
  }
  if (suite === 'interactions') {
    createRoot(root).render(<InteractionHarness />);
    requestAnimationFrame(() => {
      document.title = 'ready';
    });
    return;
  }
  if (suite === 'interaction-matrix') {
    createRoot(root).render(<ExtendedInteractionHarness />);
    return;
  }

  const offset = Math.max(0, Number(params.get('offset') ?? 0));
  const limit = Math.max(1, Math.min(30, Number(params.get('limit') ?? 16)));
  const all = componentRegistry.list();
  const solo = params.get('solo');
  const excluded = new Set((params.get('exclude') ?? '').split(',').filter(Boolean));
  const candidates = solo
    ? all.filter((component) => component.name === solo)
    : all.filter((component) => !excluded.has(component.name));
  const components = candidates.slice(offset, offset + limit);
  const theme = params.get('theme') === 'dark' ? 'dark' : 'light';
  const style = document.createElement('style');
  style.textContent = `
    body { margin: 0; padding: 20px; background: var(--background); color: var(--foreground); }
    #result { display: none; }
    .cuteui-audit-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(300px, 1fr)); gap: 16px; align-items: start; }
    .cuteui-audit-card { min-width: 0; overflow: hidden; border: 1px solid var(--border); border-radius: 14px; background: var(--card); }
    .cuteui-audit-card > header { display: flex; flex-wrap: wrap; gap: 6px 10px; align-items: baseline; padding: 10px 12px; border-bottom: 1px solid var(--border); font-size: 12px; }
    .cuteui-audit-card > header span, .cuteui-audit-card > header small { color: var(--muted-foreground); }
    .cuteui-audit-surface { min-height: 48px; max-height: 420px; padding: 12px; overflow: auto; }
    .cuteui-ime-harness { display: grid; gap: 12px; max-width: 480px; margin: 48px auto; }
  `;
  document.head.append(style);
  createRoot(root).render(
    <ComponentsAudit components={components} total={all.length} theme={theme} />,
  );
}

void main().catch((error) => {
  const output = document.getElementById('result');
  if (output) output.textContent = JSON.stringify({ error: String(error) });
  document.title = 'error';
});
