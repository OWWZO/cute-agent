import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  loadCuteUiRepairIntents,
  repairCuteUiSource,
  saveCuteUiRepairIntents,
} from './cuteUiRepair';

describe('repairCuteUiSource', () => {
  const fetchMock = vi.fn();

  beforeEach(() => {
    vi.stubGlobal('fetch', fetchMock);
    fetchMock.mockReset();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it('posts JS source and diagnostics to the isolated cute-ui endpoint', async () => {
    fetchMock.mockResolvedValue({
      ok: true,
      json: async () => ({
        status: 'intent_ok',
        blocks: [{ searchText: 'useEffect();', replaceText: '' }],
      }),
    });
    const diagnostics = [
      {
        phase: 'compile' as const,
        errorType: 'banned-api',
        line: 1,
        column: 1,
        message: '禁用 API: useEffect',
      },
    ];

    const result = await repairCuteUiSource('function Block(){ useEffect(); }', diagnostics);

    expect(result.status).toBe('intent_ok');
    const [url, init] = fetchMock.mock.calls[0];
    expect(String(url)).toContain('/api/agent/cuteui/repair');
    expect(JSON.parse(init.body)).toEqual({
      source: 'function Block(){ useEffect(); }',
      diagnostics,
      feedback: null,
    });
  });

  it('degrades instead of throwing on network failure', async () => {
    fetchMock.mockRejectedValue(new Error('offline'));
    const result = await repairCuteUiSource('function Block(){}', []);
    expect(result.status).toBe('error');
    expect(result.message).toContain('offline');
  });

  it('waits past the backend repair timeout before aborting', async () => {
    vi.useFakeTimers();
    let signal: AbortSignal | undefined;
    fetchMock.mockImplementation((_url, init: RequestInit) => {
      signal = init.signal ?? undefined;
      return new Promise((_resolve, reject) => {
        signal?.addEventListener(
          'abort',
          () => reject(signal?.reason),
          { once: true },
        );
      });
    });

    const pending = repairCuteUiSource('function Block() { return 1; }', []);
    await vi.advanceTimersByTimeAsync(35_000);
    expect(signal?.aborted).toBe(false);

    await vi.advanceTimersByTimeAsync(35_000);
    await expect(pending).resolves.toMatchObject({
      status: 'error',
      message: '修复请求超时',
    });
  });

  it('deduplicates and caps diagnostics before asking the repair model', async () => {
    fetchMock.mockResolvedValue({
      ok: true,
      json: async () => ({ status: 'intent_ok', blocks: [] }),
    });
    const repeated = Array.from({ length: 132 }, () => ({
      phase: 'validate' as const,
      errorType: 'props',
      message: 'Rect 校验失败: x: Invalid input: expected number, received string',
    }));
    const distinct = Array.from({ length: 40 }, (_, index) => ({
      phase: 'validate' as const,
      errorType: 'props',
      message: `组件校验失败 ${index}`,
    }));

    await repairCuteUiSource('function Block() { return null; }', [
      ...repeated,
      ...distinct,
    ]);

    const body = JSON.parse(fetchMock.mock.calls[0][1].body);
    expect(body.diagnostics).toHaveLength(32);
    expect(body.diagnostics[0].message).toContain('Rect 校验失败');
    expect(
      new Set(body.diagnostics.map((item: { message: string }) => item.message)).size,
    ).toBe(32);
  });

  it('coalesces identical repairs while they are in flight', async () => {
    let finish!: (value: unknown) => void;
    fetchMock.mockReturnValue(
      new Promise((resolve) => {
        finish = resolve;
      }),
    );
    const diagnostics = [
      { phase: 'runtime' as const, errorType: 'runtime', message: 'boom' },
    ];

    const first = repairCuteUiSource('function Block() { throw 1; }', diagnostics);
    const second = repairCuteUiSource('function Block() { throw 1; }', diagnostics);
    expect(fetchMock).toHaveBeenCalledTimes(1);

    finish({
      ok: true,
      json: async () => ({ status: 'intent_ok', blocks: [] }),
    });
    await expect(first).resolves.toMatchObject({ status: 'intent_ok' });
    await expect(second).resolves.toMatchObject({ status: 'intent_ok' });
  });

  it('runs at most two distinct repairs concurrently', async () => {
    const pending: Array<(value: unknown) => void> = [];
    fetchMock.mockImplementation(
      () =>
        new Promise((resolve) => {
          pending.push(resolve);
        }),
    );

    const first = repairCuteUiSource('function Block() { return 1; }', []);
    const second = repairCuteUiSource('function Block() { return 2; }', []);
    const third = repairCuteUiSource('function Block() { return 3; }', []);
    expect(fetchMock).toHaveBeenCalledTimes(2);

    pending[0]({
      ok: true,
      json: async () => ({ status: 'intent_ok', blocks: [] }),
    });
    await first;
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(fetchMock).toHaveBeenCalledTimes(3);

    pending[1]({
      ok: true,
      json: async () => ({ status: 'intent_ok', blocks: [] }),
    });
    pending[2]({
      ok: true,
      json: async () => ({ status: 'intent_ok', blocks: [] }),
    });
    await Promise.all([second, third]);
  });

  it('saves accepted repair intents under the original program hash', async () => {
    fetchMock.mockResolvedValue({ ok: true, json: async () => ({ saved: true }) });

    const saved = await saveCuteUiRepairIntents(
      'session-1',
      'message-1',
      'a'.repeat(64),
      [{ searchText: 'old', replaceText: 'new' }],
      'model-1',
    );

    expect(saved).toBe(true);
    const [url, init] = fetchMock.mock.calls[0];
    expect(String(url)).toContain('/api/agent/cuteui/repair/intents');
    expect(init.method).toBe('POST');
    expect(JSON.parse(init.body)).toMatchObject({
      sessionId: 'session-1',
      messageId: 'message-1',
      programHash: 'a'.repeat(64),
      model: 'model-1',
      blocks: [{ searchText: 'old', replaceText: 'new' }],
    });
  });

  it('loads saved repair intents for replay', async () => {
    fetchMock.mockResolvedValue({
      ok: true,
      json: async () => ({ blocks: [{ searchText: 'old', replaceText: 'new' }] }),
    });

    const blocks = await loadCuteUiRepairIntents(
      'session-1',
      'message-1',
      'a'.repeat(64),
    );

    expect(blocks).toEqual([{ searchText: 'old', replaceText: 'new' }]);
    expect(String(fetchMock.mock.calls[0][0])).toContain(
      '/api/agent/cuteui/repair/intents?sessionId=session-1',
    );
  });

  it('times out a slow repair intent lookup after five seconds', async () => {
    vi.useFakeTimers();
    let signal: AbortSignal | undefined;
    fetchMock.mockImplementation((_url, init: RequestInit) => {
      signal = init.signal ?? undefined;
      return new Promise((_resolve, reject) => {
        signal?.addEventListener(
          'abort',
          () => reject(signal?.reason),
          { once: true },
        );
      });
    });

    const pending = loadCuteUiRepairIntents(
      'session-1',
      'req-1',
      'a'.repeat(64),
    );
    await vi.advanceTimersByTimeAsync(4_999);
    expect(signal?.aborted).toBe(false);

    await vi.advanceTimersByTimeAsync(1);
    await expect(pending).resolves.toEqual([]);
  });
});
