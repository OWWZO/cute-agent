// @vitest-environment jsdom

import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { ViewNode } from '@/lib/cuteui/protocol';
import { ViewTree, collectViewDiagnostics } from './ViewTree';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

afterEach(() => {
  document.body.innerHTML = '';
});

describe('ViewTree', () => {
  it('accepts plain text children for Title and Caption without overriding explicit text', () => {
    for (const tag of ['Title', 'Caption']) {
      const node = { tag, props: {}, children: ['电脑组成'] };
      expect(collectViewDiagnostics(node)).toEqual([]);
      const count = { ...node, children: ['一共 ', '14', ' 个部件'] };
      expect(renderToStaticMarkup(<ViewTree node={count} />)).toContain('一共 14 个部件');
      expect(renderToStaticMarkup(<ViewTree node={node} />)).toContain('电脑组成');
      expect(collectViewDiagnostics({ ...node, props: { text: 42 } })).toHaveLength(1);
    }
  });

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

  it('adds an enter class and stagger index to child nodes only', () => {
    const node: ViewNode = {
      tag: 'Stack',
      props: {},
      children: [
        { tag: 'Text', props: {}, children: ['A'] },
        { tag: 'Text', props: {}, children: ['B'] },
      ],
    };
    const html = renderToStaticMarkup(<ViewTree node={node} />);
    expect(html.match(/cute-node-enter/g)).toHaveLength(2);
    expect(html).toContain('--cute-enter-index:0');
    expect(html).toContain('--cute-enter-index:1');
    expect(html.startsWith('<div class="iui-col')).toBe(true);
    expect(html).not.toContain('iui-col cute-node-enter');
  });

  it('spreads a large batch across frames and flushes immediately on final', async () => {
    const container = document.createElement('div');
    const root = createRoot(container);
    const node: ViewNode = {
      tag: 'Stack', props: {},
      children: Array.from({ length: 40 }, (_, index) => ({
        tag: 'Text', props: {}, children: [String(index)],
      })),
    };
    const frames: FrameRequestCallback[] = [];
    vi.stubGlobal('requestAnimationFrame', (fn: FrameRequestCallback) => frames.push(fn));
    vi.stubGlobal('cancelAnimationFrame', vi.fn());
    try {
      await act(async () => root.render(<ViewTree node={node} streaming />));
      const first = container.querySelector('p');
      expect(container.querySelectorAll('p')).toHaveLength(6);
      await act(async () => frames.shift()!(16));
      expect(container.querySelectorAll('p').length).toBeGreaterThan(6);
      expect(container.querySelectorAll('p').length).toBeLessThan(40);
      await act(async () => root.render(<ViewTree node={node} />));
      expect(container.querySelectorAll('p')).toHaveLength(40);
      expect(container.querySelector('p')).toBe(first);
    } finally {
      await act(async () => root.unmount());
      vi.unstubAllGlobals();
    }
  });

  it('keeps existing DOM nodes when a new sibling streams in', async () => {
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const base: ViewNode = {
      tag: 'Stack',
      props: {},
      children: [{ tag: 'Text', props: {}, children: ['A'] }],
    };
    await act(async () => {
      root.render(<ViewTree node={base} />);
    });
    const first = container.querySelector('p');
    expect(first?.className).toContain('cute-node-enter');

    await act(async () => {
      root.render(
        <ViewTree
          node={{
            ...base,
            children: [
              { tag: 'Text', props: {}, children: ['A'] },
              { tag: 'Text', props: {}, children: ['B'] },
            ],
          }}
        />,
      );
    });
    const paragraphs = container.querySelectorAll('p');
    expect(paragraphs).toHaveLength(2);
    expect(paragraphs[0]).toBe(first);
    expect(paragraphs[1].className).toContain('cute-node-enter');
    await act(async () => root.unmount());
  });
});
