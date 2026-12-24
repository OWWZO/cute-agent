import type { CompileOutcome } from './types';
import type { CompileWorkerRequest, CompileWorkerResponse } from './compile.worker';
import { fnv1a } from './hash';

export type CompileTransport = (
  blockId: string,
  source: string,
  final: boolean,
) => Promise<CompileOutcome>;

export interface CompileSchedulerOptions {
  transport: CompileTransport;
  now?: () => number;
  setTimer?: (callback: () => void, ms: number) => number;
  clearTimer?: (id: number) => void;
  throttleMs?: number;
  onResult?: (blockId: string, outcome: CompileOutcome, final: boolean) => void;
}

interface Waiter {
  source: string;
  resolve: (outcome: CompileOutcome) => void;
}

interface BlockState {
  latestSource: string;
  latestFinal: boolean;
  lastStartedAt: number | null;
  lastClosedSignature: number;
  timer: number | null;
  inFlight: boolean;
  waiters: Waiter[];
}

/** 闭合节点计数：`</Tag>` 与自闭合 `/>`。涨了说明模型刚闭合了一个子树。 */
export function closedSignature(source: string): number {
  const matches = source.match(/<\/|\/>/g);
  return matches ? matches.length : 0;
}

/**
 * 编译调度：不逐 token 编译。
 * 只有出现新的闭合节点、或距上次编译已过 100ms、或流式结束（final）才真正发编译。
 */
export class CompileScheduler {
  private readonly transport: CompileTransport;
  private readonly now: () => number;
  private readonly setTimer: (callback: () => void, ms: number) => number;
  private readonly clearTimer: (id: number) => void;
  private readonly throttleMs: number;
  private readonly onResult?: CompileSchedulerOptions['onResult'];
  private blocks = new Map<string, BlockState>();

  constructor(options: CompileSchedulerOptions) {
    this.transport = options.transport;
    this.now = options.now ?? (() => Date.now());
    this.setTimer = options.setTimer ?? ((cb, ms) => setTimeout(cb, ms) as unknown as number);
    this.clearTimer = options.clearTimer ?? ((id) => clearTimeout(id));
    this.throttleMs = options.throttleMs ?? 100;
    this.onResult = options.onResult;
  }

  request(blockId: string, source: string, final: boolean): Promise<CompileOutcome> {
    let state = this.blocks.get(blockId);
    if (!state) {
      state = {
        latestSource: source,
        latestFinal: final,
        lastStartedAt: null,
        lastClosedSignature: -1,
        timer: null,
        inFlight: false,
        waiters: [],
      };
      this.blocks.set(blockId, state);
    }
    state.latestSource = source;
    state.latestFinal = final;

    const promise = new Promise<CompileOutcome>((resolve) => {
      state!.waiters.push({ source, resolve });
    });
    this.pump(blockId);
    return promise;
  }

  drop(blockId: string): void {
    const state = this.blocks.get(blockId);
    if (state?.timer !== null && state?.timer !== undefined) {
      this.clearTimer(state.timer);
    }
    for (const waiter of state?.waiters ?? []) {
      waiter.resolve({
        status: 'incomplete',
        code: null,
        diagnostics: [],
        sourceHash: fnv1a(waiter.source),
      });
    }
    this.blocks.delete(blockId);
  }

  dispose(): void {
    for (const blockId of [...this.blocks.keys()]) {
      this.drop(blockId);
    }
  }

  private pump(blockId: string): void {
    const state = this.blocks.get(blockId);
    if (!state || state.inFlight) return;

    const source = state.latestSource;
    const final = state.latestFinal;
    const signature = closedSignature(source);
    const elapsed = state.lastStartedAt === null ? Infinity : this.now() - state.lastStartedAt;
    const hasNewClosedNode = signature > state.lastClosedSignature;
    const shouldRunNow =
      final || state.lastStartedAt === null || hasNewClosedNode || elapsed >= this.throttleMs;

    if (!shouldRunNow) {
      if (state.timer === null) {
        state.timer = this.setTimer(() => {
          state.timer = null;
          this.pump(blockId);
        }, Math.max(0, this.throttleMs - elapsed));
      }
      return;
    }

    state.inFlight = true;
    state.lastStartedAt = this.now();
    state.lastClosedSignature = signature;

    const finish = (outcome: CompileOutcome) => {
      state.inFlight = false;
      const waiters = state.waiters;
      state.waiters = [];
      for (const waiter of waiters) waiter.resolve(outcome);
      this.onResult?.(blockId, outcome, final);
      if (state.latestSource !== source || state.latestFinal !== final) {
        this.pump(blockId);
      }
    };

    this.transport(blockId, source, final).then(finish, (error: unknown) => {
        const message = error instanceof Error ? error.message : String(error);
        const sourceHash = fnv1a(source);
        finish({
          status: 'error',
          code: null,
          diagnostics: [
            {
              blockId,
              phase: 'compile',
              errorType: 'syntax',
              line: 1,
              column: 1,
              message: `编译 Worker 异常: ${message}`,
              snippet: source.slice(0, 80),
              sourceHash,
            },
          ],
          sourceHash,
        });
      });
  }
}

export interface WorkerCompileTransport {
  transport: CompileTransport;
  dispose: () => void;
}

/** 浏览器端用：懒加载编译 Worker（首次出现 UI 块时才创建）。 */
export function createWorkerTransport(): WorkerCompileTransport {
  const worker = new Worker(new URL('./compile.worker.ts', import.meta.url), {
    type: 'module',
  });
  const pending = new Map<
    number,
    { resolve: (outcome: CompileOutcome) => void; reject: (error: Error) => void }
  >();
  let seq = 0;

  worker.onmessage = (event: MessageEvent<CompileWorkerResponse>) => {
    const message = event.data;
    if (message.type !== 'compiled') return;
    const entry = pending.get(message.id);
    if (!entry) return;
    pending.delete(message.id);
    entry.resolve(message.outcome);
  };

  worker.onerror = (event) => {
    const error = new Error(event.message || 'compile worker error');
    for (const entry of pending.values()) entry.reject(error);
    pending.clear();
  };

  return {
    transport: (blockId, source, final) =>
      new Promise<CompileOutcome>((resolve, reject) => {
        const id = ++seq;
        pending.set(id, { resolve, reject });
        const request: CompileWorkerRequest = {
          type: 'compile',
          id,
          blockId,
          source,
          final,
        };
        worker.postMessage(request);
      }),
    dispose: () => {
      worker.terminate();
      const error = new Error('compile worker disposed');
      for (const entry of pending.values()) entry.reject(error);
      pending.clear();
    },
  };
}

let sharedScheduler: CompileScheduler | null = null;

/** 首次出现 cute-ui 块后才创建 Worker；全页共用一个编译调度器。 */
export function getSharedCompileScheduler(): CompileScheduler {
  if (!sharedScheduler) {
    sharedScheduler = new CompileScheduler({
      transport: createWorkerTransport().transport,
    });
  }
  return sharedScheduler;
}
