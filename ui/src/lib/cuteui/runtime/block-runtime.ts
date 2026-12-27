import type {
  JsonValue,
  SandboxDiagnostic,
  SandboxRender,
  SharedUpdate,
  ViewNode,
} from '../protocol';
import {
  SandboxSession,
  type SandboxLoadOptions,
  type SandboxOptions,
} from './sandbox';
import { formatRuntimeError } from './error-message';

/** 单块的执行传输层：可以跑在进程内（测试），也可以跑在独立 Worker 里（浏览器） */
export interface BlockTransport {
  /** 提前创建 Worker 与 QuickJS 会话，避免首个可编译版本到来时才冷启动。 */
  warm?: () => Promise<void>;
  load(
    code: string,
    sourceHash: string,
    options?: SandboxLoadOptions,
  ): Promise<SandboxRender>;
  dispatch(handlerId: string, event: JsonValue, sourceHash: string): Promise<SandboxRender>;
  applyShared(updates: SharedUpdate[], sourceHash: string): Promise<SandboxRender>;
  snapshot(): Promise<string>;
  restore(snapshot: string): Promise<void>;
  dispose(): Promise<void>;
}

export function createInProcessTransport(options: SandboxOptions = {}): BlockTransport {
  let sessionPromise: Promise<SandboxSession> | null = null;
  const session = () => (sessionPromise ??= SandboxSession.create(options));
  return {
    async warm() {
      await session();
    },
    async load(code, sourceHash, options) {
      return (await session()).load(code, sourceHash, options);
    },
    async dispatch(handlerId, event, sourceHash) {
      return (await session()).dispatch(handlerId, event, sourceHash);
    },
    async applyShared(updates, sourceHash) {
      return (await session()).applyShared(updates, sourceHash);
    },
    async snapshot() {
      return (await session()).snapshot();
    },
    async restore(snapshot) {
      (await session()).restore(snapshot);
    },
    async dispose() {
      if (!sessionPromise) return;
      (await sessionPromise).dispose();
      sessionPromise = null;
    },
  };
}

interface PoolSlot {
  blockId: string;
  transport: BlockTransport;
  lastUsed: number;
  activeUses: number;
  code?: string;
  sourceHash?: string;
  preview?: boolean;
}

interface PoolSnapshot {
  state: string;
  code?: string;
  sourceHash?: string;
  preview?: boolean;
}

/**
 * 活跃块 LRU 池：最多同时保留 maxActive 个 Worker；
 * 超限时把最久未用的块快照成 JSON 后销毁，滚回来时恢复快照重建。
 */
export class BlockRuntimePool {
  private slots = new Map<string, PoolSlot>();
  private snapshots = new Map<string, PoolSnapshot>();
  private queues = new Map<string, Promise<void>>();
  private slotMutation: Promise<void> = Promise.resolve();
  private slotWaiters: Array<() => void> = [];
  private releaseEpoch = 0;

  constructor(
    private readonly createTransport: () => BlockTransport,
    private readonly maxActive = 6,
    private readonly now: () => number = () => Date.now(),
    private readonly maxSnapshots = 32,
  ) {}

  get activeCount(): number {
    return this.slots.size;
  }

  has(blockId: string): boolean {
    return this.slots.has(blockId);
  }

  get snapshotCount(): number {
    return this.snapshots.size;
  }

  async load(
    blockId: string,
    code: string,
    sourceHash: string,
    options: SandboxLoadOptions = {},
  ): Promise<SandboxRender> {
    return this.enqueue(blockId, async () => {
      const slot = await this.acquire(blockId);
      try {
        const result = await slot.transport.load(code, sourceHash, options);
        if (result.view || result.diagnostics.length === 0) {
          slot.code = code;
          slot.sourceHash = sourceHash;
          slot.preview = options.preview;
        }
        return result;
      } finally {
        this.release(slot);
      }
    });
  }

  async prewarm(blockId: string): Promise<void> {
    await this.enqueue(blockId, async () => {
      const slot = await this.acquire(blockId);
      try {
        await slot.transport.warm?.();
      } finally {
        this.release(slot);
      }
    });
  }

  async dispatch(
    blockId: string,
    handlerId: string,
    event: JsonValue,
    sourceHash: string,
  ): Promise<SandboxRender> {
    return this.enqueue(blockId, async () => {
      const slot = await this.acquire(blockId);
      try {
        return await slot.transport.dispatch(handlerId, event, sourceHash);
      } finally {
        this.release(slot);
      }
    });
  }

