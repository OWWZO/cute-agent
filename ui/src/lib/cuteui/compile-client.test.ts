import { describe, expect, it, vi } from 'vitest';
import {
  CompileScheduler,
  closedSignature,
  createWorkerTransport,
  type CompileWorkerLike,
} from './compile-client';
import type { CompileOutcome } from './types';

function fakeClock() {
  let now = 0;
  let seq = 0;
  const timers: Array<{ id: number; at: number; fn: () => void }> = [];
  return {
    now: () => now,
    setTimer: (fn: () => void, ms: number) => {
      const id = ++seq;
      timers.push({ id, at: now + ms, fn });
      return id;
    },
    clearTimer: (id: number) => {
      const index = timers.findIndex((timer) => timer.id === id);
      if (index >= 0) timers.splice(index, 1);
    },
    advance(ms: number) {
      now += ms;
      for (const timer of [...timers].sort((a, b) => a.at - b.at)) {
        if (timer.at <= now) {
          timers.splice(timers.indexOf(timer), 1);
          timer.fn();
        }
      }
    },
    pending: () => timers.length,
  };
}

const outcome = (status: CompileOutcome['status']): CompileOutcome => ({
  status,
  code: status === 'complete' || status === 'partial' ? 'h(Stack)' : null,
  diagnostics: [],
  sourceHash: 'x',
});

function fakeWorker() {
  let onmessage: CompileWorkerLike['onmessage'] = null;
  let onerror: CompileWorkerLike['onerror'] = null;
  const posted: number[] = [];
  const worker: CompileWorkerLike = {
    onmessage: null,
    onerror: null,
    onmessageerror: null,
    postMessage: (message) => {
      if (message.type === 'compile') posted.push(message.id);
    },
    terminate: vi.fn(),
  };
  Object.defineProperty(worker, 'onmessage', {
    get: () => onmessage,
    set: (value) => {
      onmessage = value;
    },
  });
  Object.defineProperty(worker, 'onerror', {
    get: () => onerror,
    set: (value) => {
      onerror = value;
    },
  });
  return {
    worker,
    posted,
    complete(id: number, value: CompileOutcome) {
      onmessage?.({
        data: { type: 'compiled', id, blockId: 'b0', outcome: value },
      } as MessageEvent);
    },
    fail(message: string) {
      onerror?.({ message } as ErrorEvent);
    },
  };
}

