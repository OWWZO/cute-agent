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
