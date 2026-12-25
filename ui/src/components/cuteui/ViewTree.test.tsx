import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import type { ViewNode } from '@/lib/cuteui/protocol';
import { ViewTree, collectViewDiagnostics } from './ViewTree';

describe('ViewTree', () => {
  it('renders placeholder components from a view tree', () => {
    const node: ViewNode = {
      tag: 'Stack',
      props: { gap: 12 },
      children: [
        { tag: 'Text', props: {}, children: ['你好'] },
        {
          tag: 'Button',
          props: {},
          children: ['点击'],
          handlers: { onClick: 'h:root.r.1:onClick' },
        },
      ],
    };
    const html = renderToStaticMarkup(<ViewTree node={node} />);
    expect(html).toContain('iui-col');
    expect(html).toContain('gap:12px');
    expect(html).toContain('你好');
    expect(html).toContain('点击');
    expect(html).toContain('<button');
  });

  it('falls back to a placeholder for unknown tags', () => {
    const node: ViewNode = { tag: 'Unknown', props: {}, children: ['x'] };
    const html = renderToStaticMarkup(<ViewTree node={node} />);
    expect(html).toContain('data-cute-tag="Unknown"');
  });

  it('does not render a component whose props fail validation', () => {
    const node: ViewNode = {
      tag: 'MetricCard',
      props: { title: 123 },
      children: [],
    };
    const messages: string[] = [];
    const html = renderToStaticMarkup(
      <ViewTree node={node} onDiagnostic={(message) => messages.push(message)} />,
    );
    expect(html).toContain('data-cute-invalid="MetricCard"');
    expect(messages.length).toBeGreaterThan(0);
  });

  it('collects props and unknown-component diagnostics across the tree', () => {
    const node: ViewNode = {
      tag: 'Stack',
      props: {},
      children: [
        { tag: 'MetricCard', props: { title: 123 }, children: [] },
        { tag: 'Nope', props: {}, children: [] },
      ],
    };
    const diagnostics = collectViewDiagnostics(node);
    expect(diagnostics.map((item) => item.errorType)).toEqual(
      expect.arrayContaining(['props', 'unknown-component']),
    );
    expect(diagnostics.some((item) => item.message.includes('MetricCard'))).toBe(true);
    expect(diagnostics.some((item) => item.message.includes('Nope'))).toBe(true);
  });

  it('reports a diagnostic when Tabs children do not match items', () => {
    const node: ViewNode = {
      tag: 'Tabs',
      props: {
        value: 'a',
        items: [
          { value: 'a', label: '第一页' },
          { value: 'b', label: '第二页' },
        ],
      },
      children: [{ tag: 'Text', props: {}, children: ['只有一个面板'] }],
    };
    const messages: string[] = [];
    const html = renderToStaticMarkup(
      <ViewTree node={node} onDiagnostic={(message) => messages.push(message)} />,
    );
    expect(html).toContain('data-cute-invalid="Tabs"');
    expect(messages.some((message) => message.includes('children 数量'))).toBe(true);
  });

  it('silently drops unknown props such as className and style', () => {
    const node: ViewNode = {
      tag: 'Text',
      props: { className: 'mt-4', style: { color: 'red' } },
      children: ['正常渲染'],
    };
    const messages: string[] = [];
    const html = renderToStaticMarkup(
      <ViewTree node={node} onDiagnostic={(message) => messages.push(message)} />,
    );
    expect(html).toContain('正常渲染');
    expect(messages).toEqual([]);
  });
});