describe('CompileScheduler', () => {
  it('does not compile on every token; trailing edge picks up the latest source', async () => {
    const clock = fakeClock();
    const calls: string[] = [];
    const scheduler = new CompileScheduler({
      transport: async (_blockId, source) => {
        calls.push(source);
        return outcome('incomplete');
      },
      now: clock.now,
      setTimer: clock.setTimer,
      clearTimer: clock.clearTimer,
      throttleMs: 100,
    });

    void scheduler.request('b0', 'function Block() { return <Stack>', false);
    await Promise.resolve();
    expect(calls).toEqual(['function Block() { return <Stack>']);

    void scheduler.request('b0', 'function Block() { return <Stack>a', false);
    void scheduler.request('b0', 'function Block() { return <Stack>ab', false);
    await Promise.resolve();
    expect(calls).toHaveLength(1);
    expect(clock.pending()).toBe(1);

    clock.advance(100);
    expect(calls).toEqual([
      'function Block() { return <Stack>',
      'function Block() { return <Stack>ab',
    ]);
  });

  it('defaults to a 30ms compile throttle', async () => {
    const clock = fakeClock();
    const calls: string[] = [];
    const scheduler = new CompileScheduler({
      transport: async (_blockId, source) => {
        calls.push(source);
        return outcome('incomplete');
      },
      now: clock.now,
      setTimer: clock.setTimer,
      clearTimer: clock.clearTimer,
    });

    void scheduler.request('b0', 'first', false);
    await Promise.resolve();
    void scheduler.request('b0', 'second', false);
    await Promise.resolve();
    expect(calls).toEqual(['first']);

    clock.advance(29);
    expect(calls).toEqual(['first']);
    clock.advance(1);
    expect(calls).toEqual(['first', 'second']);
  });

  it('compiles immediately when a new closed node appears', async () => {
    const clock = fakeClock();
    const calls: string[] = [];
    const scheduler = new CompileScheduler({
      transport: async (_blockId, source) => {
        calls.push(source);
        return outcome('partial');
      },
      now: clock.now,
      setTimer: clock.setTimer,
      clearTimer: clock.clearTimer,
      throttleMs: 100,
    });

    await scheduler.request('b0', 'function Block() { return <Stack>', false);
    clock.advance(10);
    await scheduler.request('b0', 'function Block() { return <Stack><Card /></Stack>', false);
    expect(calls).toHaveLength(2);
  });

  it('compiles immediately on final', async () => {
    const clock = fakeClock();
    const calls: string[] = [];
    const scheduler = new CompileScheduler({
      transport: async (_blockId, source) => {
        calls.push(source);
        return outcome('complete');
      },
      now: clock.now,
      setTimer: clock.setTimer,
      clearTimer: clock.clearTimer,
    });
    await scheduler.request('b0', 'function Block() { return <Stack>', false);
    clock.advance(5);
    await scheduler.request('b0', 'function Block() { return <Stack>; }', true);
    expect(calls).toHaveLength(2);
  });

  it('never resolves a newer request with an older in-flight result', async () => {
    const clock = fakeClock();
    const calls: string[] = [];
    const resolvers = new Map<string, (value: CompileOutcome) => void>();
    const scheduler = new CompileScheduler({
      transport: async (_blockId, source) => {
        calls.push(source);
        return new Promise<CompileOutcome>((resolve) => {
          resolvers.set(source, resolve);
        });
      },
      now: clock.now,
      setTimer: clock.setTimer,
      clearTimer: clock.clearTimer,
      throttleMs: 100,
    });

    const first = scheduler.request('b0', 'first', false);
    let secondSettled = false;
    const second = scheduler
      .request('b0', 'second', true)
      .then((result) => {
        secondSettled = true;
        return result;
      });
    const firstOutcome: CompileOutcome = {
      status: 'partial',
      code: 'h(Old)',
      diagnostics: [],
      sourceHash: 'first',
    };
    const secondOutcome: CompileOutcome = {
      status: 'complete',
      code: 'h(New)',
      diagnostics: [],
      sourceHash: 'second',
    };

    resolvers.get('first')?.(firstOutcome);
    await expect(first).resolves.toEqual(firstOutcome);
    await Promise.resolve();
    expect(secondSettled).toBe(false);
    expect(calls).toEqual(['first', 'second']);

    resolvers.get('second')?.(secondOutcome);
    await expect(second).resolves.toEqual(secondOutcome);
  });

  it('settles superseded queued requests without letting them consume the latest result', async () => {
    const clock = fakeClock();
    const calls: string[] = [];
    const resolvers = new Map<string, (value: CompileOutcome) => void>();
    const scheduler = new CompileScheduler({
      transport: async (_blockId, source) => {
        calls.push(source);
        return new Promise<CompileOutcome>((resolve) => {
          resolvers.set(source, resolve);
        });
      },
      now: clock.now,
      setTimer: clock.setTimer,
      clearTimer: clock.clearTimer,
      throttleMs: 100,
    });

    void scheduler.request('b0', 'first', false);
    const superseded = scheduler.request('b0', 'second', false);
    const latest = scheduler.request('b0', 'third', true);
    await expect(superseded).resolves.toMatchObject({ status: 'incomplete' });
    expect(calls).toEqual(['first']);

    resolvers.get('first')?.({
      status: 'incomplete',
      code: null,
      diagnostics: [],
      sourceHash: 'first',
    });
    await Promise.resolve();
    await Promise.resolve();
    expect(calls).toEqual(['first', 'third']);
    resolvers.get('third')?.({
      status: 'complete',
      code: 'h(Third)',
      diagnostics: [],
      sourceHash: 'third',
    });
    await expect(latest).resolves.toMatchObject({ code: 'h(Third)' });
  });

  it('drop cancels scheduled work', async () => {
    const clock = fakeClock();
    const calls: string[] = [];
    const scheduler = new CompileScheduler({
      transport: async (_blockId, source) => {
        calls.push(source);
        return outcome('incomplete');
      },
      now: clock.now,
      setTimer: clock.setTimer,
      clearTimer: clock.clearTimer,
      throttleMs: 100,
    });
    void scheduler.request('b0', 'a', false);
    void scheduler.request('b0', 'ab', false);
    await Promise.resolve();
    expect(clock.pending()).toBe(1);
    scheduler.drop('b0');
    expect(clock.pending()).toBe(0);
    clock.advance(200);
    expect(calls).toHaveLength(1);
  });
});

