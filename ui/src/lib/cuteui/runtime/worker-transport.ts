import type { JsonValue } from '../protocol';
import type { BlockTransport } from './block-runtime';
import type { RuntimeWorkerRequest, RuntimeWorkerResponse } from './runtime.worker';

type DistributiveOmit<T, K extends PropertyKey> = T extends unknown ? Omit<T, K> : never;
type RequestBody = DistributiveOmit<RuntimeWorkerRequest, 'id'>;

/** 浏览器端：每个块一个独立 Worker，Worker 内一个 QuickJS 沙箱会话。 */
export function createWorkerBlockTransport(tags: string[]): BlockTransport {
  const worker = new Worker(new URL('./runtime.worker.ts', import.meta.url), {
    type: 'module',
  });
  let seq = 0;
  const pending = new Map<
    number,
    { resolve: (message: RuntimeWorkerResponse) => void; reject: (error: Error) => void }
  >();

  worker.onmessage = (event: MessageEvent<RuntimeWorkerResponse>) => {
    const message = event.data;
    const entry = pending.get(message.id);
    if (!entry) return;
    pending.delete(message.id);
    entry.resolve(message);
  };
  worker.onerror = (event) => {
    const error = new Error(event.message || 'runtime worker error');
    for (const entry of pending.values()) entry.reject(error);
    pending.clear();
  };

  const call = (request: RequestBody): Promise<RuntimeWorkerResponse> =>
    new Promise((resolve, reject) => {
      const id = ++seq;
      pending.set(id, { resolve, reject });
      worker.postMessage({ ...request, id } as RuntimeWorkerRequest);
    });

  const loaded = async (request: RequestBody) => {
    const response = await call(request);
    if (response.type === 'error') throw new Error(response.message);
    if (response.type !== 'loaded') throw new Error('unexpected worker response');
    return response.result;
  };

  return {
    async warm() {
      const response = await call({ type: 'warm' });
      if (response.type === 'error') throw new Error(response.message);
    },
    load: (code, sourceHash, options) =>
      loaded({
        type: 'load',
        code,
        sourceHash,
        preview: options?.preview ?? false,
        tags,
      }),
    dispatch: (handlerId, event: JsonValue, sourceHash) =>
      loaded({ type: 'dispatch', handlerId, event, sourceHash }),
    applyShared: (updates, sourceHash) => loaded({ type: 'applyShared', updates, sourceHash }),
    async snapshot() {
      const response = await call({ type: 'snapshot' });
      if (response.type !== 'snapshot') throw new Error('unexpected worker response');
      return response.snapshot;
    },
    async restore(snapshot) {
      const response = await call({ type: 'restore', snapshot });
      if (response.type === 'error') throw new Error(response.message);
    },
    async dispose() {
      await call({ type: 'dispose' }).catch(() => undefined);
      worker.terminate();
      const error = new Error('runtime worker disposed');
      for (const entry of pending.values()) entry.reject(error);
      pending.clear();
    },
  };
}
