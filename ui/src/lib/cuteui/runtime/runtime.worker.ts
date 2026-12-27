import type { JsonValue, SandboxRender, SharedUpdate } from '../protocol';
import { formatRuntimeError } from './error-message';
import { SandboxSession } from './sandbox';

export type RuntimeWorkerRequest =
  | { id: number; type: 'warm' }
  | {
      id: number;
      type: 'load';
      code: string;
      sourceHash: string;
      preview?: boolean;
      tags: string[];
    }
  | { id: number; type: 'dispatch'; handlerId: string; event: JsonValue; sourceHash: string }
  | { id: number; type: 'applyShared'; updates: SharedUpdate[]; sourceHash: string }
  | { id: number; type: 'snapshot' }
  | { id: number; type: 'restore'; snapshot: string }
  | { id: number; type: 'dispose' };

export type RuntimeWorkerResponse =
  | { id: number; type: 'loaded'; result: SandboxRender }
  | { id: number; type: 'snapshot'; snapshot: string }
  | { id: number; type: 'done' }
  | { id: number; type: 'error'; message: string };

const scope = self as unknown as {
  onmessage: ((event: MessageEvent<RuntimeWorkerRequest>) => void) | null;
  postMessage: (message: RuntimeWorkerResponse) => void;
};

let sessionPromise: Promise<SandboxSession> | null = null;
const session = (tags?: string[]) =>
  (sessionPromise ??= SandboxSession.create(tags ? { tags } : {}));

async function handle(message: RuntimeWorkerRequest): Promise<void> {
  try {
    if (message.type === 'dispose') {
      if (sessionPromise) {
        (await sessionPromise).dispose();
        sessionPromise = null;
      }
      scope.postMessage({ id: message.id, type: 'done' });
      return;
    }
    if (message.type === 'warm') {
      await session();
      scope.postMessage({ id: message.id, type: 'done' });
      return;
    }
    const current = await session(message.type === 'load' ? message.tags : undefined);
    if (message.type === 'load') {
      current.declareTags(message.tags);
      const result = current.load(message.code, message.sourceHash, {
        preview: message.preview,
      });
      scope.postMessage({ id: message.id, type: 'loaded', result });
      return;
    }
    if (message.type === 'dispatch') {
      const result = current.dispatch(message.handlerId, message.event, message.sourceHash);
      scope.postMessage({ id: message.id, type: 'loaded', result });
      return;
    }
    if (message.type === 'applyShared') {
      const result = current.applyShared(message.updates, message.sourceHash);
      scope.postMessage({ id: message.id, type: 'loaded', result });
      return;
    }
    if (message.type === 'snapshot') {
      scope.postMessage({ id: message.id, type: 'snapshot', snapshot: current.snapshot() });
      return;
    }
    current.restore(message.snapshot);
    scope.postMessage({ id: message.id, type: 'done' });
  } catch (error) {
    scope.postMessage({
      id: message.id,
      type: 'error',
      message: formatRuntimeError(error),
    });
  }
}

scope.onmessage = (event) => {
  void handle(event.data);
};