describe('closedSignature', () => {
  it('counts closed and self-closed elements', () => {
    expect(closedSignature('<Stack><Card /></Stack>')).toBe(2);
    expect(closedSignature('<Stack><Card>')).toBe(0);
  });
});

describe('createWorkerTransport', () => {
  it('正常路径只使用 Worker，不加载主线程编译器', async () => {
    const fake = fakeWorker();
    const loadFallback = vi.fn(async () => async () => outcome('complete'));
    const transport = createWorkerTransport({
      createWorker: () => fake.worker,
      loadFallback,
    });

    const result = transport.transport('b0', 'source', true);
    fake.complete(1, outcome('complete'));

    await expect(result).resolves.toEqual(outcome('complete'));
    expect(loadFallback).not.toHaveBeenCalled();
    transport.dispose();
  });

  it('Worker 运行报错时重试当前请求，后续块直接走主线程兜底', async () => {
    const fake = fakeWorker();
    const fallback = vi.fn(async () => outcome('complete'));
    const loadFallback = vi.fn(async () => fallback);
    const transport = createWorkerTransport({
      createWorker: () => fake.worker,
      loadFallback,
    });

    const first = transport.transport('b0', 'source', true);
    fake.fail('worker crashed');

    await expect(first).resolves.toEqual(outcome('complete'));
    await expect(transport.transport('b1', 'source', true)).resolves.toEqual(
      outcome('complete'),
    );
    expect(loadFallback).toHaveBeenCalledTimes(1);
    expect(fallback).toHaveBeenCalledTimes(2);
    expect(fake.posted).toEqual([1]);
    expect(fake.worker.terminate).toHaveBeenCalledTimes(1);
    transport.dispose();
  });

  it('Worker 创建失败时直接使用主线程兜底', async () => {
    const fallback = vi.fn(async () => outcome('complete'));
    const transport = createWorkerTransport({
      createWorker: () => {
        throw new Error('worker unavailable');
      },
      loadFallback: async () => fallback,
    });

    await expect(transport.transport('b0', 'source', true)).resolves.toEqual(
      outcome('complete'),
    );
    expect(fallback).toHaveBeenCalledTimes(1);
    transport.dispose();
  });

  it('Worker 与主线程兜底都失败时给出基础设施错误', async () => {
    const fake = fakeWorker();
    const transport = createWorkerTransport({
      createWorker: () => fake.worker,
      loadFallback: async () => async () => {
        throw new Error('fallback unavailable');
      },
    });

    const result = transport.transport('b0', 'source', true);
    fake.fail('worker crashed');

    await expect(result).rejects.toThrow('主线程编译也失败');
    transport.dispose();
  });
});

describe('CompileScheduler infrastructure errors', () => {
  it('传输层完全不可用时产出 infrastructure 诊断，而不是伪装成语法错误', async () => {
    const scheduler = new CompileScheduler({
      transport: async () => {
        throw new Error('compile unavailable');
      },
    });

    const result = await scheduler.request('b0', 'source', true);

    expect(result.status).toBe('error');
    expect(result.diagnostics[0]?.errorType).toBe('infrastructure');
  });
});
