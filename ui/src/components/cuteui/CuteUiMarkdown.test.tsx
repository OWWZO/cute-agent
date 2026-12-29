// @vitest-environment jsdom

import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  registerGenUiActionAdapters,
  resetGenUiActionAdapters,
} from '@/components/genui/genUiActionBus';
import { MAX_CUTEUI_REPAIR_BUDGET_MS } from '@/lib/cuteui/limits';
import { CuteUiMarkdown, peekCompiled, rememberCompiled } from './CuteUiMarkdown';

const repairCuteUiSource = vi.hoisted(() => vi.fn());
const loadCuteUiRepairIntents = vi.hoisted(() => vi.fn());
const saveCuteUiRepairIntents = vi.hoisted(() => vi.fn());
const compileGate = vi.hoisted(() => vi.fn<() => Promise<void>>());
const compileRequests = vi.hoisted(
  () => [] as Array<{ blockId: string; source: string; final: boolean }>,
);

vi.mock('@/components/cuteui/AssistantMarkdown', () => ({
  AssistantMarkdown: ({ content }: { content: string }) => (
    <div data-testid="markdown">{content}</div>
  ),
}));

vi.mock('@/lib/cuteui/loadCuteUiStyles', () => ({
  loadCuteUiStyles: async () => undefined,
}));

vi.mock('@/lib/cuteui/compile-client', async () => {
  const { compileSource } = await import('@/lib/cuteui/compile');
  const scheduler = {
    request: async (blockId: string, source: string, final: boolean) => {
      compileRequests.push({ blockId, source, final });
      await compileGate();
      return compileSource(source, { final });
    },
    drop: () => undefined,
  };
  return { getSharedCompileScheduler: () => scheduler };
});

