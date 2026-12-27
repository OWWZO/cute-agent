import { describe, expect, it } from 'vitest';
import type { SandboxRender } from '../protocol';
import { BlockController, BlockRuntimePool, type BlockTransport } from './block-runtime';

function emptyRender(): SandboxRender {
  return { view: { tag: 'Stack', props: {}, children: [] }, actions: [], diagnostics: [], collisions: [] };
}

class FakeTransport implements BlockTransport {
  restored: string | null = null;
  disposed = false;
  loads: string[] = [];
  loadOptions: Array<{ preview?: boolean } | undefined> = [];
  warms = 0;

  constructor(private readonly id: number) {}

  async load(
    code: string,
    _sourceHash: string,
    options?: { preview?: boolean },
  ): Promise<SandboxRender> {
    this.loads.push(code);
    this.loadOptions.push(options);
    return emptyRender();
  }
  async warm(): Promise<void> {
    this.warms += 1;
  }
  async dispatch(): Promise<SandboxRender> {
    return emptyRender();
  }
  async applyShared(): Promise<SandboxRender> {
    return emptyRender();
  }
  async snapshot(): Promise<string> {
    return `snapshot-${this.id}`;
  }
  async restore(snapshot: string): Promise<void> {
    this.restored = snapshot;
  }
  async dispose(): Promise<void> {
    this.disposed = true;
  }
}

