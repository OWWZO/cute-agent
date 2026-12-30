// @vitest-environment jsdom

import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it } from 'vitest';
import type { ViewNode } from '@/lib/cuteui/protocol';
import { ViewTree, collectViewDiagnostics, structuralChildKeys } from './ViewTree';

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

  it('streaming invalid-to-valid ImageGallery does not change hook count', async () => {
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const partial: ViewNode = {
      tag: 'Stack', props: {}, children: [
        { tag: 'ImageGallery', props: { images: 'not-an-array' }, children: [] },
      ],
    };
    const final: ViewNode = {
      tag: 'Stack', props: {}, children: [
        { tag: 'ImageGallery', props: { images: [{ src: 'https://example.com/a.png', alt: '图' }] }, children: [] },
      ],
    };
    await act(async () => { root.render(<ViewTree node={partial} streaming />); });
    await act(async () => { root.render(<ViewTree node={final} />); });
    expect(container.querySelector('img')?.getAttribute('alt')).toBe('图');
    await act(async () => { root.unmount(); });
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

  it('renders all children at once while streaming, stagger capped', async () => {
    const container = document.createElement('div');
    const root = createRoot(container);
    const node: ViewNode = {
      tag: 'Stack', props: {},
      children: Array.from({ length: 40 }, (_, index) => ({
        tag: 'Text', props: {}, children: [String(index)],
      })),
    };
    await act(async () => root.render(<ViewTree node={node} streaming />));
    // 不再先砍 6 个再按帧补齐：一次全长出来，靠错峰动画分先后。
    expect(container.querySelectorAll('p')).toHaveLength(40);
    const indexes = [...container.querySelectorAll('p')].map((el) =>
      Number(el.style.getPropertyValue('--cute-enter-index')),
    );
    expect(Math.max(...indexes)).toBeLessThanOrEqual(8);
    await act(async () => root.unmount());
  });

  it('structural keys are stable across partial/final and sibling insertion', () => {
    const partial: Array<ViewNode | string> = [
      { tag: 'Card', props: {}, children: [] },
      { tag: 'Text', props: {}, children: ['a'] },
    ];
    const final: Array<ViewNode | string> = [
      { tag: 'Heading', props: {}, children: ['t'] },
      { tag: 'Card', props: {}, children: [] },
      { tag: 'Text', props: {}, children: ['a'] },
      { tag: 'Text', props: {}, children: ['b'], key: 'mine' },
    ];
    const partialKeys = structuralChildKeys(partial, 'r/Stack#0');
    const finalKeys = structuralChildKeys(final, 'r/Stack#0');
    // 插入不同标签的兄弟不让已有节点错位；模型自写 key 优先保留。
    expect(finalKeys[1]).toBe(partialKeys[0]);
    expect(finalKeys[2]).toBe(partialKeys[1]);
    expect(finalKeys[3]).toContain('k:mine');
  });

  it('only new nodes get a fresh enter index; old DOM is not remounted', async () => {
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const frame = (children: ViewNode[]): ViewNode => ({
      tag: 'Stack', props: {}, children,
    });
    const text = (value: string): ViewNode => ({
      tag: 'Text', props: {}, children: [value],
    });
    await act(async () => root.render(<ViewTree node={frame([text('A')])} streaming />));
    const first = container.querySelector('p');
    const firstIndex = first?.style.getPropertyValue('--cute-enter-index');
    // 整树替换（新对象、同结构）+ 追加新节点：旧节点 DOM 与错峰序号都不变。
    await act(async () =>
      root.render(<ViewTree node={frame([text('A'), text('B')])} streaming />),
    );
    const paragraphs = container.querySelectorAll('p');
    expect(paragraphs).toHaveLength(2);
    expect(paragraphs[0]).toBe(first);
    expect(paragraphs[0].style.getPropertyValue('--cute-enter-index')).toBe(firstIndex);
    expect(paragraphs[1].className).toContain('cute-node-enter');
    // 在前面插入不同标签兄弟，已有 Text 不重挂。
    await act(async () =>
      root.render(
        <ViewTree
          node={frame([
            { tag: 'Heading', props: {}, children: ['标题'] },
            text('A'),
            text('B'),
          ])}
          streaming
        />,
      ),
    );
    expect(container.querySelectorAll('p')[0]).toBe(first);
    await act(async () => root.unmount());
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

describe("section9 motion contracts", () => {
  it("新节点错峰封顶 4 且走 message 时长，轮播减弱动态不平滑滚动", async () => {
    const { readFileSync } = await import("node:fs");
    const { fileURLToPath } = await import("node:url");
    const read = (name: string) => readFileSync(fileURLToPath(new URL(name, import.meta.url)), "utf8");
    expect(read("./ViewTree.tsx")).toContain("ENTER_STAGGER_LIMIT = 4");
    expect(read("../../lib/cuteui/cuteui.css")).toContain("cute-node-in var(--duration-message)");
    expect(read("../../lib/cuteui/components/collections.tsx")).toContain("prefers-reduced-motion");
  });
});
