// @vitest-environment jsdom

import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ViewTree } from '@/components/cuteui/ViewTree';
import type { JsonValue, ViewNode } from '@/lib/cuteui/protocol';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

async function mount(node: ViewNode, onEvent = vi.fn<(id: string, event: JsonValue) => void>()) {
  const container = document.createElement('div');
  document.body.appendChild(container);
  const root = createRoot(container);
  await act(async () => {
    root.render(<ViewTree node={node} onEvent={onEvent} />);
  });
  return {
    container,
    onEvent,
    async rerender(next: ViewNode) {
      await act(async () => {
        root.render(<ViewTree node={next} onEvent={onEvent} />);
      });
    },
    async unmount() {
      await act(async () => root.unmount());
    },
  };
}

afterEach(() => {
  document.body.innerHTML = '';
});

describe('Button label fallback (black blob regression)', () => {
  it('shows label-only text when children is the empty array ViewTree always passes', async () => {
    const view = await mount({
      tag: 'Button',
      props: { variant: 'solid', label: '继续采集' },
      children: [],
      handlers: { onClick: 'h:button' },
    });
    const button = view.container.querySelector('button');
    expect(button?.textContent).toBe('继续采集');
    await act(async () => button?.click());
    expect(view.onEvent).toHaveBeenCalledWith('h:button', {});
    await view.unmount();
  });

  it('updates a dynamic label on rerender', async () => {
    const node = (label: string): ViewNode => ({
      tag: 'Button',
      props: { variant: 'solid', label },
      children: [],
    });
    const view = await mount(node('继续采集'));
    expect(view.container.querySelector('button')?.textContent).toBe('继续采集');
    await view.rerender(node('暂停采集'));
    expect(view.container.querySelector('button')?.textContent).toBe('暂停采集');
    await view.unmount();
  });

  it('keeps icon+label as icon-only with label as accessible name', async () => {
    const view = await mount({
      tag: 'Button',
      props: { icon: 'star', label: '收藏' },
      children: [],
    });
    const button = view.container.querySelector('button');
    expect(button?.getAttribute('aria-label')).toBe('收藏');
    expect(button?.className).toContain('iui-icon-button');
    expect(button?.textContent).toBe('');
    await view.unmount();
  });

  it('prefers children over label when both are given', async () => {
    const view = await mount({
      tag: 'Button',
      props: { variant: 'solid', label: '旧标签' },
      children: ['子节点文字'],
    });
    expect(view.container.querySelector('button')?.textContent).toBe('子节点文字');
    await view.unmount();
  });

  it('never renders a silent empty blob without children, icon or label', async () => {
    const view = await mount({
      tag: 'Button',
      props: { variant: 'solid' },
      children: [],
    });
    const button = view.container.querySelector('button');
    expect(button?.textContent).toBe('按钮');
    expect(button?.getAttribute('aria-label')).toBe('按钮');
    await view.unmount();
  });
});

describe('Pressable radius normalization', () => {
  it.each([
    ['full', '999px'],
    ['lg', 'var(--iui-radius-lg)'],
    [12, '12px'],
    ['12', '12px'],
    ['12px', '12px'],
  ] as const)('accepts radius=%s and renders border-radius %s without diagnostics', async (radiusValue, expected) => {
    const view = await mount({
      tag: 'Pressable',
      props: { padding: 8, radius: radiusValue },
      children: [{ tag: 'Text', props: {}, children: ['信息'] }],
    });
    const el = view.container.querySelector<HTMLElement>('.iui-pressable');
    expect(el).not.toBeNull();
    expect(el?.style.borderRadius).toBe(expected);
    expect(view.container.textContent).toContain('信息');
    expect(view.container.textContent).not.toMatch(/诊断|invalid|radius/i);
    await view.unmount();
  });
});

describe('Pressable selected check reserve', () => {
  it('keeps padding in a CSS variable so selected reserve is not overridden inline', async () => {
    const view = await mount({
      tag: 'Pressable',
      props: { selected: true, padding: 12 },
      children: [{ tag: 'Text', props: {}, children: ['1. 快速跳转'] }],
    });
    const el = view.container.querySelector<HTMLElement>('.iui-pressable');
    expect(el?.className).toContain('is-selected');
    expect(el?.style.padding).toBe('');
    expect(el?.style.getPropertyValue('--iui-pressable-padding')).toBe('12px');
    await view.unmount();
  });
});
describe('visual audit regressions', () => {
  it('renders Switch as a true toggle input, distinct from Checkbox', async () => {
    const view = await mount({
      tag: 'Switch',
      props: { label: '自动保存', checked: true },
      children: [],
    });
    const input = view.container.querySelector<HTMLInputElement>('input[role="switch"]');
    expect(input?.className).toContain('iui-switch-input');
    expect(input?.checked).toBe(true);
    await view.unmount();
  });

  it('gives every Rating star an aria-label', async () => {
    const view = await mount({
      tag: 'Rating',
      props: { value: 3, max: 5, label: '满意度' },
      children: [],
    });
    const stars = [...view.container.querySelectorAll('button[role="radio"]')];
    expect(stars.map((star) => star.getAttribute('aria-label'))).toEqual([
      '1 星',
      '2 星',
      '3 星',
      '4 星',
      '5 星',
    ]);
    await view.unmount();
  });

  it('caps Dots cell size so few columns do not become giant circles', async () => {
    const view = await mount({
      tag: 'Dots',
      props: { values: [0.2, 0.5, 0.9, 0.7, 0.4, 0.8], rows: 2, cols: 3 },
      children: [],
    });
    const dots = view.container.querySelector<HTMLElement>('.cute-dots');
    expect(dots?.style.gridTemplateColumns).toContain('minmax(0px, 28px)');
    await view.unmount();
  });

  it('keeps VirtualTable head inside the scroll area so it cannot overflow the card', async () => {
    const view = await mount({
      tag: 'VirtualTable',
      props: {
        columns: [
          { key: 'id', label: '序号', width: 70 },
          { key: 'name', label: '名称' },
        ],
        rows: [{ id: 1, name: '甲' }],
        height: 240,
      },
      children: [],
    });
    const head = view.container.querySelector('.cute-virtual-head');
    expect(head?.closest('.cute-virtual-scroll')).not.toBeNull();
    await view.unmount();
  });
});
