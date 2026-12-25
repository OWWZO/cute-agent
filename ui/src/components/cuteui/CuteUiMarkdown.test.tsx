// @vitest-environment jsdom

import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  registerGenUiActionAdapters,
  resetGenUiActionAdapters,
} from '@/components/genui/genUiActionBus';
import { CuteUiMarkdown } from './CuteUiMarkdown';

const repairCuteUiSource = vi.hoisted(() => vi.fn());
const loadCuteUiRepairIntents = vi.hoisted(() => vi.fn());
const saveCuteUiRepairIntents = vi.hoisted(() => vi.fn());

vi.mock('@/components/openui/OpenUiMarkdown', () => ({
  OpenUiMarkdown: ({ content }: { content: string }) => (
    <div data-testid="markdown">{content}</div>
  ),
}));

vi.mock('@/lib/openui/loadOpenUiStyles', () => ({
  loadOpenUiStyles: async () => undefined,
}));

vi.mock('@/lib/cuteui/compile-client', async () => {
  const { compileSource } = await import('@/lib/cuteui/compile');
  const scheduler = {
    request: async (_blockId: string, source: string, final: boolean) =>
      compileSource(source, { final }),
    drop: () => undefined,
  };
  return { getSharedCompileScheduler: () => scheduler };
});

vi.mock('@/lib/cuteui/runtime/shared-pool', async () => {
  const { BlockRuntimePool, createInProcessTransport } = await import(
    '@/lib/cuteui/runtime/block-runtime'
  );
  const { CUTE_UI_TAGS } = await import('@/lib/cuteui/component-registry');
  const pool = new BlockRuntimePool(
    () => createInProcessTransport({ tags: CUTE_UI_TAGS }),
    6,
  );
  return { getSharedRuntimePool: () => pool };
});