  async applyShared(
    blockId: string,
    updates: SharedUpdate[],
    sourceHash: string,
  ): Promise<SandboxRender> {
    return this.enqueue(blockId, async () => {
      const slot = await this.acquire(blockId);
      try {
        return await slot.transport.applyShared(updates, sourceHash);
      } finally {
        this.release(slot);
      }
    });
  }

  /**
   * 停放某块：销毁 Worker 但保留状态快照（LRU 上限内）。
   * 消息组件卸载/重挂（发下一条消息、列表回收）时走这里，
   * 同 blockId 重新发布时恢复表单等 useState/useValue，不被清空。
   */
  async park(blockId: string): Promise<void> {
    await this.enqueue(blockId, async () => {
      const slot = this.slots.get(blockId);
      if (!slot) return;
      this.slots.delete(blockId);
      try {
        const snapshot = await slot.transport.snapshot();
        this.saveSnapshot(blockId, {
          state: snapshot,
          code: slot.code,
          sourceHash: slot.sourceHash,
          preview: slot.preview,
        });
      } catch {
        this.snapshots.delete(blockId);
      }
      await slot.transport.dispose();
    });
  }

  /** 显式销毁某块并忘掉快照（块被真正删除时调用） */
  async drop(blockId: string): Promise<void> {
    await this.enqueue(blockId, async () => {
      const slot = this.slots.get(blockId);
      this.snapshots.delete(blockId);
      if (!slot) return;
      this.slots.delete(blockId);
      await slot.transport.dispose();
    });
  }

  async disposeAll(): Promise<void> {
    const ids = new Set([
      ...this.slots.keys(),
      ...this.snapshots.keys(),
      ...this.queues.keys(),
    ]);
    await Promise.all([...ids].map((id) => this.drop(id)));
  }

  private enqueue<T>(blockId: string, task: () => Promise<T>): Promise<T> {
    const previous = this.queues.get(blockId) ?? Promise.resolve();
    const result = previous.then(task, task);
    const tail = result.then(
      () => undefined,
      () => undefined,
    );
    this.queues.set(blockId, tail);
    void tail.then(() => {
      if (this.queues.get(blockId) === tail) this.queues.delete(blockId);
    });
    return result;
  }

  private mutateSlots<T>(task: () => Promise<T>): Promise<T> {
    const result = this.slotMutation.then(task, task);
    this.slotMutation = result.then(
      () => undefined,
      () => undefined,
    );
    return result;
  }

  private async acquire(blockId: string): Promise<PoolSlot> {
    for (;;) {
      const acquired = await this.mutateSlots(async (): Promise<
        { slot: PoolSlot } | { epoch: number }
      > => {
        const existing = this.slots.get(blockId);
        if (existing) {
          existing.lastUsed = this.now();
          existing.activeUses += 1;
          return { slot: existing };
        }

        const atCapacity = this.slots.size >= this.maxActive;
        const victim = atCapacity ? this.leastRecentlyUsedVictim() : undefined;
        if (atCapacity && !victim) {
          return { epoch: this.releaseEpoch };
        }
        if (victim) {
          this.slots.delete(victim.blockId);
          try {
            const snapshot = await victim.transport.snapshot();
            this.saveSnapshot(victim.blockId, {
              state: snapshot,
              code: victim.code,
              sourceHash: victim.sourceHash,
              preview: victim.preview,
            });
          } catch {
            this.snapshots.delete(victim.blockId);
          }
          await victim.transport.dispose();
        }

        const transport = this.createTransport();
        const restored = this.snapshots.get(blockId);
        try {
          if (restored !== undefined) {
            this.snapshots.delete(blockId);
            await transport.restore(restored.state);
          }
          const slot: PoolSlot = {
            blockId,
            transport,
            lastUsed: this.now(),
            activeUses: 1,
            code: restored?.code,
            sourceHash: restored?.sourceHash,
            preview: restored?.preview,
          };
          if (restored?.code) {
            const reloaded = await transport.load(
              restored.code,
              restored.sourceHash ?? '',
              { preview: restored.preview },
            );
            if (!reloaded.view) {
              slot.code = undefined;
              slot.sourceHash = undefined;
              slot.preview = undefined;
            }
          }
          this.slots.set(blockId, slot);
          return { slot };
        } catch (error) {
          await transport.dispose().catch(() => undefined);
          throw error;
        }
      });

      if ('slot' in acquired) return acquired.slot;
      await new Promise<void>((resolve) => {
        const wake = () => resolve();
        this.slotWaiters.push(wake);
        if (this.releaseEpoch !== acquired.epoch) {
          const index = this.slotWaiters.indexOf(wake);
          if (index >= 0) this.slotWaiters.splice(index, 1);
          resolve();
        }
      });
    }
  }