describe('BlockRuntimePool', () => {
  it('prewarms a block without running its code', async () => {
    const created: FakeTransport[] = [];
    const pool = new BlockRuntimePool(() => {
      const transport = new FakeTransport(created.length + 1);
      created.push(transport);
      return transport;
    }, 2);

    await pool.prewarm('b1');
    expect(created).toHaveLength(1);
    expect(created[0].warms).toBe(1);
    expect(created[0].loads).toEqual([]);

    await pool.load('b1', 'code1', 'h1');
    expect(created).toHaveLength(1);
    expect(created[0].loads).toEqual(['code1']);
  });

  it('evicts the least recently used block and restores it on return', async () => {
    const created: FakeTransport[] = [];
    let clock = 0;
    const pool = new BlockRuntimePool(
      () => {
        const transport = new FakeTransport(created.length + 1);
        created.push(transport);
        return transport;
      },
      2,
      () => ++clock,
    );

    await pool.load('b1', 'code1', 'h1');
    await pool.load('b2', 'code2', 'h2');
    await pool.load('b3', 'code3', 'h3');

    expect(pool.activeCount).toBe(2);
    expect(created[0].disposed).toBe(true);
    expect(created[1].disposed).toBe(false);

    await pool.load('b1', 'code1', 'h1');
    expect(created).toHaveLength(4);
    expect(created[3].restored).toBe('snapshot-1');
    expect(created[3].loads).toEqual(['code1', 'code1']);
    expect(pool.activeCount).toBe(2);
  });

  it('reuses the same transport for repeated calls on the same block', async () => {
    const created: FakeTransport[] = [];
    const pool = new BlockRuntimePool(() => {
      const transport = new FakeTransport(created.length + 1);
      created.push(transport);
      return transport;
    }, 6);

    await pool.load('b1', 'code1', 'h1');
    await pool.dispatch('b1', 'handler', {}, 'h1');
    await pool.load('b1', 'code2', 'h2');
    expect(created).toHaveLength(1);
    expect(created[0].loads).toEqual(['code1', 'code2']);
  });

  it('drop disposes the transport and forgets its snapshot', async () => {
    const created: FakeTransport[] = [];
    const pool = new BlockRuntimePool(() => {
      const transport = new FakeTransport(created.length + 1);
      created.push(transport);
      return transport;
    }, 1);

    await pool.load('b1', 'code1', 'h1');
    await pool.load('b2', 'code2', 'h2');
    await pool.drop('b1');
    await pool.load('b1', 'code1', 'h1');
    expect(created[2].restored).toBeNull();
  });

  it('park disposes the worker but restores state on return', async () => {
    const created: FakeTransport[] = [];
    const pool = new BlockRuntimePool(() => {
      const transport = new FakeTransport(created.length + 1);
      created.push(transport);
      return transport;
    }, 6);

    await pool.load('b1', 'code1', 'h1');
    await pool.park('b1');
    expect(pool.has('b1')).toBe(false);
    expect(created[0].disposed).toBe(true);
    expect(pool.snapshotCount).toBe(1);

    await pool.load('b1', 'code1', 'h1');
    expect(created).toHaveLength(2);
    expect(created[1].restored).toBe('snapshot-1');
  });

  it('serializes concurrent operations for the same block', async () => {
    const created: FakeTransport[] = [];
    let releaseRestore: (() => void) | undefined;
    const pool = new BlockRuntimePool(() => {
      const transport = new FakeTransport(created.length + 1);
      if (created.length === 2) {
        transport.restore = async (snapshot: string) => {
          transport.restored = snapshot;
          await new Promise<void>((resolve) => {
            releaseRestore = resolve;
          });
        };
      }
      created.push(transport);
      return transport;
    }, 1);

    await pool.load('b1', 'code1', 'h1');
    await pool.load('b2', 'code2', 'h2');
    const first = pool.load('b1', 'code1', 'h1');
    const second = pool.dispatch('b1', 'handler', {}, 'h1');
    for (let attempt = 0; attempt < 20 && !releaseRestore; attempt += 1) {
      await Promise.resolve();
    }
    expect(created).toHaveLength(3);
    releaseRestore?.();
    await Promise.all([first, second]);

    expect(created).toHaveLength(3);
    expect(created[2].loads).toEqual(['code1', 'code1']);
  });

  it('caps retained snapshots with LRU eviction', async () => {
    let clock = 0;
    const pool = new BlockRuntimePool(
      () => {
        const transport = new FakeTransport(clock + 1);
        transport.snapshot = async () => {
          return `snapshot-${transport.loads.length}-${++clock}`;
        };
        return transport;
      },
      1,
      () => ++clock,
      3,
    );

    for (let index = 0; index < 6; index += 1) {
      await pool.load(`b${index}`, `code${index}`, `h${index}`);
    }

    expect(pool.snapshotCount).toBe(3);
  });

  it('restores a parked streaming preview with its preview option', async () => {
    const created: FakeTransport[] = [];
    const pool = new BlockRuntimePool(() => {
      const transport = new FakeTransport(created.length + 1);
      created.push(transport);
      return transport;
    }, 6);

    await pool.load('b1', 'partial', 'h1', { preview: true });
    await pool.park('b1');
    await pool.load('b1', 'real', 'h2', { preview: true });

    expect(created[1].loadOptions[0]).toEqual({ preview: true });
  });
});

