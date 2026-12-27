import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { ViewTree } from '@/components/cuteui/ViewTree';
import { componentRegistry, CUTE_UI_TAGS } from '../component-registry';
import type { ViewNode } from '../protocol';

const ADVANCED_NAMES = [
  'Canvas',
  'DrawingBoard',
  'Dots',
  'Motion',
  'PointCloud',
  'Model3D',
  'GraphView',
  'LiveChart',
  'VirtualTable',
  'ColorPicker',
  'DateRangePicker',
  'Rating',
  'FileUpload',
  'CodeEditor',
  'RichTextEditor',
  'DragSortList',
  'KanbanBoard',
  'AudioWaveform',
  'VideoChapters',
  'ImageAnnotation',
  'ImageCompare',
  'TreeView',
  'TimelineView',
  'DiffView',
];

describe('advanced Cute UI components', () => {
  it('registers all advanced component names without duplicates', () => {
    expect(new Set(CUTE_UI_TAGS).size).toBe(CUTE_UI_TAGS.length);
    expect(CUTE_UI_TAGS).toEqual(expect.arrayContaining(ADVANCED_NAMES));
    expect(CUTE_UI_TAGS).not.toContain('Scene');
    expect(CUTE_UI_TAGS).toContain('Steps');
    expect(CUTE_UI_TAGS).not.toContain('Wizard');
    expect(componentRegistry.aliasNames()).toContain('Wizard');
  });

  it('validates representative component props and events', () => {
    expect(
      componentRegistry.validate('Canvas', {
        shapes: [{ type: 'rect', x: 0, y: 0, width: 120, height: 60, fill: 'info' }],
        animation: 'pulse',
      }).ok,
    ).toBe(true);
    expect(
      componentRegistry.validate('VirtualTable', {
        columns: [{ key: 'name', label: '名称' }],
        rows: [{ name: 'CPU' }],
      }).ok,
    ).toBe(true);
    expect(
      componentRegistry.validate('CodeEditor', {
        language: 'typescript',
        value: 'const answer = 42;',
      }).ok,
    ).toBe(true);
    expect(componentRegistry.get('GraphView')?.events).toEqual(['onSelect']);
    expect(componentRegistry.get('DragSortList')?.events).toEqual(['onChange']);
    expect(componentRegistry.get('VideoChapters')?.events).toEqual(['onChapterChange']);
  });

  it('renders canvas, graph, virtual table, tree, and diff through ViewTree', () => {
    const cases: ViewNode[] = [
      {
        tag: 'Canvas',
        props: {
          shapes: [{ type: 'circle', cx: 20, cy: 20, r: 12, fill: 'info' }],
        },
        children: [],
      },
      {
        tag: 'GraphView',
        props: {
          nodes: [
            { id: 'a', label: '输入' },
            { id: 'b', label: '输出' },
          ],
          edges: [{ from: 'a', to: 'b' }],
        },
        children: [],
      },
      {
        tag: 'VirtualTable',
        props: {
          columns: [{ key: 'name', label: '名称' }],
          rows: [{ name: 'CPU' }],
        },
        children: [],
      },
      {
        tag: 'TreeView',
        props: {
          nodes: [
            {
              id: 'root',
              label: '根节点',
              children: [{ id: 'child', label: '子节点' }],
            },
          ],
          defaultExpanded: ['root'],
        },
        children: [],
      },
      {
        tag: 'DiffView',
        props: { before: 'a', after: 'b', mode: 'unified' },
        children: [],
      },
    ];

    const html = cases.map((node) => renderToStaticMarkup(<ViewTree node={node} />));
    expect(html[0]).toContain('<canvas');
    expect(html[1]).toContain('输入');
    expect(html[1]).toContain('输出');
    expect(html[2]).toContain('名称');
    expect(html[3]).toContain('子节点');
    expect(html[4]).toContain('is-remove');
    expect(html[4]).toContain('is-add');
  });
});
