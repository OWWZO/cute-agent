import { CompileCache } from './compile';
import type { CompileOutcome } from './types';

export type CompileWorkerRequest =
  | { type: 'compile'; id: number; blockId: string; source: string; final: boolean }
  | { type: 'drop'; blockId: string };

export interface CompileWorkerResponse {
  type: 'compiled';
  id: number;
  blockId: string;
  outcome: CompileOutcome;
}

const scope = self as unknown as {
  onmessage: ((event: MessageEvent<CompileWorkerRequest>) => void) | null;
  postMessage: (message: CompileWorkerResponse) => void;
};

const cache = new CompileCache();

scope.onmessage = (event) => {
  const message = event.data;
  if (message.type === 'drop') {
    cache.drop(message.blockId);
    return;
  }
  const outcome = cache.compile(message.blockId, message.source, message.final);
  scope.postMessage({ type: 'compiled', id: message.id, blockId: message.blockId, outcome });
};
