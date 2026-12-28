import { BlockRuntimePool } from './block-runtime';
import { createWorkerBlockTransport } from './worker-transport';
import { CUTE_UI_RENDER_TAGS } from '../component-registry';

let sharedPool: BlockRuntimePool | null = null;

/** 全页共享一个池：同屏最多 6 个活跃 Worker，超出按 LRU 快照后销毁。 */
export function getSharedRuntimePool(): BlockRuntimePool {
  if (!sharedPool) {
    sharedPool = new BlockRuntimePool(
      () => createWorkerBlockTransport(CUTE_UI_RENDER_TAGS),
      6,
    );
  }
  return sharedPool;
}

let idleWarmed = false;

/**
 * 空闲预热沙箱：建一个临时 Worker 跑 warm（拉 QuickJS WASM 并编译）后释放。
 * 槽位按 blockId 绑定不能跨块复用，靠浏览器对 Worker 脚本与 WASM 的缓存
 * 让首块的真 Worker 冷启动变快；不占池子名额。
 */
export async function prewarmSandboxIdle(): Promise<void> {
  if (idleWarmed) return;
  idleWarmed = true;
  const transport = createWorkerBlockTransport(CUTE_UI_RENDER_TAGS);
  try {
    await transport.warm?.();
  } finally {
    await transport.dispose().catch(() => undefined);
  }
}
