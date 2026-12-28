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
  final: boolean;
  resolve: (outcome: CompileOutcome) => void;
}

interface BlockState {
  latestSource: string;
  latestFinal: boolean;
  lastStartedAt: number | null;
  lastClosedSignature: number;
  timer: number | null;
  inFlight: boolean;
  inFlightSource: string | null;
  inFlightFinal: boolean;
  waiters: Waiter[];
}

/** 闭合节点计数：`</Tag>` 与自闭合 `/>`。涨了说明模型刚闭合了一个子树。 */
export function closedSignature(source: string): number {
  const matches = source.match(/<\/|\/>/g);
  return matches ? matches.length : 0;
}

/**
 * 编译调度：不逐 token 编译。
 * 只有出现新的闭合节点、或距上次编译已过 30ms、或流式结束（final）才真正发编译。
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
    this.throttleMs = options.throttleMs ?? 30;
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
        inFlightSource: null,
        inFlightFinal: false,
        waiters: [],
      };
      this.blocks.set(blockId, state);
    }
    state.latestSource = source;
    state.latestFinal = final;
    this.supersedeIdleWaiters(state, source, final);

    const promise = new Promise<CompileOutcome>((resolve) => {
      state!.waiters.push({ source, final, resolve });
    });
    this.pump(blockId);
    return promise;
  }

  private supersedeIdleWaiters(
    state: BlockState,
    source: string,
    final: boolean,
  ): void {
    const kept: Waiter[] = [];
    const superseded: Waiter[] = [];
    for (const waiter of state.waiters) {
      const matchesNewRequest =
        waiter.source === source && waiter.final === final;
      const matchesActiveRequest =
        state.inFlight &&
        waiter.source === state.inFlightSource &&
        waiter.final === state.inFlightFinal;
      if (matchesNewRequest || matchesActiveRequest) {
        kept.push(waiter);
      } else {
        superseded.push(waiter);
      }
    }
    state.waiters = kept;
    for (const waiter of superseded) {
      waiter.resolve({
        status: 'incomplete',
        code: null,
        diagnostics: [],
        sourceHash: fnv1a(waiter.source),
      });
    }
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

    if (state.timer !== null) {
      this.clearTimer(state.timer);
      state.timer = null;
    }
    state.inFlight = true;
    state.inFlightSource = source;
    state.inFlightFinal = final;
    state.lastStartedAt = this.now();
    state.lastClosedSignature = signature;

    const finish = (outcome: CompileOutcome) => {
      state.inFlight = false;
      state.inFlightSource = null;
      const matching: Waiter[] = [];
      const remaining: Waiter[] = [];
      for (const waiter of state.waiters) {
        if (waiter.source === source && waiter.final === final) {
          matching.push(waiter);
        } else {
          remaining.push(waiter);
        }
      }
      state.waiters = remaining;
      for (const waiter of matching) waiter.resolve(outcome);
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
              errorType: 'infrastructure',
              line: 1,
              column: 1,
              message: `编译服务不可用: ${message}`,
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
  /** 空闲时提前创建编译 Worker，首块不用等 Worker 冷启动。 */
  prewarm: () => void;
  dispose: () => void;
}

export interface CompileWorkerLike {
  onmessage: ((event: MessageEvent<CompileWorkerResponse>) => void) | null;
  onerror: ((event: ErrorEvent) => void) | null;
  onmessageerror: ((event: MessageEvent) => void) | null;
  postMessage: (message: CompileWorkerRequest) => void;
  terminate: () => void;
}

interface PendingCompile {
  blockId: string;
  source: string;
  final: boolean;
  resolve: (outcome: CompileOutcome) => void;
  reject: (error: Error) => void;
}

export interface WorkerCompileTransportOptions {
  createWorker?: () => CompileWorkerLike;
  loadFallback?: () => Promise<CompileTransport>;
}

function createBrowserCompileWorker(): CompileWorkerLike {
  return new Worker(new URL('./compile.worker.ts', import.meta.url), {
    type: 'module',
  }) as unknown as CompileWorkerLike;
}

async function loadMainThreadTransport(): Promise<CompileTransport> {
  const { CompileCache } = await import('./compile');
  const cache = new CompileCache();
  return (blockId, source, final) =>
    Promise.resolve(cache.compile(blockId, source, final));
}

