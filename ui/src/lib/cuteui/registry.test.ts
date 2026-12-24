import { describe, expect, it } from 'vitest';
import { coreRegistry } from './components/core';
import { buildCuteUiPrompt } from './prompt';
import { buildComponentCatalog, ComponentRegistry, defineComponent, formatComponentSignature } from './registry';
import { DEFAULT_TAGS } from './runtime/sandbox';
import { z } from 'zod/v4';

describe('ComponentRegistry', () => {
  it('contains the 15 core components', () => {
    expect(coreRegistry.names().sort()).toEqual(
      [
        'Button',
        'Card',
        'Checkbox',
        'Grid',
        'Heading',
        'Input',
        'MetricCard',
        'Row',
        'Select',
        'Slider',
        'Stack',
        'Switch',
        'Table',
        'Text',
        'Textarea',
      ].sort(),
    );
  });

  it('keeps the sandbox default tags in sync with the core registry', () => {
    expect([...DEFAULT_TAGS].sort()).toEqual(coreRegistry.names().sort());
  });

  it('validates props with zod and reports issues', () => {
    const ok = coreRegistry.validate('MetricCard', { title: '总浏览', value: '48,200' });
    expect(ok.ok).toBe(true);

    const bad = coreRegistry.validate('MetricCard', { title: 123 });
    expect(bad.ok).toBe(false);
    if (!bad.ok) {
      expect(bad.issues.length).toBeGreaterThan(0);
    }
  });

  it('reports unknown components', () => {
    const result = coreRegistry.validate('Nope', {});
    expect(result.ok).toBe(false);
    if (!result.ok) expect(result.issues[0]).toContain('未知组件');
  });

  it('formats signatures from zod schemas for prompt catalogs', () => {
    const Demo = defineComponent({
      name: 'Demo',
      description: '演示组件',
      props: z.object({ title: z.string(), count: z.number().optional() }),
      events: ['onClick'],
      component: () => null,
    });
    const registry = new ComponentRegistry().register(Demo);
    const signature = formatComponentSignature(registry.get('Demo')!);
    expect(signature).toContain('Demo(title: string, count?: number)');
    expect(signature).toContain('onClick');
    expect(buildComponentCatalog(registry)).toBe(signature);
  });

  it('keeps enum values and nested object shapes in signatures', () => {
    const Demo = defineComponent({
      name: 'Demo',
      description: '嵌套参数',
      props: z.object({
        mode: z.enum(['small', 'large']),
        points: z.array(z.object({ x: z.number(), y: z.number().optional() })),
      }),
      component: () => null,
    });
    const registry = new ComponentRegistry().register(Demo);
    const signature = formatComponentSignature(registry.get('Demo')!);
    expect(signature).toContain('mode: "small" | "large"');
    expect(signature).toContain('points: array<{ x: number, y?: number }>');
  });

  it('rejects duplicate component names', () => {
    const Demo = defineComponent({
      name: 'Dup',
      description: '',
      props: z.object({}),
      component: () => null,
    });
    expect(() => new ComponentRegistry().register(Demo).register(Demo)).toThrow('重复注册');
  });
});

describe('buildCuteUiPrompt', () => {
  it('lists all core components generated from the registry', () => {
    const prompt = buildCuteUiPrompt();
    for (const name of coreRegistry.names()) {
      expect(prompt).toContain(name);
    }
    expect(prompt).toContain('cute-ui');
    expect(prompt).toContain('useValue');
    expect(prompt).toContain('get_ui_components');
    expect(prompt.length).toBeGreaterThan(1000);
  });
});
