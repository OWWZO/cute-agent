import { describe, expect, it } from 'vitest';
import { createFrameCoalescer } from './frame-coalesce';

describe('createFrameCoalescer', () => {
  it('runs only the last event once per frame', () => {
    let nextId = 0;
    const callbacks = new Map<number, () => void>();
    const ran: number[] = [];
    const coalescer = createFrameCoalescer<number>(
      (value) => ran.push(value),
      {
        request: (callback) => {
          const id = ++nextId;
          callbacks.set(id, callback);
          return id;
        },
        cancel: (id) => callbacks.delete(id),
      },
    );

    coalescer.push(1);
    coalescer.push(2);
    coalescer.push(3);
    expect(callbacks.size).toBe(1);

    for (const callback of [...callbacks.values()]) callback();
    expect(ran).toEqual([3]);

    coalescer.push(4);
    coalescer.cancel();
    for (const callback of [...callbacks.values()]) callback();
    expect(ran).toEqual([3]);
  });
});
