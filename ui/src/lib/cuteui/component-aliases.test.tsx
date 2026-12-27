import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { ViewTree } from '@/components/cuteui/ViewTree';
import {
  componentRegistry,
  CUTE_UI_RENDER_TAGS,
  CUTE_UI_TAGS,
} from './component-registry';
import type { ViewNode } from './protocol';

const ALIASES = [
  ['Scene', 'Canvas'],
  ['Tag', 'Badge'],
  ['Divider', 'Separator'],
  ['PieChart', 'Chart'],
  ['IconButton', 'Button'],
  ['Buttons', 'Box'],
  ['Col', 'Box'],
  ['Image', 'SearchImage'],
  ['Title', 'Heading'],
  ['Caption', 'Text'],
  ['Label', 'Text'],
  ['TextContent', 'Text'],
  ['BoldText', 'Text'],
  ['CardHeader', 'Heading'],
  ['InlineHeader', 'Heading'],
  ['SegmentedControl', 'RadioGroup'],
  ['TagBlock', 'Badge'],
  ['EntityList', 'Table'],
  ['BarChart', 'Chart'],
  ['LineChart', 'Chart'],
  ['AreaChart', 'Chart'],
  ['HorizontalBarChart', 'Chart'],
  ['RadialChart', 'Chart'],
  ['SingleStackedBarChart', 'Chart'],
  ['ScatterChart', 'Chart'],
  ['MiniBarChart', 'Sparkline'],
  ['MiniLineChart', 'Sparkline'],
  ['MiniAreaChart', 'Sparkline'],
  ['Chips', 'RadioGroup'],
  ['OptionCards', 'RadioGroup'],
  ['SwitchGroup', 'CheckBoxGroup'],
  ['Wizard', 'Steps'],
  ['SnippetCardBlock', 'CardGrid'],
  ['OverviewCardBlock', 'CardGrid'],
  ['ContextCardBlock', 'CardGrid'],
  ['CompositeCardBlock', 'CardGrid'],
  ['VisualCardBlock', 'CardGrid'],
  ['MetricIndicatorInline', 'MetricIndicator'],
  ['MetricIndicatorWithStrikethrough', 'MetricIndicator'],
  ['ImageTextLarge', 'ImageText'],
  ['MapMarker', 'Map'],
  ['Code', 'CodeBlock'],
  ['TextCallout', 'Callout'],
  ['ImageBlock', 'SearchImage'],
  ['MarkDownRenderer', 'Markdown'],
] as const;

describe('hidden component aliases', () => {
  it('keeps old names out of the model catalog but available for replay', () => {
    for (const [from, to] of ALIASES) {
      expect(CUTE_UI_TAGS, from).not.toContain(from);
      expect(CUTE_UI_RENDER_TAGS, from).toContain(from);
      expect(componentRegistry.has(from), from).toBe(true);
      expect(componentRegistry.has(to), to).toBe(true);
    }
  });

  it('normalizes old props into the merged component shapes', () => {
    expect(
      componentRegistry.validate('Tag', { text: 'GPU', variant: 'purple' }),
    ).toMatchObject({
      ok: true,
      value: { text: 'GPU', color: 'info' },
    });
    expect(
      componentRegistry.validate('PieChart', {
        labels: ['A'],
        values: [1],
      }),
    ).toMatchObject({
      ok: true,
      value: {
        type: 'pie',
        data: [{ category: 'A', value: 1 }],
        x: 'category',
        series: ['value'],
      },
    });
    expect(
      componentRegistry.validate('SearchImage', { query: '海边' }),
    ).toMatchObject({
      ok: true,
      value: { src: '', alt: '海边' },
    });
    expect(
      componentRegistry.validate('Buttons', { direction: 'column', gap: 12 }),
    ).toMatchObject({
      ok: true,
      value: { direction: 'col', gap: 3, wrap: true },
    });
    expect(componentRegistry.validate('Wizard', { items: ['填写', '确认'], current: 0 })).toEqual({
      ok: true,
      value: { items: [{ title: '填写' }, { title: '确认' }], current: 1 },
    });
    expect(
      componentRegistry.validate('BarChart', {
        labels: ['一月'],
        series: [{ category: '销量', values: [120] }],
      }),
    ).toMatchObject({
      ok: true,
      value: {
        type: 'bar',
        data: [{ category: '一月', 销量: 120 }],
        x: 'category',
        series: ['销量'],
      },
    });
    expect(
      componentRegistry.validate('Code', { code: 'const a = 1', language: 'ts' }),
    ).toMatchObject({
      ok: true,
      value: { codeString: 'const a = 1', language: 'ts' },
    });
    expect(
      componentRegistry.validate('ImageBlock', {
        src: 'https://example.com/a.png',
      }),
    ).toMatchObject({
      ok: true,
      value: { src: 'https://example.com/a.png', alt: '' },
    });
    expect(
      componentRegistry.validate('MarkDownRenderer', { textMarkdown: '# 标题' }),
    ).toMatchObject({
      ok: true,
      value: { text: '# 标题' },
    });
    expect(
      componentRegistry.validate('SnippetCardBlock', {
        items: [{ title: 'A' }],
      }),
    ).toMatchObject({
      ok: true,
      value: { variant: 'snippet' },
    });
    expect(
      componentRegistry.validate('MetricIndicatorInline', { value: '42' }),
    ).toMatchObject({
      ok: true,
      value: { variant: 'inline' },
    });
    expect(
      componentRegistry.validate('ImageTextLarge', {
        src: 'https://example.com/a.png',
        title: 'A',
      }),
    ).toMatchObject({
      ok: true,
      value: { size: 'large' },
    });
  });

  it('renders legacy nodes through the merged components', () => {
    const cases: Array<[ViewNode, string]> = [
      [{ tag: 'Tag', props: { text: 'GPU' }, children: [] }, 'GPU'],
      [{ tag: 'IconButton', props: { icon: 'star', label: '收藏' }, children: [] }, 'aria-label="收藏"'],
      [{ tag: 'Scene', props: { shapes: [] }, children: [] }, '<canvas'],
      [
        {
          tag: 'SnippetCardBlock',
          props: { items: [{ title: '卡片' }] },
          children: [],
        },
        '卡片',
      ],
      [
        { tag: 'MetricIndicatorInline', props: { value: '42' }, children: [] },
        '42',
      ],
      [
        {
          tag: 'ImageTextLarge',
          props: { src: 'https://example.com/a.png', title: '标题' },
          children: [],
        },
        '标题',
      ],
    ];
    for (const [node, expected] of cases) {
      expect(renderToStaticMarkup(<ViewTree node={node} />)).toContain(expected);
    }
  });
});
