// @vitest-environment jsdom

import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ViewTree } from '@/components/cuteui/ViewTree';
import type { JsonValue, ViewNode } from '@/lib/cuteui/protocol';
import { componentRegistry } from '../component-registry';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function render(node: ViewNode): string {
  return renderToStaticMarkup(<ViewTree node={node} />);
}

afterEach(() => {
  document.body.innerHTML = '';
});

describe('basic cute-ui components', () => {
  it('registers Progress, EmptyState, Alert and Avatar', () => {
    for (const name of ['Progress', 'EmptyState', 'Alert', 'Avatar']) {
      expect(componentRegistry.has(name), name).toBe(true);
    }
  });

  it('clamps Progress value and shows label with percent', () => {
    const html = render({
      tag: 'Progress',
      props: { value: 128, label: '上传进度' },
      children: [],
    });
    expect(html).toContain('上传进度');
    expect(html).toContain('100%');
    expect(html).toContain('aria-valuenow="100"');
    const low = render({ tag: 'Progress', props: { value: -5 }, children: [] });
    expect(low).toContain('0%');
  });

  it('renders Alert in four tones', () => {
    for (const tone of ['info', 'success', 'warning', 'danger']) {
      const html = render({
        tag: 'Alert',
        props: { tone, title: '标题', description: '说明' },
        children: [],
      });
      expect(html).toContain(`cute-alert is-${tone}`);
      expect(html).toContain('说明');
    }
    expect(componentRegistry.validate('Alert', { tone: 'purple' }).ok).toBe(false);
  });

  it('falls back to initials when Avatar has no image', () => {
    expect(render({ tag: 'Avatar', props: { name: '王小明' }, children: [] })).toContain('王');
    expect(render({ tag: 'Avatar', props: { name: 'Ada Lovelace', size: 'lg' }, children: [] })).toContain('AL');
    const withImage = render({
      tag: 'Avatar',
      props: { src: 'https://example.com/a.png', name: '王' },
      children: [],
    });
    expect(withImage).toContain('<img');
    expect(withImage).toContain('https://example.com/a.png');
  });

  it('fires onAction from EmptyState button', async () => {
    const onEvent = vi.fn<(id: string, event: JsonValue) => void>();
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    await act(async () => {
      root.render(
        <ViewTree
          node={{
            tag: 'EmptyState',
            props: { icon: 'inbox', title: '暂无数据', description: '稍后再来', actionLabel: '重试' },
            children: [],
            handlers: { onAction: 'h:empty:onAction' },
          }}
          onEvent={onEvent}
        />,
      );
    });
    expect(container.textContent).toContain('暂无数据');
    const button = container.querySelector('button');
    await act(async () => button?.click());
    expect(onEvent).toHaveBeenCalledWith('h:empty:onAction', {});
    await act(async () => root.unmount());
  });
});
