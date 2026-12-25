import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { z } from 'zod/v4';
import { ViewTree } from '@/components/cuteui/ViewTree';
import type { ViewNode } from '../protocol';
import { ComponentRegistry } from '../registry';
import { adaptLegacyComponent } from './legacy-adapter';

describe('Cute UI children 组件契约', () => {
  it('Box 与 Col 直接渲染 JSX children', () => {
    const box: ViewNode = {
      tag: 'Box',
      props: { direction: 'row', gap: 2 },
      children: [{ tag: 'Text', props: {}, children: ['Box 内容'] }],
    };
    const col: ViewNode = {
      tag: 'Col',
      props: { align: 'center' },
      children: [{ tag: 'Text', props: {}, children: ['Col 内容'] }],
    };

    const boxHtml = renderToStaticMarkup(<ViewTree node={box} />);
    const colHtml = renderToStaticMarkup(<ViewTree node={col} />);

    expect(boxHtml).toContain('iui-box iui-row');
    expect(boxHtml).toContain('Box 内容');
    expect(colHtml).toContain('iui-col');
    expect(colHtml).toContain('Col 内容');
  });

  it('Svg 与 G 直接渲染图形 children', () => {
    const node: ViewNode = {
      tag: 'Svg',
      props: { viewBox: '0 0 100 100' },
      children: [
        {
          tag: 'G',
          props: { transform: 'rotate(10 50 50)', opacity: 0.5 },
          children: [
            {
              tag: 'Rect',
              props: {
                x: 10,
                y: 10,
                width: 80,
                height: 80,
                fill: 'info',
              },
              children: [],
            },
          ],
        },
      ],
    };

    const html = renderToStaticMarkup(<ViewTree node={node} />);

    expect(html).toContain('<svg');
    expect(html).toContain('rotate(10 50 50)');
    expect(html).toContain('<rect');
    expect(html).toContain('fill="var(--iui-info)"');
  });

  it('Flashcard 使用明确的字符串正反面契约', () => {
    const node: ViewNode = {
      tag: 'Flashcard',
      props: { front: '问题', back: '答案', hint: '点我' },
      children: [],
    };

    const html = renderToStaticMarkup(<ViewTree node={node} />);

    expect(html).toContain('问题');
    expect(html).toContain('答案');
    expect(html).toContain('点我');
  });

  it('旧组件适配器不再向组件提供模糊的 renderNode', () => {
    const seen: Record<string, unknown>[] = [];
    const registry = new ComponentRegistry().register(
      adaptLegacyComponent({
        name: 'PureLegacy',
        props: z.object({}),
        component: (context: Record<string, unknown>) => {
          seen.push(context);
          return '纯组件';
        },
      }),
    );
    const node: ViewNode = { tag: 'PureLegacy', props: {}, children: [] };

    const html = renderToStaticMarkup(
      <ViewTree node={node} registry={registry} />,
    );

    expect(html).toContain('纯组件');
    expect(seen).toHaveLength(1);
    expect(seen[0]).not.toHaveProperty('renderNode');
  });
});
