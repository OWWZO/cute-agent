import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { dispatchCuteUiActions } from '@/lib/cuteui/bridge';
import type {
  JsonValue,
  SandboxDiagnostic,
  SandboxIntervalRequest,
  SandboxQueryRequest,
  ViewNode,
} from '@/lib/cuteui/protocol';
import { BlockController, BlockRuntimePool } from '@/lib/cuteui/runtime/block-runtime';
import { createFrameCoalescer } from '@/lib/cuteui/runtime/frame-coalesce';
import {
  HostQueryClient,
  hostQueryClient,
} from '@/lib/cuteui/runtime/host-query';
import { MessageRuntime } from '@/lib/cuteui/runtime/message-runtime';
import { getSharedRuntimePool } from '@/lib/cuteui/runtime/shared-pool';
import { ViewTree, collectViewDiagnostics } from './ViewTree';
import { SmoothHeight } from './SmoothHeight';

export interface CuteUiBlockProps {
  blockId: string;
  /** 编译产物（JSX 已转成 h(...) 调用） */
  code: string;
  sourceHash: string;
  final: boolean;
  incomplete?: boolean;
  stale?: boolean;
  pool?: BlockRuntimePool;
  runtime?: MessageRuntime;
  queryClient?: HostQueryClient;
  sessionId?: string;
  messageId?: string;
  /** 历史回放：不播入场动画、高度直通，切换会话不闪。 */
  history?: boolean;
  /** 视图未就绪等高占位，防 0 高塌陷后长高顶版面。 */
  reservedHeight?: number;
  onDiagnostics?: (diagnostics: SandboxDiagnostic[]) => void;
  onValidated?: (hash: string) => void;
}

let gestureSeq = 0;

function nextGestureId(): string {
  return globalThis.crypto?.randomUUID?.() ?? `gesture-${Date.now()}-${++gestureSeq}`;
}

/**
 * 单个 JS 界面块的渲染入口：
 * 编译产物交给沙箱试跑，成功才发布新视图；交互事件回沙箱重算后刷新视图。
 */
