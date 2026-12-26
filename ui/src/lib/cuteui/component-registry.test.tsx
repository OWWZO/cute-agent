import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { ViewTree } from '@/components/cuteui/ViewTree';
import { componentRegistry, CUTE_UI_TAGS } from './component-registry';
import { buildCuteUiPrompt } from './prompt';
import type { ViewNode } from './protocol';

describe('componentRegistry', () => {
  it('registers the core and reusable visual components without duplicate names', () => {
    expect(CUTE_UI_TAGS.length).toBeGreaterThanOrEqual(65);
    expect(new Set(CUTE_UI_TAGS).size).toBe(CUTE_UI_TAGS.length);
    expect(CUTE_UI_TAGS).toEqual(
      expect.arrayContaining(['Stack', 'BarChart', 'SearchImage', 'Svg', 'Math']),
    );
  });

  it('accepts JSX children separately from the props object', () => {
    expect(componentRegistry.validate('Svg', { viewBox: '0 0 100 100' }).ok).toBe(true);
  });

  it('normalizes numeric SVG strings before validating props', () => {
    expect(
      componentRegistry.validate('Circle', {
        cx: '50',
        cy: '40',
        r: '20',
        fill: 'info',
      }),
    ).toMatchObject({
      ok: true,
      value: { cx: 50, cy: 40, r: 20, fill: 'info' },
    });
    expect(
      componentRegistry.validate('SvgText', {
        text: 'CPU',
        x: '10',
        y: '20',
        size: '14',
      }).ok,
    ).toBe(true);
    expect(
      componentRegistry.validate('Polyline', {
        points: '0,0 10,5 20,0',
        strokeWidth: '2',
      }),
    ).toMatchObject({
      ok: true,
      value: { points: '0,0 10,5 20,0', strokeWidth: 2 },
    });
  });

  it('normalizes common Badge colors and EntityList header sizing', () => {
    expect(componentRegistry.validate('Badge', { text: '完成', color: 'orange' })).toMatchObject({
      ok: true,
      value: { text: '完成', color: 'warning' },
    });
    expect(
      componentRegistry.validate('EntityList', {
        rows: [],
        size: 'small',
        header: { left: '规格', right: '说明' },
      }),
    ).toMatchObject({
      ok: true,
      value: {
        rows: [],
        size: 'default',
        header: { left: '规格', right: '说明' },
      },
    });
    expect(componentRegistry.validate('Tag', { text: 'GPU', variant: 'purple' })).toMatchObject({
      ok: true,
      value: { text: 'GPU', color: 'info' },
    });
  });

  it('validates nested ScatterChart and BarChart data shapes', () => {
    expect(
      componentRegistry.validate('ScatterChart', {
        datasets: [{ name: '数据点', points: [{ x: 1, y: 2 }] }],
      }).ok,
    ).toBe(true);
    expect(
      componentRegistry.validate('ScatterChart', {
        datasets: [{ label: '数据点', points: [[1, 2]] }],
      }).ok,
    ).toBe(false);
    expect(
      componentRegistry.validate('BarChart', {
        labels: ['一月'],
        series: [{ category: '销量', values: [120] }],
      }).ok,
    ).toBe(true);
  });

  it('renders an adapted visual component through the JS view tree', () => {
    const node: ViewNode = {
      tag: 'Svg',
      props: { viewBox: '0 0 100 100' },
      children: [
        {
          tag: 'Circle',
          props: { cx: 50, cy: 50, r: 20, fill: 'info' },
          children: [],
        },
      ],
    };
    const html = renderToStaticMarkup(<ViewTree node={node} />);
    expect(html).toContain('<svg');
    expect(html).toContain('<circle');
  });

  it('generates the prompt catalog from the complete registry', () => {
    const prompt = buildCuteUiPrompt(componentRegistry);
    expect(prompt).toContain('BarChart(');
    expect(prompt).toContain('SearchImage(');
  });

  it('keeps Tabs, Form and Chart in the resident prompt', () => {
    const prompt = buildCuteUiPrompt();
    expect(prompt).toContain('Tabs(');
    expect(prompt).toContain('Form(');
    expect(prompt).toContain('Chart(');
  });
});