vi.mock('@/services/cuteUiRepair', () => ({
  repairCuteUiSource,
  loadCuteUiRepairIntents,
  saveCuteUiRepairIntents,
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

async function waitFor(assertion: () => void) {
  for (let attempt = 0; attempt < 100; attempt++) {
    try {
      assertion();
      return;
    } catch {
      await act(async () => {
        await new Promise((resolve) => setTimeout(resolve, 10));
      });
    }
  }
  assertion();
}

afterEach(() => {
  document.body.innerHTML = '';
  resetGenUiActionAdapters();
  vi.useRealTimers();
});

beforeEach(() => {
  repairCuteUiSource.mockReset();
  repairCuteUiSource.mockResolvedValue({ status: 'disabled', blocks: [] });
  loadCuteUiRepairIntents.mockReset();
  loadCuteUiRepairIntents.mockResolvedValue([]);
  saveCuteUiRepairIntents.mockReset();
  saveCuteUiRepairIntents.mockResolvedValue(false);
});

describe('CuteUiMarkdown', () => {
  it('caps ui blocks at eight per message with a visible fallback', async () => {
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const block = '```cute-ui\nfunction Block() { return <Text>界面</Text>; }\n```\n\n';

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={block.repeat(9)}
          sessionId="session-limit"
          messageId="message-limit"
        />,
      );
    });

    await waitFor(() => {
      expect(container.textContent).toContain('最多显示 8 个智能界面块');
      expect(container.textContent).toContain('已省略其余 1 个');
      expect(container.querySelectorAll('.cute-ui-block')).toHaveLength(8);
    });
    await act(async () => root.unmount());
  });

  it('compiles, runs and interacts with a cute-ui fence end to end', async () => {
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const content = `前面的说明

\`\`\`cute-ui
function Block() {
  const [n, setN] = useState(0);
  return (
    <Stack>
      <Text>{n}</Text>
      <Button onClick={() => setN(n + 1)}>加一</Button>
    </Stack>
  );
}
\`\`\`
`;

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={content}
          sessionId="session-1"
          messageId="message-1"
        />,
      );
    });

    await waitFor(() => {
      expect(container.querySelector('button')?.textContent).toBe('加一');
      expect(container.textContent).toContain('0');
    });

    await act(async () => {
      container
        .querySelector('button')!
        .dispatchEvent(new MouseEvent('click', { bubbles: true }));
    });
    await waitFor(() => {
      expect(container.textContent).toContain('1');
    });

    await act(async () => root.unmount());
  });

  it('shares useValue across two blocks in the same message', async () => {
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const content = `\`\`\`cute-ui
function Block() {
  const [n, setN] = useValue('sharedCounter', 0);
  return <Button onClick={() => setN(n + 1)}>加一</Button>;
}
\`\`\`

\`\`\`cute-ui
function Block() {
  const [n] = useValue('sharedCounter', 0);
  return <Text>{n}</Text>;
}
\`\`\`
`;

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={content}
          sessionId="session-1"
          messageId="message-shared"
        />,
      );
    });

    await waitFor(() => {
      const blocks = container.querySelectorAll('.cute-ui-block');
      expect(blocks).toHaveLength(2);
      expect(blocks[1]?.textContent).toContain('0');
    });

    await act(async () => {
      container
        .querySelector('button')!
        .dispatchEvent(new MouseEvent('click', { bubbles: true }));
    });
    await waitFor(() => {
      const blocks = container.querySelectorAll('.cute-ui-block');
      expect(blocks[1]?.textContent).toContain('1');
    });

    await act(async () => root.unmount());
  });

  it('runs host actions only after the user clicks', async () => {
    const sendMessage = vi.fn();
    registerGenUiActionAdapters({ sendMessage });
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const content = `\`\`\`cute-ui
function Block() {
  toAssistant('渲染时不应该发送');
  return <Button onClick={() => toAssistant('展开详情')}>展开</Button>;
}
\`\`\`
`;

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={content}
          sessionId="session-action"
          messageId="message-action"
        />,
      );
    });
    await waitFor(() => {
      expect(container.querySelector('button')?.textContent).toBe('展开');
    });
    expect(sendMessage).not.toHaveBeenCalled();

    await act(async () => {
      container
        .querySelector('button')!
        .dispatchEvent(new MouseEvent('click', { bubbles: true }));
    });
    await waitFor(() => {
      expect(sendMessage).toHaveBeenCalledWith(
        { content: '来自智能界面：\n展开详情' },
        expect.objectContaining({ sessionId: 'session-action', messageId: 'message-action' }),
      );
    });

    await act(async () => root.unmount());
  });

  it('does not let automatic timer ticks trigger host actions', async () => {
    const sendMessage = vi.fn();
    registerGenUiActionAdapters({ sendMessage });
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const content = `\`\`\`cute-ui
function Block() {
  return <Timer seconds={1} onChange={() => toAssistant('计时结束')} />;
}
\`\`\`
`;

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={content}
          sessionId="session-timer"
          messageId="message-timer"
        />,
      );
    });
    await waitFor(() => {
      expect(container.textContent).toContain('开始');
    });

    await act(async () => {
      container
        .querySelectorAll('button')[0]
        ?.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    });
    await act(async () => {
      await new Promise((resolve) => window.setTimeout(resolve, 1100));
    });
    expect(sendMessage).not.toHaveBeenCalled();

    await act(async () => {
      container
        .querySelectorAll('button')[1]
        ?.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    });
    await waitFor(() => {
      expect(sendMessage).toHaveBeenCalledWith(
        { content: '来自智能界面：\n计时结束' },
        expect.objectContaining({
          sessionId: 'session-timer',
          messageId: 'message-timer',
        }),
      );
    });

    await act(async () => root.unmount());
  });

  it('leaves the repairing state after the repair budget expires', async () => {
    repairCuteUiSource.mockImplementation(
      (_code: string, _diagnostics: unknown, options: { signal: AbortSignal }) =>
        new Promise((_resolve, reject) => {
          options.signal.addEventListener(
            'abort',
            () => reject(new DOMException('Aborted', 'AbortError')),
            { once: true },
          );
        }),
    );
    vi.useFakeTimers();
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const content = `\`\`\`cute-ui
function Block() {
  useEffect(() => {}, []);
  return <Button>不会出现</Button>;
}
\`\`\`
`;

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={content}
          sessionId="session-timeout"
          messageId="message-timeout"
        />,
      );
    });
    for (let attempt = 0; attempt < 12; attempt += 1) {
      await act(async () => {
        await Promise.resolve();
      });
    }
    expect(container.textContent).toContain('正在自动修复');

    await act(async () => {
      await vi.advanceTimersByTimeAsync(45_001);
    });
    for (let attempt = 0; attempt < 6; attempt += 1) {
      await act(async () => {
        await Promise.resolve();
      });
    }

    expect(container.textContent).toContain('界面暂时无法显示');
    expect(container.textContent).not.toContain('正在自动修复');
    await act(async () => root.unmount());
  });

  it('asks the backend for a JS patch after a compile error and reruns it', async () => {
    repairCuteUiSource.mockResolvedValue({
      status: 'intent_ok',
      blocks: [
        {
          searchText: 'useEffect(() => {}, []);',
          replaceText: 'const ready = true;',
        },
      ],
    });
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const content = `\`\`\`cute-ui
function Block() {
  useEffect(() => {}, []);
  return <Button>修复完成</Button>;
}
\`\`\`
`;

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={content}
          sessionId="session-repair"
          messageId="message-repair"
        />,
      );
    });
    await waitFor(() => {
      expect(container.querySelector('button')?.textContent).toBe('修复完成');
    });
    expect(repairCuteUiSource).toHaveBeenCalledWith(
      expect.stringContaining('useEffect'),
      expect.arrayContaining([
        expect.objectContaining({ phase: 'compile', errorType: 'banned-api' }),
      ]),
      expect.any(Object),
    );
    await waitFor(() => {
      expect(saveCuteUiRepairIntents).toHaveBeenCalledWith(
        'session-repair',
        'message-repair',
        expect.stringMatching(/^[0-9a-f]{64}$/),
        expect.arrayContaining([
          expect.objectContaining({ searchText: 'useEffect(() => {}, []);' }),
        ]),
        undefined,
      );
    });

    await act(async () => root.unmount());
  });

  it('replays saved repair intents without calling the repair model again', async () => {
    loadCuteUiRepairIntents.mockResolvedValue([
      {
        searchText: 'useEffect(() => {}, []);',
        replaceText: 'const ready = true;',
      },
    ]);
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const content = `\`\`\`cute-ui
function Block() {
  useEffect(() => {}, []);
  return <Button>重放成功</Button>;
}
\`\`\`
`;

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={content}
          sessionId="session-replay"
          messageId="message-replay"
        />,
      );
    });
    await waitFor(() => {
      expect(container.querySelector('button')?.textContent).toBe('重放成功');
    });
    expect(loadCuteUiRepairIntents).toHaveBeenCalledWith(
      'session-replay',
      'message-replay',
      expect.stringMatching(/^[0-9a-f]{64}$/),
      expect.any(AbortSignal),
    );
    expect(repairCuteUiSource).not.toHaveBeenCalled();

    await act(async () => root.unmount());
  });

  it('repairs a sandbox runtime error and keeps the fallback visible meanwhile', async () => {
    repairCuteUiSource.mockResolvedValue({
      status: 'intent_ok',
      blocks: [
        {
          searchText: "throw new Error('boom');",
          replaceText: "return <Button>运行正常</Button>;",
        },
      ],
    });
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const content = `\`\`\`cute-ui
function Block() {
  throw new Error('boom');
}
\`\`\`
`;

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={content}
          sessionId="session-runtime-repair"
          messageId="message-runtime-repair"
        />,
      );
    });
    await waitFor(() => {
      expect(container.querySelector('button')?.textContent).toBe('运行正常');
    });
    expect(repairCuteUiSource).toHaveBeenCalledWith(
      expect.stringContaining("throw new Error('boom')"),
      expect.arrayContaining([
        expect.objectContaining({ phase: 'runtime', errorType: 'runtime' }),
      ]),
      expect.any(Object),
    );

    await act(async () => root.unmount());
  });

  it('does not flash a final error while the streaming fence is still open', async () => {
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const openContent = `\`\`\`cute-ui
function Block() {
  useEffect(() => {}, []);
  return <Button>稍后出现</Button>;
}
`;

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={openContent}
          streaming
          sessionId="session-streaming"
          messageId="message-streaming"
        />,
      );
    });
    await waitFor(() => {
      expect(container.textContent).toContain('正在准备界面');
      expect(container.textContent).not.toContain('界面暂时无法显示');
    });

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={`${openContent}\`\`\`\n`}
          sessionId="session-streaming"
          messageId="message-streaming"
        />,
      );
    });
    await waitFor(() => {
      expect(container.querySelector('[data-cute-error="message"]')).not.toBeNull();
      expect(container.textContent).toContain('自动修复未启用');
    });

    await act(async () => root.unmount());
  });

  it('shows an explicit failure when backend repair is disabled', async () => {
    repairCuteUiSource.mockResolvedValue({ status: 'disabled', blocks: [] });
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const content = `\`\`\`cute-ui
function Block() {
  useEffect(() => {}, []);
  return <Button>修不好</Button>;
}
\`\`\`
`;

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={content}
          sessionId="session-repair-disabled"
          messageId="message-repair-disabled"
        />,
      );
    });
    await waitFor(() => {
      expect(container.textContent).toContain('自动修复未启用');
      expect(container.querySelector('[data-cute-error="message"]')).not.toBeNull();
    });
    expect(repairCuteUiSource).toHaveBeenCalled();

    await act(async () => root.unmount());
  });

  it('shows budget exhaustion after two unsuccessful repair attempts', async () => {
    repairCuteUiSource.mockResolvedValue({ status: 'intent_empty', blocks: [] });
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const content = `\`\`\`cute-ui
function Block() {
  useEffect(() => {}, []);
  return <Button>还是修不好</Button>;
}
\`\`\`
`;

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={content}
          sessionId="session-repair-exhausted"
          messageId="message-repair-exhausted"
        />,
      );
    });
    await waitFor(() => {
      expect(container.textContent).toContain('修复预算已耗尽');
    });
    expect(repairCuteUiSource).toHaveBeenCalledTimes(2);

    await act(async () => root.unmount());
  });

  it('shows an explicit failure for an empty final fence instead of preparing forever', async () => {
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const content = '```cute-ui\n\n```\n';

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={content}
          sessionId="session-empty"
          messageId="message-empty"
        />,
      );
    });
    await waitFor(() => {
      expect(container.querySelector('[data-cute-error]')).not.toBeNull();
      expect(container.textContent).not.toContain('正在准备界面');
    });

    await act(async () => root.unmount());
  });
});
