import type { JsonValue, SandboxAction, SharedUpdate } from '../protocol';
import { BlockController, BlockRuntimePool } from './block-runtime';
import type { SandboxLoadOptions } from './sandbox';

export interface MessageRuntimeUpdate {
  blockId: string;
  published: boolean;
  version: number;
  actions?: SandboxAction[];
}

type RuntimeListener = () => void;

/**
 * 一条消息内所有界面块的协调器：
 * 负责把某个块产生/改动的 useValue 广播给同消息的其他块，让跨块联动成立。
 */
export class MessageRuntime {
  private controllers = new Map<string, BlockController>();
  private listeners = new Map<string, Set<RuntimeListener>>();
  private shared = new Map<string, JsonValue>();
  private disposed = false;

  constructor(private readonly pool: BlockRuntimePool) {}

  controller(blockId: string): BlockController {
    let controller = this.controllers.get(blockId);
    if (!controller) {
      controller = new BlockController(this.pool, blockId);
      this.controllers.set(blockId, controller);
    }
    return controller;
  }

  getShared(key: string): JsonValue | undefined {
    return this.shared.get(key);
  }

  subscribe(blockId: string, listener: RuntimeListener): () => void {
    let listeners = this.listeners.get(blockId);
    if (!listeners) {
      listeners = new Set();
      this.listeners.set(blockId, listeners);
    }
    listeners.add(listener);
    return () => {
      listeners.delete(listener);
      if (listeners.size === 0) this.listeners.delete(blockId);
    };
  }

  async publish(
    blockId: string,
    code: string,
    sourceHash: string,
    options: SandboxLoadOptions = {},
  ): Promise<MessageRuntimeUpdate[]> {
    if (this.disposed) return [];
    const controller = this.controller(blockId);
    let result = await controller.publish(code, sourceHash, options);
    if (this.disposed) return [];
    const updates: MessageRuntimeUpdate[] = [{ blockId, ...result }];

    if (result.published) {
      const existing: SharedUpdate[] = [...this.shared.entries()].map(
        ([key, value]) => ({ key, value }),
      );
      if (existing.length > 0) {
        result = await controller.applyShared(existing);
        if (this.disposed) return [];
        updates.push({ blockId, ...result });
      }

      const seeded: SharedUpdate[] = [];
      for (const [key, value] of Object.entries(controller.sharedValues)) {
        if (this.shared.has(key)) continue;
        this.shared.set(key, value);
        seeded.push({ key, value });
      }

      this.notify(blockId);
      if (seeded.length > 0) {
        const broadcasted = await this.broadcast(blockId, seeded);
        if (this.disposed) return [];
        updates.push(...broadcasted);
      }
    }

    return updates;
  }

  async prewarm(blockId: string): Promise<void> {
    if (this.disposed) return;
    await this.pool.prewarm(blockId);
  }

  async dispatch(
    blockId: string,
    handlerId: string,
    event: JsonValue,
    sourceHash: string,
  ): Promise<MessageRuntimeUpdate[]> {
    if (this.disposed) return [];
    const controller = this.controller(blockId);
    const result = await controller.dispatch(handlerId, event, sourceHash);
    if (this.disposed) return [];
    const updates: MessageRuntimeUpdate[] = [
      { blockId, ...result, actions: controller.actions.slice() },
    ];

    const changed: SharedUpdate[] = controller.sharedUpdates;
    if (changed.length === 0) return updates;
    for (const update of changed) this.shared.set(update.key, update.value);

    this.notify(blockId);
    const broadcasted = await this.broadcast(blockId, changed);
    if (this.disposed) return [];
    updates.push(...broadcasted);
    return updates;
  }

  /**
   * 宿主本地能力（useQuery）只回灌当前块，不把查询结果混入 useValue 的跨块广播。
   */
  async applyLocalShared(
    blockId: string,
    updates: SharedUpdate[],
  ): Promise<MessageRuntimeUpdate | null> {
    if (this.disposed) return null;
    const controller = this.controller(blockId);
    const result = await controller.applyShared(updates);
    if (this.disposed) return null;
    if (result.published) this.notify(blockId);
    return { blockId, ...result };
  }

  async release(blockId: string): Promise<void> {
    this.controllers.delete(blockId);
    this.listeners.delete(blockId);
    // 停放而非销毁：组件重挂时按 blockId 恢复状态，表单值不因新消息被清空。
    await this.pool.park(blockId);
  }

  async dispose(): Promise<void> {
    if (this.disposed) return;
    this.disposed = true;
    const ids = new Set([
      ...this.controllers.keys(),
      ...this.listeners.keys(),
    ]);
    this.controllers.clear();
    this.listeners.clear();
    this.shared.clear();
    await Promise.all([...ids].map((blockId) => this.pool.park(blockId)));
  }

  private async broadcast(
    sourceBlockId: string,
    updates: SharedUpdate[],
  ): Promise<MessageRuntimeUpdate[]> {
    const results: MessageRuntimeUpdate[] = [];
    for (const other of this.controllers.values()) {
      if (this.disposed) break;
      if (other.blockId === sourceBlockId || !other.initialized) continue;
      const applied = await other.applyShared(updates);
      if (this.disposed) break;
      results.push({ blockId: other.blockId, ...applied });
      if (applied.published) this.notify(other.blockId);
    }
    return results;
  }

  private notify(blockId: string): void {
    for (const listener of this.listeners.get(blockId) ?? []) {
      listener();
    }
  }
}