/**
 * 浏览器端用：优先编译 Worker。
 * Worker 创建失败或运行报错时，懒加载主线程编译器兜底；失败状态在本传输实例内保持，
 * 同一会话后续块不再重复创建 Worker。
 */
export function createWorkerTransport(
  options: WorkerCompileTransportOptions = {},
): WorkerCompileTransport {
  const createWorker = options.createWorker ?? createBrowserCompileWorker;
  const loadFallback = options.loadFallback ?? loadMainThreadTransport;
  const pending = new Map<number, PendingCompile>();
  let worker: CompileWorkerLike | null = null;
  let workerFailed = false;
  let disposed = false;
  let fallbackPromise: Promise<CompileTransport> | null = null;
  let seq = 0;

  const fallback = () => {
    fallbackPromise ??= loadFallback();
    return fallbackPromise;
  };

  const runFallback: CompileTransport = async (blockId, source, final) => {
    const transport = await fallback();
    return transport(blockId, source, final);
  };

  const failWorker = (error: Error) => {
    if (workerFailed) return;
    workerFailed = true;
    const failedWorker = worker;
    worker = null;
    try {
      failedWorker?.terminate();
    } catch {
      // Worker 已不可用时终止失败无需继续处理，当前请求仍走主线程兜底。
    }
    const entries = [...pending.values()];
    pending.clear();
    for (const entry of entries) {
      void runFallback(entry.blockId, entry.source, entry.final).then(
        entry.resolve,
        (fallbackError: unknown) => {
          const message =
            fallbackError instanceof Error
              ? fallbackError.message
              : String(fallbackError);
          entry.reject(new Error(`${error.message}; 主线程编译也失败: ${message}`));
        },
      );
    }
  };

  const ensureWorker = (): CompileWorkerLike | null => {
    if (disposed || workerFailed) return null;
    if (worker) return worker;
    try {
      const created = createWorker();
      created.onmessage = (event) => {
        const message = event.data;
        if (message.type !== 'compiled') return;
        const entry = pending.get(message.id);
        if (!entry) return;
        pending.delete(message.id);
        entry.resolve(message.outcome);
      };
      created.onerror = (event) => {
        failWorker(new Error(event.message || 'compile worker error'));
      };
      created.onmessageerror = () => {
        failWorker(new Error('compile worker message error'));
      };
      worker = created;
      return created;
    } catch {
      workerFailed = true;
      return null;
    }
  };

  return {
    prewarm: () => {
      if (!disposed && !workerFailed) ensureWorker();
    },
    transport: (blockId, source, final) => {
      if (disposed) {
        return Promise.reject(new Error('编译服务已关闭'));
      }
      if (workerFailed) {
        return runFallback(blockId, source, final);
      }
      const currentWorker = ensureWorker();
      if (!currentWorker) {
        return runFallback(blockId, source, final);
      }
      return new Promise<CompileOutcome>((resolve, reject) => {
        const id = ++seq;
        pending.set(id, { blockId, source, final, resolve, reject });
        const request: CompileWorkerRequest = {
          type: 'compile',
          id,
          blockId,
          source,
          final,
        };
        try {
          currentWorker.postMessage(request);
        } catch (error) {
          failWorker(
            error instanceof Error ? error : new Error(String(error)),
          );
        }
      });
    },
    dispose: () => {
      disposed = true;
      workerFailed = true;
      try {
        worker?.terminate();
      } catch {
        // 已终止的 Worker 无需重复处理。
      }
      worker = null;
      const error = new Error('编译服务已关闭');
      for (const entry of pending.values()) entry.reject(error);
      pending.clear();
    },
  };
}

let sharedScheduler: CompileScheduler | null = null;
let sharedTransport: WorkerCompileTransport | null = null;

/** 全页共用一个编译调度器与编译 Worker。 */
export function getSharedCompileScheduler(): CompileScheduler {
  if (!sharedScheduler) {
    sharedTransport = createWorkerTransport();
    sharedScheduler = new CompileScheduler({
      transport: sharedTransport.transport,
    });
  }
  return sharedScheduler;
}

/** 空闲预热：提前把共享编译 Worker 建好，首块编译不冷启动。 */
export function prewarmSharedCompileWorker(): void {
  getSharedCompileScheduler();
  sharedTransport?.prewarm();
}
