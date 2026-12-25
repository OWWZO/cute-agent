import type {
  JsonValue,
  SandboxDiagnostic,
  SandboxRender,
  SharedUpdate,
  ViewNode,
} from '../protocol';
import { SandboxSession, type SandboxOptions } from './sandbox';

/** 单块的执行传输层：可以跑在进程内（测试），也可以跑在独立 Worker 里（浏览器） */
export interface BlockTransport {
  load(code: string, sourceHash: string): Promise<SandboxRender>;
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
    async load(code, sourceHash) {
      return (await session()).load(code, sourceHash);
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
  code?: string;
  sourceHash?: string;
}

interface PoolSnapshot {
  state: string;
  code?: string;
  sourceHash?: string;
}

/**
 * 活跃块 LRU 池：最多同时保留 maxActive 个 Worker；
 * 超限时把最久未用的块快照成 JSON 后销毁，滚回来时恢复快照重建。
 */
export class BlockRuntimePool {
  private slots = new Map<string, PoolSlot>();
  private snapshots = new Map<string, PoolSnapshot>();

  constructor(
    private readonly createTransport: () => BlockTransport,
    private readonly maxActive = 6,
    private readonly now: () => number = () => Date.now(),
  ) {}

  get activeCount(): number {
    return this.slots.size;
  }

  has(blockId: string): boolean {
    return this.slots.has(blockId);
  }

  async load(blockId: string, code: string, sourceHash: string): Promise<SandboxRender> {
    const slot = await this.ensure(blockId);
    const result = await slot.transport.load(code, sourceHash);
    if (result.view) {
      slot.code = code;
      slot.sourceHash = sourceHash;
    }
    return result;
  }

  async dispatch(
    blockId: string,
    handlerId: string,
    event: JsonValue,
    sourceHash: string,
  ): Promise<SandboxRender> {
    const slot = await this.ensure(blockId);
    return slot.transport.dispatch(handlerId, event, sourceHash);
  }

  async applyShared(
    blockId: string,
    updates: SharedUpdate[],
    sourceHash: string,
  ): Promise<SandboxRender> {
    const slot = await this.ensure(blockId);
    return slot.transport.applyShared(updates, sourceHash);
  }

  /** 显式销毁某块（块被删除或滚出消息时调用） */
  async drop(blockId: string): Promise<void> {
    const slot = this.slots.get(blockId);
    this.snapshots.delete(blockId);
    if (!slot) return;
    this.slots.delete(blockId);
    await slot.transport.dispose();
  }

  async disposeAll(): Promise<void> {
    const ids = [...this.slots.keys()];
    await Promise.all(ids.map((id) => this.drop(id)));
  }

  private async ensure(blockId: string): Promise<PoolSlot> {
    const existing = this.slots.get(blockId);
    if (existing) {
      existing.lastUsed = this.now();
      return existing;
    }

    if (this.slots.size >= this.maxActive) {
      const victim = [...this.slots.values()].sort((a, b) => a.lastUsed - b.lastUsed)[0];
      this.slots.delete(victim.blockId);
      try {
        const snapshot = await victim.transport.snapshot();
        this.snapshots.set(victim.blockId, {
          state: snapshot,
          code: victim.code,
          sourceHash: victim.sourceHash,
        });
      } catch {
        this.snapshots.delete(victim.blockId);
      }
      await victim.transport.dispose();
    }

    const transport = this.createTransport();
    const restored = this.snapshots.get(blockId);
    if (restored !== undefined) {
      this.snapshots.delete(blockId);
      await transport.restore(restored.state);
    }
    const slot: PoolSlot = {
      blockId,
      transport,
      lastUsed: this.now(),
      code: restored?.code,
      sourceHash: restored?.sourceHash,
    };
    if (restored?.code) {
      const reloaded = await transport.load(restored.code, restored.sourceHash ?? '');
      if (!reloaded.view) {
        slot.code = undefined;
        slot.sourceHash = undefined;
      }
    }
    this.slots.set(blockId, slot);
    return slot;
  }
}

/**
 * 单块的“试跑发布”状态机：
 * 新版本先在沙箱里跑通（view 非空）才替换当前视图并递增 version；
 * 跑不通就保留最后有效版，只更新诊断与动作。
 */
export class BlockController {
  view: ViewNode | null = null;
  version = 0;
  initialized = false;
  diagnostics: SandboxDiagnostic[] = [];
  actions: SandboxRender['actions'] = [];
  sharedUpdates: SharedUpdate[] = [];
  sharedValues: NonNullable<SandboxRender['sharedValues']> = {};
  private sourceHash = '';

  constructor(
    private readonly pool: BlockRuntimePool,
    readonly blockId: string,
  ) {}

  async publish(code: string, sourceHash: string): Promise<{ published: boolean; version: number }> {
    this.sourceHash = sourceHash;
    try {
      return this.apply(await this.pool.load(this.blockId, code, sourceHash));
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
    const message = error instanceof Error ? error.message : String(error);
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
    if (!result.view) {
      return { published: false, version: this.version };
    }
    this.view = result.view;
    this.initialized = true;
    this.version += 1;
    return { published: true, version: this.version };
  }
}