  private leastRecentlyUsedVictim(): PoolSlot | undefined {
    return [...this.slots.values()]
      .filter((slot) => slot.activeUses === 0)
      .sort((a, b) => a.lastUsed - b.lastUsed)[0];
  }

  private release(slot: PoolSlot): void {
    slot.activeUses = Math.max(0, slot.activeUses - 1);
    if (slot.activeUses > 0) return;
    this.releaseEpoch += 1;
    const waiters = this.slotWaiters.splice(0);
    for (const wake of waiters) wake();
  }

  private saveSnapshot(blockId: string, snapshot: PoolSnapshot): void {
    this.snapshots.delete(blockId);
    this.snapshots.set(blockId, snapshot);
    while (this.snapshots.size > this.maxSnapshots) {
      const oldest = this.snapshots.keys().next().value as string | undefined;
      if (oldest === undefined) break;
      this.snapshots.delete(oldest);
    }
  }
}

/**
 * 单块的“试跑发布”状态机：
 * 新版本先在沙箱里跑通（view 非空）才替换当前视图并递增 version；
 * 跑不通就保留最后有效版，只更新诊断与动作。
 */
export class BlockController {
  view: ViewNode | null = null;
  validatedSourceHash: string | null = null;
  version = 0;
  initialized = false;
  diagnostics: SandboxDiagnostic[] = [];
  actions: SandboxRender['actions'] = [];
  sharedUpdates: SharedUpdate[] = [];
  sharedValues: NonNullable<SandboxRender['sharedValues']> = {};
  queries: NonNullable<SandboxRender['queries']> = [];
  intervals: NonNullable<SandboxRender['intervals']> = [];
  private sourceHash = '';
  private failedStrictSourceHash: string | null = null;

  constructor(
    private readonly pool: BlockRuntimePool,
    readonly blockId: string,
  ) {}

  async publish(
    code: string,
    sourceHash: string,
    options: SandboxLoadOptions = {},
  ): Promise<{ published: boolean; version: number }> {
    this.sourceHash = sourceHash;
    try {
      const result = await this.pool.load(this.blockId, code, sourceHash, options);
      const valid = Boolean(result.view) || result.diagnostics.length === 0;
      if (valid) {
        this.failedStrictSourceHash = null;
        this.validatedSourceHash = options.preview ? null : sourceHash;
      } else if (!options.preview) {
        this.failedStrictSourceHash = sourceHash;
      }
      return this.apply(result);
    } catch (error) {
      return this.applyTransportError(error, sourceHash);
    }
  }

  async dispatch(
    handlerId: string,
    event: JsonValue,
    sourceHash: string,
  ): Promise<{ published: boolean; version: number }> {
    try {
      return this.apply(await this.pool.dispatch(this.blockId, handlerId, event, sourceHash));
    } catch (error) {
      return this.applyTransportError(error, sourceHash);
    }
  }

  /**
   * 传输层/沙箱初始化失败（如 Worker 或 QuickJS WASM 加载失败）不能静默空白：
   * 转成 runtime 诊断显式呈现，并触发上层 Autofix/失败文案。
   */
  private applyTransportError(
    error: unknown,
    sourceHash: string,
  ): { published: boolean; version: number } {
    const message = formatRuntimeError(error);
    this.diagnostics = [
      {
        blockId: this.blockId,
        phase: 'runtime',
        errorType: 'runtime',
        message: `界面运行时初始化失败：${message}`,
        sourceHash,
      },
    ];
    return { published: false, version: this.version };
  }

  /** 同消息其他块改了 useValue 后，把新值灌进来并重渲染 */
  async applyShared(
    updates: SharedUpdate[],
  ): Promise<{ published: boolean; version: number }> {
    if (this.failedStrictSourceHash === this.sourceHash) {
      return { published: false, version: this.version };
    }
    if (!this.initialized) {
      return { published: false, version: this.version };
    }
    try {
      return this.apply(await this.pool.applyShared(this.blockId, updates, this.sourceHash));
    } catch (error) {
      return this.applyTransportError(error, this.sourceHash);
    }
  }

  private apply(result: SandboxRender): { published: boolean; version: number } {
    this.diagnostics = result.diagnostics;
    this.actions = result.actions;
    this.sharedUpdates = result.sharedUpdates ?? [];
    this.sharedValues = result.sharedValues ?? {};
    if (!result.view && result.diagnostics.length > 0) {
      return { published: false, version: this.version };
    }
    this.view = result.view;
    this.queries = result.queries ?? [];
    this.intervals = result.intervals ?? [];
    this.initialized = true;
    this.version += 1;
    return { published: true, version: this.version };
  }
}
