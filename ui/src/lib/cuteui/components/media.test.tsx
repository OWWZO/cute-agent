// @vitest-environment jsdom

import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ViewTree } from '@/components/cuteui/ViewTree';
import type { ViewNode } from '@/lib/cuteui/protocol';
import { componentRegistry } from '../component-registry';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function imageNode(props: ViewNode['props']): ViewNode {
  return { tag: 'SearchImage', props, children: [] };
}

async function mount(node: ViewNode) {
  const container = document.createElement('div');
  document.body.appendChild(container);
  const root = createRoot(container);
  await act(async () => {
    root.render(<ViewTree node={node} />);
  });
  return {
    container,
    async unmount() {
      await act(async () => root.unmount());
    },
  };
}

afterEach(() => {
  document.body.innerHTML = '';
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

describe('Cute UI media components', () => {
  it('renders a ready http(s) image URL without searching', () => {
    const fetchSpy = vi.fn();
    vi.stubGlobal('fetch', fetchSpy);

    const html = renderToStaticMarkup(
      <ViewTree
        node={imageNode({
          src: 'https://example.com/photo.jpg',
          alt: '示例图片',
          aspectRatio: 16 / 9,
          radius: 'lg',
          fit: 'cover',
        })}
      />,
    );

    expect(html).toContain('<img');
    expect(html).toContain('src="https://example.com/photo.jpg"');
    expect(html).toContain('alt="示例图片"');
    expect(html).toContain('loading="lazy"');
    expect(html).toContain('decoding="async"');
    expect(html).not.toContain('iui-image-empty');
    expect(fetchSpy).not.toHaveBeenCalled();
  });

  it('keeps legacy query-only SearchImage valid and renders a placeholder', () => {
    const fetchSpy = vi.fn();
    vi.stubGlobal('fetch', fetchSpy);

    expect(componentRegistry.validate('SearchImage', { query: 'The Bund Shanghai' }).ok).toBe(true);

    const html = renderToStaticMarkup(
      <ViewTree
        node={imageNode({
          query: 'The Bund Shanghai',
          aspectRatio: 16 / 9,
          radius: 'lg',
        })}
      />,
    );

    expect(html).toContain('iui-image-empty');
    expect(html).toContain('aria-label="The Bund Shanghai"');
    expect(html).not.toContain('<img');
    expect(fetchSpy).not.toHaveBeenCalled();
  });

  it('rejects non-http image protocols without making a request', () => {
    const fetchSpy = vi.fn();
    vi.stubGlobal('fetch', fetchSpy);

    const html = renderToStaticMarkup(
      <ViewTree
        node={imageNode({
          src: 'javascript:alert(1)',
          alt: '危险地址',
        })}
      />,
    );

    expect(html).toContain('iui-image-empty');
    expect(html).not.toContain('<img');
    expect(fetchSpy).not.toHaveBeenCalled();
  });

  it('shows a placeholder after an image load failure instead of searching', async () => {
    const fetchSpy = vi.fn();
    vi.stubGlobal('fetch', fetchSpy);

    const view = await mount(
      imageNode({
        src: 'https://example.com/missing.jpg',
        alt: '上海外滩',
      }),
    );

    const image = view.container.querySelector('img');
    expect(image).not.toBeNull();
    await act(async () => {
      image!.dispatchEvent(new Event('error', { bubbles: true }));
    });

    expect(view.container.querySelector('img')).toBeNull();
    expect(view.container.querySelector('.iui-image-empty')).not.toBeNull();
    expect(fetchSpy).not.toHaveBeenCalled();
    await view.unmount();
  });
});
