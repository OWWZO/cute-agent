import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const mocks = vi.hoisted(() => {
  const render = vi.fn();
  const createRoot = vi.fn(() => ({ render }));
  const initTheme = vi.fn();
  const installPageVisibilityGate = vi.fn();

  return {
    render,
    createRoot,
    initTheme,
    installPageVisibilityGate,
  };
});

vi.mock('./App', () => ({
  default: () => null,
}));

vi.mock('react-dom/client', () => ({ createRoot: mocks.createRoot }));

// 入口静态拉 lib/motion（→ motion/react）等重模块，只测挂载契约时
// 全量并行跑 import 会超过默认 5s 超时（单跑约 1.1s、全量曾 5013ms 超时）。
// 把入口的副作用依赖 mock 掉并断言它们被调用，挂载断言不变。
vi.mock('@/lib/theme', () => ({ initTheme: mocks.initTheme }));
vi.mock('@/lib/motion', () => ({
  installPageVisibilityGate: mocks.installPageVisibilityGate,
}));
vi.mock('./lib/openui/disableDevtools', () => ({}));
// 样式表同理：global.css 等经 Tailwind 插件 transform 是 import 耗时的
// 剩余大头，挂载契约不依赖样式内容，全部 mock 成空模块。
vi.mock('./global.css', () => ({}));
vi.mock('./components/Dialogue/markdown/markdown.css', () => ({}));
vi.mock('./components/ChatView/workspace-composer.css', () => ({}));
vi.mock('./components/Dialogue/tools/tool-rows.css', () => ({}));
vi.mock('./components/Dialogue/thinking-detail.css', () => ({}));
vi.mock('./components/Dialogue/attention-cards.css', () => ({}));
vi.mock('./styles/motion-utilities.css', () => ({}));

describe('main entry', () => {
  beforeEach(() => {
    mocks.render.mockClear();
    mocks.createRoot.mockClear();
    mocks.initTheme.mockClear();
    mocks.installPageVisibilityGate.mockClear();
    const rootElement = { id: 'root' };
    Object.defineProperty(globalThis, 'document', {
      configurable: true,
      value: { getElementById: vi.fn((id: string) => (id === 'root' ? rootElement : null)) },
    });
    vi.resetModules();
  });

  afterEach(() => {
    Reflect.deleteProperty(globalThis, 'document');
  });

  it('挂载应用到 #root', async () => {
    await import('./main');

    expect(mocks.createRoot).toHaveBeenCalledWith(expect.objectContaining({ id: 'root' }));
    expect(mocks.render).toHaveBeenCalledTimes(1);
    expect(mocks.initTheme).toHaveBeenCalledTimes(1);
    expect(mocks.installPageVisibilityGate).toHaveBeenCalledTimes(1);
  });
});