export function CuteUiBlock({
  blockId,
  code,
  sourceHash,
  final,
  incomplete = false,
  stale = false,
  pool,
  runtime,
  queryClient,
  sessionId,
  messageId,
  history = false,
  reservedHeight,
  onDiagnostics,
  onValidated,
}: CuteUiBlockProps) {
  const fallbackRuntimeRef = useRef<MessageRuntime | null>(null);
  if (!runtime && !fallbackRuntimeRef.current) {
    fallbackRuntimeRef.current = new MessageRuntime(pool ?? getSharedRuntimePool());
  }
  const activeRuntime = runtime ?? fallbackRuntimeRef.current!;
  const runtimeRef = useRef(activeRuntime);
  runtimeRef.current = activeRuntime;
  const sourceHashRef = useRef(sourceHash);
  sourceHashRef.current = sourceHash;
  const onDiagnosticsRef = useRef(onDiagnostics);
  onDiagnosticsRef.current = onDiagnostics;
  const preview = !final;
  const latestPublishRef = useRef({ code, sourceHash, preview });
  latestPublishRef.current = { code, sourceHash, preview };
  const publishedRef = useRef<{
    code: string;
    sourceHash: string;
    preview: boolean;
  } | null>(null);
  const publishingRef = useRef(false);
  const mountedRef = useRef(true);

  // 重挂时直接恢复 runtime 里已有的 view，第一帧就是渲染好的界面，
  // 不先闪一帧占位。
  const [view, setView] = useState<ViewNode | null>(
    () => activeRuntime.controller(blockId).view,
  );
  const [version, setVersion] = useState(0);
  const [strictHash, setStrictHash] = useState<string | null>(null);
  const [runtimeDiagnostics, setRuntimeDiagnostics] = useState<SandboxDiagnostic[]>([]);
  const [queryState, setQueryState] = useState<{
    blockId: string;
    items: SandboxQueryRequest[];
  }>({ blockId: '', items: [] });
  const [intervalState, setIntervalState] = useState<{
    blockId: string;
    items: SandboxIntervalRequest[];
  }>({ blockId: '', items: [] });
  const queryControllersRef = useRef(new Map<string, AbortController>());
  const queryInFlightRef = useRef(new Map<string, Promise<void>>());
  const queryAppliedRef = useRef(new Map<string, string>());
  const coalescerRef = useRef<ReturnType<
    typeof createFrameCoalescer<{
      handlerId: string;
      event: JsonValue;
      source?: 'user' | 'synthetic';
    }>
  > | null>(null);

  const sync = useCallback(() => {
    const controller: BlockController = runtimeRef.current.controller(blockId);
    setStrictHash(controller.validatedSourceHash);
    setView(controller.view);
    setVersion(controller.version);
    setRuntimeDiagnostics(controller.diagnostics);
    setQueryState((current) => {
      const next = controller.queries;
      if (
        current.blockId === blockId &&
        JSON.stringify(current.items) === JSON.stringify(next)
      ) {
        return current;
      }
      return { blockId, items: next };
    });
    setIntervalState((current) => {
      const next = controller.intervals;
      if (
        current.blockId === blockId &&
        JSON.stringify(current.items) === JSON.stringify(next)
      ) {
        return current;
      }
      return { blockId, items: next };
    });
  }, [blockId]);

  const validationDiagnostics = useMemo<SandboxDiagnostic[]>(() => {
    // 诊断只在终态用；流式每帧遍历整树校验纯属浪费主线程。
    if (!view || !final) return [];
    return collectViewDiagnostics(view).map((item) => ({
      blockId,
      phase: 'validate' as const,
      errorType: item.errorType,
      message: item.message,
      sourceHash: strictHash ?? '',
    }));
  }, [view, blockId, strictHash, final]);

  useEffect(() => {
    if (!final) return;
    const current = [...runtimeDiagnostics, ...validationDiagnostics].filter(
      (diagnostic) => diagnostic.sourceHash === sourceHash,
    );
    onDiagnosticsRef.current?.(current);
    if (strictHash === sourceHash && current.length === 0) onValidated?.(sourceHash);
  }, [final, sourceHash, strictHash, view, runtimeDiagnostics, validationDiagnostics, onValidated]);

  const runEvent = useCallback((
    handlerId: string,
    event: JsonValue,
    source: 'user' | 'synthetic' = 'user',
  ) => {
    void runtimeRef.current
      .dispatch(blockId, handlerId, event, sourceHashRef.current)
      .then(async (updates) => {
        sync();
        const update = updates.find((item) => item.blockId === blockId);
        if (!update?.actions?.length) return;
        const outcomes = await dispatchCuteUiActions(update.actions, {
          gestureId: source === 'user' ? nextGestureId() : '',
          sessionId,
          messageId,
        });
        const rejected = outcomes.flatMap((outcome) =>
          outcome.ok ? [] : [outcome.reason],
        );
        if (rejected.length > 0) console.warn('[cuteui] 动作诊断', rejected);
      });
  }, [blockId, messageId, sessionId, sync]);

  if (!coalescerRef.current) {
    coalescerRef.current = createFrameCoalescer(({ handlerId, event, source }) => {
      runEvent(handlerId, event, source);
    });
  }

  useEffect(() => {
    sync();
    const unsubscribe = activeRuntime.subscribe(blockId, sync);
    return () => {
      unsubscribe();
      void activeRuntime.release(blockId);
    };
  }, [activeRuntime, blockId, sync]);

  useEffect(() => {
    if (runtime) return undefined;
    return () => {
      void fallbackRuntimeRef.current?.dispose();
    };
  }, [runtime]);

  useEffect(() => {
    mountedRef.current = true;
    publishedRef.current = null;
    for (const controller of queryControllersRef.current.values()) controller.abort();
    queryControllersRef.current.clear();
    queryInFlightRef.current.clear();
    queryAppliedRef.current.clear();
    return () => {
      mountedRef.current = false;
      for (const controller of queryControllersRef.current.values()) controller.abort();
      queryControllersRef.current.clear();
      queryInFlightRef.current.clear();
      queryAppliedRef.current.clear();
    };
  }, [activeRuntime, blockId]);

  const pumpPublish = useCallback(() => {
    if (publishingRef.current) return;
    publishingRef.current = true;
    void (async () => {
      try {
        while (mountedRef.current) {
          const target = latestPublishRef.current;
          const published = publishedRef.current;
          if (
            published &&
            published.code === target.code &&
            published.sourceHash === target.sourceHash &&
            published.preview === target.preview
          ) {
            break;
          }
          await activeRuntime.publish(blockId, target.code, target.sourceHash, {
            preview: target.preview,
          });
          publishedRef.current = target;
          if (!mountedRef.current) break;
          sync();
        }
      } catch {
        // 传输层错误已由 BlockController 转成诊断，下一次代码更新会重新尝试发布。
      } finally {
        publishingRef.current = false;
      }
    })();
  }, [activeRuntime, blockId, sync]);

  useEffect(() => {
    pumpPublish();
  }, [code, sourceHash, preview, pumpPublish]);

  useEffect(() => () => coalescerRef.current?.cancel(), []);

  const runHostQuery = useCallback(
    (request: SandboxQueryRequest) => {
      const existing = queryInFlightRef.current.get(request.key);
      if (existing && !request.force) return;
      if (existing) queryControllersRef.current.get(request.key)?.abort();

      const controller = new AbortController();
      const client = queryClient ?? hostQueryClient;
      queryControllersRef.current.set(request.key, controller);
      let task: Promise<void>;
      task = client
        .run(request, controller.signal)
        .then(async (outcome) => {
          if (!mountedRef.current || controller.signal.aborted) return;
          const serialized = JSON.stringify(outcome);
          if (queryAppliedRef.current.get(request.key) === serialized) return;
          queryAppliedRef.current.set(request.key, serialized);
          const applied = await runtimeRef.current.applyLocalShared(blockId, [
            {
              key: `__query:${request.key}`,
              value: outcome as unknown as JsonValue,
            },
          ]);
          if (applied && mountedRef.current) sync();
        })
        .catch(() => undefined)
        .finally(() => {
          if (queryInFlightRef.current.get(request.key) === task) {
            queryInFlightRef.current.delete(request.key);
          }
          if (queryControllersRef.current.get(request.key) === controller) {
            queryControllersRef.current.delete(request.key);
          }
        });
      queryInFlightRef.current.set(request.key, task);
    },
    [blockId, queryClient, sync],
  );

  const querySignature = JSON.stringify(queryState.blockId === blockId ? queryState.items : []);
  useEffect(() => {
    const current = JSON.parse(querySignature) as SandboxQueryRequest[];
    if (!final) {
      for (const controller of queryControllersRef.current.values()) controller.abort();
      queryControllersRef.current.clear();
      queryInFlightRef.current.clear();
      return;
    }
    const activeKeys = new Set(current.map((request) => request.key));
    for (const [key, controller] of queryControllersRef.current) {
      if (activeKeys.has(key)) continue;
      controller.abort();
      queryControllersRef.current.delete(key);
      queryInFlightRef.current.delete(key);
      queryAppliedRef.current.delete(key);
    }
    current.forEach(runHostQuery);
  }, [final, querySignature, runHostQuery]);

  const dispatchIntervalTick = useCallback(
    (handlerId: string) => {
      void runtimeRef.current
        .dispatch(blockId, handlerId, { tick: Date.now() }, sourceHashRef.current)
        .then(() => {
          if (mountedRef.current) sync();
        });
    },
    [blockId, sync],
  );

  const intervalSignature = JSON.stringify(
    intervalState.blockId === blockId ? intervalState.items : [],
  );
  useEffect(() => {
    if (!final) return undefined;
    const current = (JSON.parse(intervalSignature) as SandboxIntervalRequest[]).slice(0, 8);
    if (current.length === 0) return undefined;
    const timers: number[] = [];
    const clear = () => {
      timers.forEach((timer) => window.clearInterval(timer));
      timers.length = 0;
    };
    const schedule = () => {
      clear();
      if (document.hidden) return;
      current.forEach((request) => {
        if (!request.enabled) return;
        const delay = Math.min(
          86_400_000,
          Math.max(250, Number.isFinite(request.delayMs) ? Math.floor(request.delayMs) : 1000),
        );
        timers.push(
          window.setInterval(() => {
            if (!document.hidden) dispatchIntervalTick(request.id);
          }, delay),
        );
      });
    };
    schedule();
    document.addEventListener('visibilitychange', schedule);
    return () => {
      clear();
      document.removeEventListener('visibilitychange', schedule);
    };
  }, [dispatchIntervalTick, final, intervalSignature]);

  const handleEvent = (
    handlerId: string,
    event: JsonValue,
    source: 'user' | 'synthetic' = 'user',
  ) => {
    if (handlerId.endsWith(':onChange')) {
      coalescerRef.current!.push({ handlerId, event, source });
      return;
    }
    runEvent(handlerId, event, source);
  };

  const diagnosticMessages = final
    ? [...runtimeDiagnostics, ...validationDiagnostics]
        .filter((diagnostic) => diagnostic.sourceHash === sourceHash)
        .map((diagnostic) => diagnostic.message)
    : [];

  if (!view) {
    // 流式还没有可渲染节点就什么都不显示（月相在块外），不放骨架占位；
    // 只有终态确定失败才出错误卡。
    if (!final) return history ? <div aria-hidden="true" data-cute-height-reserve="true" data-cute-pending="true" style={{ height: reservedHeight }} /> : null;
    // 终态已编译但沙箱视图未就绪：留无文案标记，切换门控据此等它落定，
    // 否则门控会在视图长出来之前误揭示、尾行被顶走（探针实测）。
    if (diagnosticMessages.length === 0) {
      return <div aria-hidden="true" data-cute-height-reserve="true" data-cute-pending="true" style={{ height: reservedHeight }} />;
    }
    return (
      <div
        className="my-3 rounded-lg border border-warning-bd bg-warning-soft p-3 text-ui-sm text-warning"
        role="alert"
        data-cute-error="block"
      >
        界面暂时无法显示
      </div>
    );
  }
  const rejected = stale || (final && diagnosticMessages.length > 0);
  const phase = strictHash === sourceHash ? 'final' : 'checking';
  return (
    <div
      className={history ? "cute-ui-block cute-ui-block--history" : "cute-ui-block"}
      data-cute-version={version}
      data-cute-id={blockId}
      data-cute-phase={rejected ? 'invalid' : final ? phase : 'preview'}
    >
      <SmoothHeight enabled={!history}>
        <div className="contents" inert={rejected || (final && strictHash !== sourceHash)}>
          <ViewTree node={view} onEvent={rejected ? undefined : handleEvent} streaming={preview} incomplete={incomplete} />
        </div>
      </SmoothHeight>
    </div>
  );
}
