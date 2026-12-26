import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';

// 静态渲染不跑 effect：把懒加载样式 mock 成已就绪，测的仍是库接线本身。
vi.mock('@/lib/openui/loadOpenUiStyles', () => ({
  isOpenUiStylesLoaded: () => true,
  loadOpenUiStyles: () => Promise.resolve(),
}));

import { OpenUiRender } from './OpenUiRender';
import {
  ensureLegacySpecLoaded,
  isLegacySpecLoaded,
  resolveOpenUiLibrary,
} from './openUiValidation';

const OFFICIAL_PROGRAM = `root = Stack([head, tag], "column", "m")
head = CardHeader("季度营收")
tag = Tag("+8.2%", null, "md", "success")`;

const LEGACY_PROGRAM = `root = Col([head], 4)
head = Title("旧程序", "lg")`;

const LEGACY_SEARCH_IMAGE_PROGRAM = `root = Col([head, photo], 4)
head = Title("旧图片消息", "lg")
photo = SearchImage("The Bund Shanghai", 1.2)`;

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('OpenUiRender library wiring', () => {
  it('renders an official program with official components', () => {
    const html = renderToStaticMarkup(<OpenUiRender text={OFFICIAL_PROGRAM} />);
    expect(html).toContain('季度营收');
    expect(html).toContain('8.2%');
  });

  it('loads the legacy spec lazily and picks the legacy library for old DSL', async () => {
    expect(resolveOpenUiLibrary(OFFICIAL_PROGRAM)).toBe('official');
    expect(isLegacySpecLoaded()).toBe(false);
    expect(resolveOpenUiLibrary(LEGACY_PROGRAM)).toBe('official');

    await ensureLegacySpecLoaded();

    expect(isLegacySpecLoaded()).toBe(true);
    expect(resolveOpenUiLibrary(LEGACY_PROGRAM)).toBe('legacy');
  });

  it('renders the legacy program through the legacy library', () => {
    const html = renderToStaticMarkup(
      <OpenUiRender text={LEGACY_PROGRAM} libraryKind="legacy" />
    );
    expect(html).toContain('旧程序');
  });

  it('renders a legacy SearchImage query as a placeholder without searching', () => {
    const fetchSpy = vi.fn();
    vi.stubGlobal('fetch', fetchSpy);

    const html = renderToStaticMarkup(
      <OpenUiRender text={LEGACY_SEARCH_IMAGE_PROGRAM} libraryKind="legacy" />
    );

    expect(html).toContain('旧图片消息');
    expect(html).toContain('iui-image-empty');
    expect(html).not.toContain('<img');
    expect(fetchSpy).not.toHaveBeenCalled();
  });

  it('keeps painting a rooted program when one prop is invalid', () => {
    const program = `root = Stack([head, filters], "column", "m")
head = CardHeader("标题还在")
filters = Stack([Tag("筛选")], "row", "s", "wrap")`;

    const html = renderToStaticMarkup(<OpenUiRender text={program} streaming />);
    expect(html).toContain('标题还在');
  });
});