vi.mock('@/lib/cuteui/runtime/shared-pool', async () => {
  const { BlockRuntimePool, createInProcessTransport } = await import(
    '@/lib/cuteui/runtime/block-runtime'
  );
  const { CUTE_UI_RENDER_TAGS } = await import('@/lib/cuteui/component-registry');
  const pool = new BlockRuntimePool(
    () => createInProcessTransport({ tags: CUTE_UI_RENDER_TAGS }),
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
  compileRequests.length = 0;
  compileGate.mockReset();
  repairCuteUiSource.mockReset();
  repairCuteUiSource.mockResolvedValue({ status: 'disabled', blocks: [] });
  loadCuteUiRepairIntents.mockReset();
  loadCuteUiRepairIntents.mockResolvedValue([]);
  saveCuteUiRepairIntents.mockReset();
  saveCuteUiRepairIntents.mockResolvedValue(false);
});

describe('CuteUiMarkdown', () => {
  it('publishes a usable prefix when the next chunk arrives during compilation', async () => {
    const container = document.createElement('div');
    const root = createRoot(container);
    const start = '\u0060\u0060\u0060cute-ui\nfunction Block() {return <Stack><Text>处理器</Text>';
    const gates: Array<() => void> = [];
    compileGate.mockImplementation(() => new Promise<void>((resolve) => gates.push(resolve)));
    await act(async () => root.render(<CuteUiMarkdown content={start} streaming />));
    await act(async () => root.render(<CuteUiMarkdown content={start + '<Card><Text>内'} streaming />));
    await act(async () => gates.shift()!());
    await waitFor(() => expect(container.textContent).toContain('处理器'));
    await act(async () => root.render(<CuteUiMarkdown content={start + '</Stack>}\n\u0060\u0060\u0060'} />));
    await act(async () => gates.pop()!());
    await act(async () => gates.shift()!());
    expect(container.textContent).toContain('处理器');
    expect(container.querySelector('[data-cute-ui-pending]')).toBeNull();
    await act(async () => root.unmount());
  });

  it('refresh recovery: unclosed fence keeps partial rendering and remount restores from cache', async () => {
    const container = document.createElement('div');
    const root = createRoot(container);
    const half = '\u0060\u0060\u0060cute-ui\nfunction Block() { return <Stack><Text>恢复中的界面</Text>';
    await act(async () => root.render(
      <CuteUiMarkdown content={half} streaming sessionId="s-refresh" messageId="m-refresh" />,
    ));
    await waitFor(() => expect(container.textContent).toContain('恢复中的界面'));
    expect(container.querySelector('[data-cute-interrupted]')).toBeNull();
    await act(async () => root.unmount());

    // 模拟刷新回来：同一消息重新挂载，第一帧就是已渲染界面，
    // 不是原始代码、不是恢复占位。
    const container2 = document.createElement('div');
    const root2 = createRoot(container2);
    await act(async () => root2.render(
      <CuteUiMarkdown content={half} streaming sessionId="s-refresh" messageId="m-refresh" />,
    ));
    expect(container2.textContent).toContain('恢复中的界面');
    expect(container2.querySelector('[data-cute-ui-pending]')).toBeNull();

    // 增量续上闭合围栏后定版渲染。
    await act(async () => root2.render(
      <CuteUiMarkdown
        content={half + '</Stack> }\n\u0060\u0060\u0060'}
        streaming
        sessionId="s-refresh"
        messageId="m-refresh"
      />,
    ));
    await waitFor(() => expect(container2.textContent).toContain('恢复中的界面'));
    await act(async () => root2.unmount());
  });

  it('terminal turn with unclosed fence shows interruption card with folded code', async () => {
    const container = document.createElement('div');
    const root = createRoot(container);
    const half = '\u0060\u0060\u0060cute-ui\nfunction Block() { return <Stack><Text>中断</Text>';
    await act(async () => root.render(
      <CuteUiMarkdown content={half} sessionId="s-term" messageId="m-term" />,
    ));
    expect(container.querySelector('[data-cute-interrupted]')).not.toBeNull();
    expect(container.textContent).toContain('界面生成中断');
    expect(container.querySelector('details')).not.toBeNull();
    await act(async () => root.unmount());
  });

  it('does not persist a syntactically valid repair that fails host validation', async () => {
    repairCuteUiSource.mockResolvedValueOnce({
      status: 'intent_ok',
      blocks: [{ searchText: 'useEffect(() => {}, []);', replaceText: 'const ok = true;' }],
    });
    const root = createRoot(document.body.appendChild(document.createElement('div')));
    const content = '\u0060\u0060\u0060cute-ui\nfunction Block(){ useEffect(() => {}, []); return <Tabs items={["A", "B"]}><Text>A</Text></Tabs> }\n\u0060\u0060\u0060';
    await act(async () => root.render(<CuteUiMarkdown content={content} sessionId="test" messageId="test-20" />));
    await waitFor(() => expect(repairCuteUiSource).toHaveBeenCalledTimes(2));
    expect(saveCuteUiRepairIntents).not.toHaveBeenCalled();
    await act(async () => root.unmount());
  });
  it('saves both rounds against the original source only after the second patch validates', async () => {
    const first = { searchText: 'useEffect(() => {}, []);', replaceText: 'const ok = true;' };
    const second = { searchText: '<Text>A</Text>', replaceText: '<Text>A</Text><Text>B</Text>' };
    repairCuteUiSource
      .mockResolvedValueOnce({ status: 'intent_ok', blocks: [first] })
      .mockResolvedValueOnce({ status: 'intent_ok', blocks: [second] });
    const root = createRoot(document.createElement('div'));
    const content = '\u0060\u0060\u0060cute-ui\nfunction Block(){ useEffect(() => {}, []); return <Tabs items={["A", "B"]}><Text>A</Text></Tabs> }\n\u0060\u0060\u0060';
    await act(async () => root.render(<CuteUiMarkdown content={content} sessionId="test" messageId="two-rounds" />));
    await waitFor(() => expect(saveCuteUiRepairIntents).toHaveBeenCalledTimes(1));
    expect(saveCuteUiRepairIntents.mock.calls[0][3]).toEqual([first, second]);
    await act(async () => root.unmount());
  });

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
          streaming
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
    expect(container.textContent).not.toContain('正在自动修复');
    expect(container.textContent).not.toContain('界面诊断');

    await act(async () => {
      await vi.advanceTimersByTimeAsync(MAX_CUTEUI_REPAIR_BUDGET_MS + 1);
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
          repairId="req-repair"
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
    expect(loadCuteUiRepairIntents).toHaveBeenCalledWith(
      'session-repair',
      'req-repair',
      expect.stringMatching(/^[0-9a-f]{64}$/),
      expect.any(AbortSignal),
    );
    await waitFor(() => {
      expect(saveCuteUiRepairIntents).toHaveBeenCalledWith(
        'session-repair',
        'req-repair',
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
          repairId="req-replay"
        />,
      );
    });
    await waitFor(() => {
      expect(container.querySelector('button')?.textContent).toBe('重放成功');
    });
    expect(loadCuteUiRepairIntents).toHaveBeenCalledWith(
      'session-replay',
      'req-replay',
      expect.stringMatching(/^[0-9a-f]{64}$/),
      expect.any(AbortSignal),
    );
    expect(repairCuteUiSource).not.toHaveBeenCalled();

    await act(async () => root.unmount());
  });

  it('renders a valid historical UI without checking repair intents', async () => {
    loadCuteUiRepairIntents.mockImplementation(() => new Promise(() => undefined));
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const content = `\`\`\`cute-ui
function Block() {
  return <Text>历史界面直接显示</Text>;
}
\`\`\`
`;

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={content}
          sessionId="session-history-valid"
          messageId="message-history-valid"
          repairId="req-history-valid"
        />,
      );
    });
    await waitFor(() => {
      expect(container.textContent).toContain('历史界面直接显示');
    });
    expect(loadCuteUiRepairIntents).not.toHaveBeenCalled();

    await act(async () => root.unmount());
  });

  it('waits for saved intent lookup before auto-repairing an invalid historical UI', async () => {
    let resolveLookup!: (blocks: unknown[]) => void;
    loadCuteUiRepairIntents.mockImplementation(
      () => new Promise((resolve) => {
        resolveLookup = resolve;
      }),
    );
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const content = `\`\`\`cute-ui
function Block() {
  useEffect(() => {}, []);
  return <Button>稍后修复</Button>;
}
\`\`\`
`;

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={content}
          sessionId="session-history-invalid"
          messageId="message-history-invalid"
          repairId="req-history-invalid"
        />,
      );
    });
    await waitFor(() => {
      expect(loadCuteUiRepairIntents).toHaveBeenCalledWith(
        'session-history-invalid',
        'req-history-invalid',
        expect.stringMatching(/^[0-9a-f]{64}$/),
        expect.any(AbortSignal),
      );
      // 等待修复期间不暴露出错：没有错误卡、没有诊断文案。
      expect(container.querySelector('[data-cute-error="message"]')).toBeNull();
      expect(container.textContent).not.toContain('自动修复');
    });
    expect(repairCuteUiSource).not.toHaveBeenCalled();

    await act(async () => {
      resolveLookup([]);
    });
    await waitFor(() => {
      expect(repairCuteUiSource).toHaveBeenCalled();
    });

    await act(async () => root.unmount());
  });

  it('auto-repairs a closed live block without querying historical intents', async () => {
    repairCuteUiSource.mockResolvedValue({ status: 'disabled', blocks: [] });
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const content = `\`\`\`cute-ui
function Block() {
  useEffect(() => {}, []);
  return <Button>实时块</Button>;
}
\`\`\`
`;

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={content}
          streaming
          sessionId="session-live-closed"
          messageId="message-live-closed"
          repairId="req-live-closed"
        />,
      );
    });
    await waitFor(() => {
      expect(repairCuteUiSource).toHaveBeenCalled();
    });
    expect(loadCuteUiRepairIntents).not.toHaveBeenCalled();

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
    // 无骨架占位：流式未闭合时不显示「正在准备界面」，也不闪终态错误。
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 50));
    });
    expect(container.textContent).not.toContain('正在准备界面');
    expect(container.textContent).not.toContain('界面暂时无法显示');
    expect(repairCuteUiSource).not.toHaveBeenCalled();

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
      expect(container.textContent).toContain('界面暂时无法显示');
      expect(container.textContent).not.toContain('自动修复未启用');
    });

    await act(async () => root.unmount());
  });

  it('renders a valid streaming block before its fence closes', async () => {
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const openContent = `\`\`\`cute-ui
function Block() {
  return <Text>最终界面</Text>;
}
`;

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={openContent}
          streaming
          sessionId="session-frame"
          messageId="message-frame"
        />,
      );
    });
    await waitFor(() => {
      expect(container.textContent).toContain('最终界面');
    });
    expect(compileRequests.some((request) => !request.final)).toBe(true);
    expect(repairCuteUiSource).not.toHaveBeenCalled();

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={`${openContent}\`\`\`\n`}
          streaming
          sessionId="session-frame"
          messageId="message-frame"
        />,
      );
    });
    await waitFor(() => {
      expect(container.textContent).toContain('最终界面');
    });
    expect(compileRequests.some((request) => request.final)).toBe(true);

    const mountedBlock = container.querySelector('.cute-ui-block');
    const requestCount = compileRequests.length;
    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={`${openContent}\`\`\`\n`}
          streaming={false}
          sessionId="session-frame"
          messageId="message-frame"
        />,
      );
    });
    expect(compileRequests).toHaveLength(requestCount);
    expect(container.querySelector('.cute-ui-block')).toBe(mountedBlock);

    await act(async () => root.unmount());
  });

  it('shows completed subtrees while the rest of the JS block is still streaming', async () => {
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const content = `\`\`\`cute-ui
function Block() { return (<Stack><Card><Text>已完成的卡片</Text></Card><Button>正在输`;

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={content}
          streaming
          sessionId="session-partial"
          messageId="message-partial"
        />,
      );
    });

    await waitFor(() => {
      expect(container.textContent).toContain('已完成的卡片');
      expect(container.querySelector('[data-cute-error]')).toBeNull();
    });
    expect(compileRequests.some((request) => !request.final)).toBe(true);
    expect(repairCuteUiSource).not.toHaveBeenCalled();

    await act(async () => root.unmount());
  });

  it('keeps the last valid view while a later streaming fragment is invalid', async () => {
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);
    const content = `\`\`\`cute-ui
function Block() { return <Text>上一版仍然显示</Text>; }
`;

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={content}
          streaming
          sessionId="session-retained"
          messageId="message-retained"
        />,
      );
    });
    await waitFor(() => {
      expect(container.textContent).toContain('上一版仍然显示');
    });

    await act(async () => {
      root.render(
        <CuteUiMarkdown
          content={`${content}useEffect(() => {}, []);`}
          streaming
          sessionId="session-retained"
          messageId="message-retained"
        />,
      );
    });
    await waitFor(() => {
      expect(
        compileRequests.some(
          (request) => !request.final && request.source.includes('useEffect'),
        ),
      ).toBe(true);
    });
    expect(container.textContent).toContain('上一版仍然显示');
    expect(container.querySelector('[data-cute-error]')).toBeNull();
    expect(repairCuteUiSource).not.toHaveBeenCalled();

    await act(async () => root.unmount());
  });

  it('hides repair details and shows a clean failure when backend repair is disabled', async () => {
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
      expect(container.textContent).toContain('界面暂时无法显示');
      expect(container.textContent).not.toContain('自动修复');
      expect(container.textContent).not.toContain('诊断');
      expect(container.querySelector('[data-cute-error="message"]')).not.toBeNull();
    });
    expect(repairCuteUiSource).toHaveBeenCalled();

    await act(async () => root.unmount());
  });

  it('hides budget exhaustion after two unsuccessful repair attempts', async () => {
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
      expect(container.textContent).toContain('界面暂时无法显示');
      expect(container.textContent).not.toContain('修复预算');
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

describe('compiled cache retention', () => {
  it('keeps recently used tail blocks across many other blocks', () => {
    // 旧 80 条上限在多界面会话间切换必淘汰尾块、占位必现；
    // 新预算下 200 个冷块不挤掉刚命中的尾块。
    rememberCompiled('tail-block', { code: 'tail', sourceHash: 'tail-h', partial: false });
    for (let index = 0; index < 200; index += 1) {
      rememberCompiled(`cold-${index}`, {
        code: `cold-${index}`,
        sourceHash: `cold-h-${index}`,
        partial: false,
      });
      if (index % 40 === 0) {
        expect(peekCompiled('tail-block', 'tail-h')?.code).toBe('tail');
      }
    }
    expect(peekCompiled('tail-block', 'tail-h')?.code).toBe('tail');
  });
});
