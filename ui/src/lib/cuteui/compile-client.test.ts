import { describe, expect, it } from 'vitest';
import { CompileScheduler, closedSignature } from './compile-client';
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