describe('BlockController', () => {
  it('keeps the last valid view when a newer version fails', async () => {
    let nextRender: SandboxRender = emptyRender();
    const transport: BlockTransport = {
      load: async () => nextRender,
      dispatch: async () => nextRender,
      applyShared: async () => nextRender,
      snapshot: async () => '{}',
      restore: async () => undefined,
      dispose: async () => undefined,
    };
    const pool = new BlockRuntimePool(() => transport, 2);
    const controller = new BlockController(pool, 'b1');

    const first = await controller.publish('code1', 'h1');
    expect(first).toEqual({ published: true, version: 1 });
    const goodView = controller.view;

    nextRender = {
      view: null,
      actions: [],
      diagnostics: [{ phase: 'runtime', errorType: 'runtime', message: 'boom' }],
      collisions: [],
    };
    const failed = await controller.publish('code2', 'h2');
    expect(failed).toEqual({ published: false, version: 1 });
    expect(controller.view).toBe(goodView);
    expect(controller.diagnostics[0].message).toBe('boom');

    nextRender = emptyRender();
    const recovered = await controller.publish('code3', 'h3');
    expect(recovered).toEqual({ published: true, version: 2 });
  });

  it('turns transport failures into explicit runtime diagnostics instead of silent blank', async () => {
    const transport: BlockTransport = {
      load: async () => {
        throw new Error('wasm magic word mismatch');
      },
      dispatch: async () => {
        throw new Error('worker gone');
      },
      applyShared: async () => emptyRender(),
      snapshot: async () => '{}',
      restore: async () => undefined,
      dispose: async () => undefined,
    };
    const pool = new BlockRuntimePool(() => transport, 2);
    const controller = new BlockController(pool, 'b1');

    const failed = await controller.publish('code1', 'h1');
    expect(failed).toEqual({ published: false, version: 0 });
    expect(controller.view).toBeNull();
    expect(controller.diagnostics).toHaveLength(1);
    expect(controller.diagnostics[0].phase).toBe('runtime');
    expect(controller.diagnostics[0].message).toContain('wasm magic word mismatch');
  });

  it('does not let shared updates clear a strict failure diagnostic', async () => {
    let nextRender: SandboxRender = emptyRender();
    let sharedRender: SandboxRender = emptyRender();
    const transport: BlockTransport = {
      load: async () => nextRender,
      dispatch: async () => emptyRender(),
      applyShared: async () => sharedRender,
      snapshot: async () => '{}',
      restore: async () => undefined,
      dispose: async () => undefined,
    };
    const controller = new BlockController(new BlockRuntimePool(() => transport, 2), 'b1');

    await controller.publish('preview', 'h1', { preview: true });
    expect(controller.validatedSourceHash).toBeNull();

    nextRender = {
      view: null,
      actions: [],
      diagnostics: [
        { phase: 'runtime', errorType: 'runtime', message: "'FLOW' is not defined" },
      ],
      collisions: [],
    };
    const failed = await controller.publish('broken', 'h2');
    expect(failed.published).toBe(false);
    expect(controller.diagnostics[0].message).toContain('FLOW');

    sharedRender = emptyRender();
    const shared = await controller.applyShared([{ key: 'picked', value: 'cpu' }]);

    expect(shared.published).toBe(false);
    expect(controller.diagnostics[0].message).toContain('FLOW');
    expect(controller.validatedSourceHash).toBeNull();
  });

  it('treats a strict empty render as validated and clears the preview shell', async () => {
    let nextRender: SandboxRender = emptyRender();
    const transport: BlockTransport = {
      load: async () => nextRender,
      dispatch: async () => emptyRender(),
      applyShared: async () => emptyRender(),
      snapshot: async () => '{}',
      restore: async () => undefined,
      dispose: async () => undefined,
    };
    const controller = new BlockController(new BlockRuntimePool(() => transport, 2), 'b1');

    await controller.publish('code', 'h1', { preview: true });
    expect(controller.view).not.toBeNull();
    expect(controller.validatedSourceHash).toBeNull();

    nextRender = { view: null, actions: [], diagnostics: [], collisions: [] };
    const strict = await controller.publish('code', 'h1');

    expect(strict).toEqual({ published: true, version: 2 });
    expect(controller.view).toBeNull();
    expect(controller.validatedSourceHash).toBe('h1');
  });

  it('passes the preview option through to the runtime pool', async () => {
    let preview: boolean | undefined;
    const transport: BlockTransport = {
      load: async (_code, _sourceHash, options) => {
        preview = options?.preview;
        return emptyRender();
      },
      dispatch: async () => emptyRender(),
      applyShared: async () => emptyRender(),
      snapshot: async () => '{}',
      restore: async () => undefined,
      dispose: async () => undefined,
    };
    const controller = new BlockController(new BlockRuntimePool(() => transport, 2), 'b1');

    await controller.publish('partial', 'h1', { preview: true });
    expect(preview).toBe(true);
  });
});
