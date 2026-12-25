import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { dispatchCuteUiActions } from '@/lib/cuteui/bridge';
import type { JsonValue, SandboxDiagnostic, ViewNode } from '@/lib/cuteui/protocol';
import { BlockController, BlockRuntimePool } from '@/lib/cuteui/runtime/block-runtime';
import { createFrameCoalescer } from '@/lib/cuteui/runtime/frame-coalesce';
import { MessageRuntime } from '@/lib/cuteui/runtime/message-runtime';
import { getSharedRuntimePool } from '@/lib/cuteui/runtime/shared-pool';
import { ViewTree, collectViewDiagnostics } from './ViewTree';

export interface CuteUiBlockProps {
  blockId: string;
  /** 编译产物（JSX 已转成 h(...) 调用） */
  code: string;
  sourceHash: string;
  final: boolean;
  pool?: BlockRuntimePool;
  runtime?: MessageRuntime;
  sessionId?: string;
  messageId?: string;
  onDiagnostics?: (diagnostics: SandboxDiagnostic[]) => void;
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
  pool,
  runtime,
  sessionId,
  messageId,
  onDiagnostics,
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

  const [view, setView] = useState<ViewNode | null>(null);
  const [version, setVersion] = useState(0);
  const [runtimeDiagnostics, setRuntimeDiagnostics] = useState<SandboxDiagnostic[]>([]);
  const [actionDiagnostics, setActionDiagnostics] = useState<string[]>([]);
  const coalescerRef = useRef<ReturnType<
    typeof createFrameCoalescer<{
      handlerId: string;
      event: JsonValue;
      source?: 'user' | 'synthetic';
    }>
  > | null>(null);

  const sync = useCallback(() => {
    const controller: BlockController = runtimeRef.current.controller(blockId);
    setView(controller.view);
    setVersion(controller.version);
    setRuntimeDiagnostics(controller.diagnostics);
  }, [blockId]);

  const validationDiagnostics = useMemo<SandboxDiagnostic[]>(() => {
    if (!view) return [];
    return collectViewDiagnostics(view).map((item) => ({
      blockId,
      phase: 'validate' as const,
      errorType: item.errorType,
      message: item.message,
      sourceHash: sourceHashRef.current,
    }));
  }, [view, blockId]);

  useEffect(() => {
    onDiagnosticsRef.current?.([...runtimeDiagnostics, ...validationDiagnostics]);
  }, [runtimeDiagnostics, validationDiagnostics]);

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
        if (rejected.length > 0) setActionDiagnostics(rejected);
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
    let cancelled = false;
    void activeRuntime.publish(blockId, code, sourceHash).then(() => {
      if (!cancelled) sync();
    });
    return () => {
      cancelled = true;
    };
  }, [activeRuntime, blockId, code, sourceHash, sync]);

  useEffect(() => () => coalescerRef.current?.cancel(), []);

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

  const diagnosticMessages = [...runtimeDiagnostics, ...validationDiagnostics].map(
    (diagnostic) => diagnostic.message,
  );

  if (!view) {
    if (diagnosticMessages.length === 0 || !final) return null;
    return (
      <div
        className="my-3 rounded-lg border border-warning-bd bg-warning-soft p-3 text-ui-sm text-warning"
        role="alert"
        data-cute-error="block"
      >
        界面暂时无法显示：{diagnosticMessages[0]}
      </div>
    );
  }
  return (
    <div className="cute-ui-block" data-cute-version={version}>
      <ViewTree node={view} onEvent={handleEvent} />
      {[...diagnosticMessages, ...actionDiagnostics].length > 0 ? (
        <details className="mt-2 px-1 text-xs text-chat-text-soft">
          <summary className="cursor-pointer select-none">界面诊断</summary>
          <div className="mt-1 whitespace-pre-wrap">
            {[...diagnosticMessages, ...actionDiagnostics].join('\n')}
          </div>
        </details>
      ) : null}
    </div>
  );
}
