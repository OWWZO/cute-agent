import { useEffect, useMemo, useRef, useState } from 'react';
import { AssistantMarkdown, type AssistantMarkdownProps } from './AssistantMarkdown';
import { fnv1a, sha256Hex } from '@/lib/cuteui/hash';
import {
  splitCuteUiBlocks,
  splitStreamingCuteUiBlocks,
  type CuteUiBlockSegment,
} from '@/lib/cuteui/fence';
import { getSharedCompileScheduler } from '@/lib/cuteui/compile-client';
import { applyCuteUiRepair } from '@/lib/cuteui/repair';
import type { CompileDiagnostic } from '@/lib/cuteui/types';
import type { SandboxDiagnostic } from '@/lib/cuteui/protocol';
import { loadCuteUiStyles } from '@/lib/cuteui/loadCuteUiStyles';
import {
  loadCuteUiRepairIntents,
  repairCuteUiSource,
  saveCuteUiRepairIntents,
  type CuteUiRepairDiagnostic,
} from '@/services/cuteUiRepair';
import { CuteUiBlock } from './CuteUiBlock';
import { PersistentHeightCache, estimateCuteUiBlockHeight } from '@/lib/heightCache';
export { estimateCuteUiBlockHeight };
import { MessageRuntime } from '@/lib/cuteui/runtime/message-runtime';
import { getSharedRuntimePool } from '@/lib/cuteui/runtime/shared-pool';
import {
  MAX_CUTEUI_BLOCKS_PER_MESSAGE,
  MAX_CUTEUI_REPAIR_BUDGET_MS,
} from '@/lib/cuteui/limits';

export type CuteUiMarkdownProps = AssistantMarkdownProps & {
  onAction?: (event: unknown) => void;
  /** 修复意图的稳定身份；实时生成与历史回放都使用 runId/requestId。 */
  repairId?: string;
};

// 自动修复与诊断只进控制台供开发排查，绝不暴露给用户（王 2026-12-28）。
function logRepair(message: string) {
  console.warn(`[cuteui] ${message}`);
}

function scopedBlockId(identity: string, blockId: string): string {
  if (!identity) return blockId;
  return `m${fnv1a(identity)}-${blockId}`;
}

/**
 * 组件外缓存：轮次换父节点重挂（发新消息、虚拟列表回收）时，
 * 编译产物与 MessageRuntime 直接恢复，不闪占位、不丢表单状态。
 * runtime 引用计数归零后延迟 30 秒才 dispose，给重挂留窗口。
 */
interface CachedCompiled {
  code: string;
  sourceHash: string;
  partial: boolean;
}
const compiledCache = new Map<string, CachedCompiled>();
// 80 条上限在多界面会话间来回切换时必被挤爆（实机 #2 占位必现、
// #3 偶现正是淘汰时序差）。改条数+总字符双预算 LRU：尾屏常看的
// 块靠命中刷新新近度留存，冷块先淘汰，内存有界。
const COMPILED_CACHE_LIMIT = 240;
const COMPILED_CACHE_CHAR_BUDGET = 6_000_000;
let compiledCacheChars = 0;

export function peekCompiled(blockId: string, sourceHash: string): CachedCompiled | null {
  const key = `${blockId}\0${sourceHash}`;
  const compiled = compiledCache.get(key);
  if (!compiled) return null;
  compiledCache.delete(key);
  compiledCache.set(key, compiled);
  return compiled;
}

export function rememberCompiled(blockId: string, compiled: CachedCompiled) {
  const key = `${blockId}\0${compiled.sourceHash}`;
  const previous = compiledCache.get(key);
  if (previous) compiledCacheChars -= previous.code.length;
  compiledCache.delete(key);
  compiledCache.set(key, compiled);
  compiledCacheChars += compiled.code.length;
  while (
    compiledCache.size > COMPILED_CACHE_LIMIT ||
    compiledCacheChars > COMPILED_CACHE_CHAR_BUDGET
  ) {
    const oldest = compiledCache.keys().next().value;
    if (oldest === undefined) break;
    compiledCacheChars -= compiledCache.get(oldest)?.code.length ?? 0;
    compiledCache.delete(oldest);
  }
}

/**
 * 高度预留：历史会话进入时编译未完成先占等高空白（无骨架纹理、
 * 无文案），编译完成原位淡入，不顶版面、不改滚动锚点。
 * 真实高度按 blockId+源码哈希缓存，首次按代码行数估高。
 */
const blockHeightCache = new PersistentHeightCache('cute:block-heights:v1', 600);

function rememberBlockHeight(key: string, height: number, width?: number) {
  blockHeightCache.set(key, height, width ?? globalThis.innerWidth);
}

/**
 * 预编译首屏块：选中会话/内容到达时提前把前几个块送进编译调度，
 * 限并发 2，产物进 compiledCache，正式挂载时直接恢复。
 */
export function precompileCuteUiBlocks(
  content: string,
  sessionId?: string,
  messageId?: string,
  // 每消息上限 8 块：全预编译，切回时尾屏块不从零编译。
  limit = 8,
): void {
  if (!content.includes("cute-ui")) return;
  const identity = sessionId || messageId ? `${sessionId ?? ""}\0${messageId ?? ""}` : "";
  const blocks = splitCuteUiBlocks(content)
    .filter((segment) => segment.kind === "ui" && segment.closed)
    // 切会话锚定底部，可见的是尾部块：限额内优先尾块而非首块。
    .slice(-limit);
  const scheduler = getSharedCompileScheduler();
  let cursor = 0;
  const worker = async () => {
    while (cursor < blocks.length) {
      const segment = blocks[cursor++];
      if (segment.kind !== "ui") continue;
      const blockId = scopedBlockId(identity, segment.blockId);
      if (peekCompiled(blockId, fnv1a(segment.code))) continue;
      const outcome = await scheduler
        .request(blockId, segment.code, true)
        .catch(() => null);
      if (outcome?.code) {
        rememberCompiled(blockId, {
          code: outcome.code,
          sourceHash: outcome.sourceHash,
          partial: outcome.status === "partial",
        });
      }
    }
  };
  void Promise.all([worker(), worker()]).catch(() => undefined);
}

interface CachedRuntime {
  runtime: MessageRuntime;
  refs: number;
  disposeTimer: ReturnType<typeof setTimeout> | null;
}
const runtimeCache = new Map<string, CachedRuntime>();

function peekOrCreateRuntime(identity: string): MessageRuntime {
  let entry = runtimeCache.get(identity);
  if (!entry) {
    entry = {
      runtime: new MessageRuntime(getSharedRuntimePool()),
      refs: 0,
      disposeTimer: null,
    };
    runtimeCache.set(identity, entry);
  }
  return entry.runtime;
}

function acquireCachedRuntime(identity: string) {
  const entry = runtimeCache.get(identity);
  if (!entry) return;
  entry.refs += 1;
  if (entry.disposeTimer) {
    clearTimeout(entry.disposeTimer);
    entry.disposeTimer = null;
  }
}

function releaseCachedRuntime(identity: string) {
  const entry = runtimeCache.get(identity);
  if (!entry) return;
  entry.refs = Math.max(0, entry.refs - 1);
  if (entry.refs > 0 || entry.disposeTimer) return;
  entry.disposeTimer = setTimeout(() => {
    runtimeCache.delete(identity);
    void entry.runtime.dispose();
  }, 30_000);
}

function compileDiagnosticsForRepair(
  diagnostics: CompileDiagnostic[],
): CuteUiRepairDiagnostic[] {
  return diagnostics.map((diagnostic) => ({
    blockId: diagnostic.blockId,
    phase: 'compile',
    errorType: diagnostic.errorType,
    line: diagnostic.line,
    column: diagnostic.column,
    message: diagnostic.message,
    snippet: diagnostic.snippet,
    sourceHash: diagnostic.sourceHash,
  }));
}

function runtimeDiagnosticsForRepair(
  diagnostics: SandboxDiagnostic[],
): CuteUiRepairDiagnostic[] {
  return diagnostics.map((diagnostic) => ({
    blockId: diagnostic.blockId,
    phase: diagnostic.phase,
    errorType: diagnostic.errorType,
    message: diagnostic.message,
    sourceHash: diagnostic.sourceHash,
  }));
}

function SourceBlock({
  blockId,
  code,
  final,
  runtime,
  sessionId,
  messageId,
  repairId,
  openedAsHistory,
}: {
  blockId: string;
  code: string;
  final: boolean;
  runtime: MessageRuntime;
  sessionId?: string;
  messageId?: string;
  repairId?: string;
  openedAsHistory: boolean;
}) {
  const scheduler = getSharedCompileScheduler();
  const [compiled, setCompiled] = useState<CachedCompiled | null>(
    () => peekCompiled(blockId, fnv1a(code)),
  );
  // 挂载时编译未就绪经历过空白占位：视图填充淡入不硬蹦。
  const [startedPending] = useState(() => compiled === null);
  const [diagnostics, setDiagnostics] = useState<CompileDiagnostic[]>([]);
  const [runtimeDiagnostics, setRuntimeDiagnostics] = useState<SandboxDiagnostic[]>([]);
  const [patched, setPatched] = useState<{
    base: string;
    source: string;
    blocks?: Parameters<typeof saveCuteUiRepairIntents>[3];
    model?: Parameters<typeof saveCuteUiRepairIntents>[4];
  } | null>(null);
  const savedPatchRef = useRef<string | null>(null);
  const [validatedHash, setValidatedHash] = useState<string | null>(null);
  const [repairing, setRepairing] = useState(false);
  // 修复终局失败只记布尔：降级卡等修复定局才出现，原因只进控制台。
  const [repairFailed, setRepairFailed] = useState(false);
  const [checked, setChecked] = useState(false);
  const [finalCheckedFor, setFinalCheckedFor] = useState<string | null>(null);
  const [replayCheckedFor, setReplayCheckedFor] = useState<string | null>(null);
  const repairCountRef = useRef(0);
  const attemptedRepairsRef = useRef(new Set<string>());
  const workingCode = patched?.base === code ? patched.source : code;
  const repairIdentity = repairId || messageId;
  const workingCodeHash = fnv1a(workingCode);
  const failRepair = (message: string) => {
    logRepair(message);
    setRepairFailed(true);
  };
  const currentCompiled = compiled?.sourceHash === workingCodeHash;
  const combinedDiagnostics = useMemo(
    () => [
      ...compileDiagnosticsForRepair(diagnostics),
      ...(currentCompiled
        ? runtimeDiagnosticsForRepair(runtimeDiagnostics).filter(
            (diagnostic) => diagnostic.sourceHash === workingCodeHash,
          )
        : []),
    ],
    [currentCompiled, diagnostics, runtimeDiagnostics, workingCodeHash],
  );
  const needsReplayCheck = Boolean(
    openedAsHistory &&
      final &&
      sessionId &&
      repairIdentity &&
      finalCheckedFor === workingCode &&
      replayCheckedFor !== code &&
      combinedDiagnostics.length > 0 &&
      !combinedDiagnostics.some((diagnostic) => diagnostic.errorType === 'infrastructure'),
  );
  const compileEpoch = useRef(0);
  const previousRequest = useRef({ source: workingCode, final });

  useEffect(() => {
    void loadCuteUiStyles().catch(() => undefined);
  }, []);

  useEffect(() => () => {
    compileEpoch.current++;
    scheduler.drop(blockId);
  }, [scheduler, blockId]);

  useEffect(() => {
    void runtime.prewarm(blockId).catch(() => undefined);
  }, [runtime, blockId]);

  useEffect(() => {
    if (!final) return;
    repairCountRef.current = 0;
    attemptedRepairsRef.current.clear();
    setPatched(null);
    setRepairFailed(false);
    savedPatchRef.current = null;
    setValidatedHash(null);
    setReplayCheckedFor(null);
    setRuntimeDiagnostics([]);
    setFinalCheckedFor(null);
  }, [code, final]);

  useEffect(() => {
    if (!needsReplayCheck || !sessionId || !repairIdentity) return;
    let active = true;
    const controller = new AbortController();
    const replay = async () => {
      try {
        const programHash = await sha256Hex(code);
        const blocks = await loadCuteUiRepairIntents(
          sessionId,
          repairIdentity,
          programHash,
          controller.signal,
        );
        if (!active || blocks.length === 0) return;
        const applied = applyCuteUiRepair(code, blocks);
        if (applied.failures.length === 0 && applied.source !== code) {
          setPatched({ base: code, source: applied.source, blocks });
          savedPatchRef.current = applied.source;
        }
      } finally {
        if (active) setReplayCheckedFor(code);
      }
    };
    void replay().catch(() => undefined);
    return () => {
      active = false;
      controller.abort();
    };
  }, [needsReplayCheck, code, sessionId, repairIdentity]);

  useEffect(() => {
    const previous = previousRequest.current;
    if (final || previous.final || !workingCode.startsWith(previous.source)) {
      compileEpoch.current++;
    }
    previousRequest.current = { source: workingCode, final };
    const epoch = compileEpoch.current;
    void scheduler.request(blockId, workingCode, final).then((outcome) => {
      if (epoch !== compileEpoch.current) return;
      if (final) {
        setChecked(true);
        setDiagnostics(outcome.diagnostics);
        setFinalCheckedFor(workingCode);
        setRuntimeDiagnostics([]);
      }
      if (outcome.code) {
        const next = { code: outcome.code, sourceHash: outcome.sourceHash, partial: outcome.status === 'partial' };
        rememberCompiled(blockId, next);
        setCompiled(next);
        setRuntimeDiagnostics([]);
      }
    });
  }, [blockId, workingCode, final, scheduler]);

  useEffect(() => {
    if (!final || finalCheckedFor !== workingCode || repairFailed) return;
    const combined = combinedDiagnostics;
    if (combined.length === 0) return;
    if (combined.some((diagnostic) => diagnostic.errorType === 'infrastructure')) {
      failRepair('界面编译服务不可用，自动修复不处理这类问题');
      return;
    }
    if (needsReplayCheck) return;
    if (repairCountRef.current >= 2) {
      failRepair('自动修复已尝试 2 次仍未成功，修复预算已耗尽');
      return;
    }
    const repairKey = `${fnv1a(workingCode)}:${combined
      .map((diagnostic) => `${diagnostic.phase}:${diagnostic.errorType}:${diagnostic.message}`)
      .join('|')}`;
    const attemptedRepairs = attemptedRepairsRef.current;
    if (attemptedRepairs.has(repairKey)) return;
    attemptedRepairs.add(repairKey);

    const controller = new AbortController();
    let budgetExceeded = false;
    const budgetTimer = window.setTimeout(() => {
      budgetExceeded = true;
      controller.abort('repair budget exceeded');
    }, MAX_CUTEUI_REPAIR_BUDGET_MS);
    setRepairing(true);
    let active = true;
    const run = async () => {
      let feedback: string | undefined;
      while (repairCountRef.current < 2 && !controller.signal.aborted) {
        repairCountRef.current += 1;
        const response = await repairCuteUiSource(workingCode, combined, {
          feedback,
          signal: controller.signal,
        });
        if (controller.signal.aborted) {
          if (budgetExceeded) {
            failRepair(
              `自动修复超过 ${Math.round(MAX_CUTEUI_REPAIR_BUDGET_MS / 1000)} 秒预算，已停止修复`,
            );
          }
          return;
        }
        if (response.status === 'disabled') {
          failRepair('自动修复未启用（后端 cuteui repair 开关关闭），界面未能自动修复');
          return;
        }
        if (response.status === 'error') {
          failRepair(
            `自动修复请求失败${response.message ? `：${response.message}` : ''}`,
          );
          return;
        }
        if (response.status !== 'intent_ok' || response.blocks.length === 0) {
          feedback = response.message ?? '没有返回可用的 SEARCH/REPLACE 块';
          continue;
        }
        const applied = applyCuteUiRepair(workingCode, response.blocks);
        if (applied.failures.length === 0 && applied.source !== workingCode) {
          setDiagnostics([]);
          setRuntimeDiagnostics([]);
                const previousBlocks = patched?.base === code ? patched.blocks ?? [] : [];
          setPatched({
            base: code,
            source: applied.source,
            blocks: [...previousBlocks, ...response.blocks],
            model: response.model,
          });
          setRepairing(false);
          return;
        }
        feedback = applied.failures.length > 0
          ? `补丁校验失败: ${applied.failures.map((failure) => `#${failure.index} ${failure.reason}`).join(', ')}`
          : '补丁没有改变源码';
      }
      if (!controller.signal.aborted) {
        failRepair(
          `自动修复已尝试 ${repairCountRef.current} 次仍未成功，修复预算已耗尽${feedback ? `（${feedback}）` : ''}`,
        );
      }
    };
    void run()
      .catch(() => {
        if (budgetExceeded) {
          failRepair(
            `自动修复超过 ${Math.round(MAX_CUTEUI_REPAIR_BUDGET_MS / 1000)} 秒预算，已停止修复`,
          );
        }
      })
      .finally(() => {
        window.clearTimeout(budgetTimer);
        if (active) setRepairing(false);
      });
    return () => {
      active = false;
      window.clearTimeout(budgetTimer);
      controller.abort();
      // 本次尝试被依赖变化掐断时释放 key，让新一轮 effect 能重新发起修复，
      // 而不是把「已尝试」标记留下来把修复永久吞掉。
      attemptedRepairs.delete(repairKey);
      setRepairing(false);
    };
  }, [
    code,
    combinedDiagnostics,
    final,
    finalCheckedFor,
    needsReplayCheck,
    patched,
    repairFailed,
    workingCode,
  ]);

  useEffect(() => {
    if (!sessionId || !repairIdentity || !final || patched?.base !== code || !patched.blocks ||
        finalCheckedFor !== workingCode || validatedHash !== fnv1a(workingCode) ||
        savedPatchRef.current === workingCode) return;
    savedPatchRef.current = workingCode;
    const blocks = patched.blocks;
    void sha256Hex(code)
      .then((programHash) => saveCuteUiRepairIntents(
        sessionId, repairIdentity, programHash, blocks, patched.model,
      ))
      .catch(() => undefined);
  }, [sessionId, repairIdentity, final, patched, code, finalCheckedFor, workingCode, validatedHash]);

  const finalCompileFailed =
    final &&
    finalCheckedFor === workingCode &&
    compiled !== null &&
    compiled.sourceHash !== fnv1a(workingCode) &&
    diagnostics.length > 0 &&
    !repairing;

  const heightKey = `${blockId}\0${workingCodeHash}`;
  const reservedHeight =
    blockHeightCache.get(heightKey, document.querySelector('[data-stick-to-bottom]')?.clientWidth ?? globalThis.innerWidth) ?? estimateCuteUiBlockHeight(workingCode);
  if (compiled && !finalCompileFailed) {
    return (
      <div
        data-cute-pending={validatedHash !== workingCodeHash ? "true" : undefined}
        ref={(element) => {
          // 占位未就绪高度是估算/塌陷值，写回会污染真实高缓存。
          if (element && !element.querySelector('[data-cute-pending]')) {
            rememberBlockHeight(heightKey, element.offsetHeight, element.offsetWidth);
          }
        }}
      >
        <CuteUiBlock
          blockId={blockId}
          code={compiled.code}
          sourceHash={compiled.sourceHash}
          incomplete={compiled.partial && !final}
          stale={final && finalCheckedFor === workingCode && diagnostics.length > 0}
          final={
            final &&
            finalCheckedFor === workingCode &&
            compiled.sourceHash === fnv1a(workingCode)
          }
          runtime={runtime}
          sessionId={sessionId}
          messageId={messageId}
          history={openedAsHistory && final}
          reservedHeight={reservedHeight}
          fillFade={startedPending && openedAsHistory && final}
          onDiagnostics={setRuntimeDiagnostics}
          onValidated={setValidatedHash}
        />
      </div>
    );
  }

  // 历史/终态编译期间等高空白预留：无骨架、无文案，
  // 编译完成在原位淡入（.cute-ui-block 入场动画），版面不动。
  const heightPlaceholder = final ? (
    <div
      aria-hidden="true"
      data-cute-height-reserve="true" data-cute-pending="true"
      style={{ height: reservedHeight }}
    />
  ) : null;

  // 流式还没编译出可渲染产物就什么都不显示，不放骨架占位；
  // 历史/终态则等高空白预留，避免编译完成时顶版面。
  if (!final) return openedAsHistory ? <div aria-hidden="true" data-cute-height-reserve="true" data-cute-pending="true" style={{ height: reservedHeight }} /> : null;

  if (!checked) return heightPlaceholder;

  if (diagnostics.length === 0) {
    // 已定版却没有编译产物也没有诊断（空围栏、调度被丢弃等）是确定失败，
    // 不能什么都不显示把失败吞掉。
    if (final && !repairing) {
      return (
        <div
          className="my-3 rounded-lg border border-warning-bd bg-warning-soft p-3"
          role="alert"
          data-cute-error="empty"
        >
          <div className="text-ui-sm text-warning">
            界面暂时无法显示
          </div>
        </div>
      );
    }
    // 修复中只留等高空白，界面长出来或终态降级卡出现为止。
    return heightPlaceholder;
  }

  if (repairing || !repairFailed) return heightPlaceholder;
  return (
    <div
      className="my-3 rounded-lg border border-warning-bd bg-warning-soft p-3"
      role="alert"
      data-cute-error="message"
    >
      <div className="text-ui-sm text-warning">界面暂时无法显示</div>
    </div>
  );
}

/**
 * assistant 正文的 JS 界面入口：`cute-ui` 围栏走 JS 编译/沙箱链路，
 * 其余正文继续交给现有 Markdown/OpenUI 渲染器，历史 OpenUI 消息不受影响。
 */
export function CuteUiMarkdown({
  content,
  streaming = false,
  artifactFiles,
  className,
  sessionId,
  messageId,
  repairId,
}: CuteUiMarkdownProps) {
  const segments = useMemo(
    () =>
      streaming
        ? splitStreamingCuteUiBlocks(content)
        : splitCuteUiBlocks(content),
    [content, streaming],
  );
  const messageIdentity =
    sessionId || messageId ? `${sessionId ?? ''}\0${messageId ?? ''}` : '';
  const [openedAsHistory, setOpenedAsHistory] = useState(!streaming);
  useEffect(() => {
    // 刷新恢复时可能先以非流式挂载、随后快照/SSE 才确认轮次在跑；
    // 一旦确认流式，就不能再把这轮当历史回放处理。
    if (streaming) setOpenedAsHistory(false);
  }, [streaming]);
  const runtimeRef = useRef<{ identity: string; runtime: MessageRuntime } | null>(null);
  if (!runtimeRef.current || runtimeRef.current.identity !== messageIdentity) {
    runtimeRef.current = {
      identity: messageIdentity,
      runtime: messageIdentity
        ? peekOrCreateRuntime(messageIdentity)
        : new MessageRuntime(getSharedRuntimePool()),
    };
  }
  const runtime = runtimeRef.current.runtime;
  useEffect(() => {
    if (!messageIdentity) {
      return () => {
        void runtime.dispose();
      };
    }
    acquireCachedRuntime(messageIdentity);
    return () => releaseCachedRuntime(messageIdentity);
  }, [messageIdentity, runtime]);
  // 内容到达即预编译首屏块（限并发 2）：块在视口外/虚拟行未挂载
  // 时也提前就绪，滚到或切回时直接恢复，不从零渲染。
  useEffect(() => {
    if (!streaming) {
      precompileCuteUiBlocks(content, sessionId, messageId);
    }
  }, [content, streaming, sessionId, messageId]);
  const totalUiBlocks = segments.filter((segment) => segment.kind === 'ui').length;
  let uiSeen = 0;

  return (
    <>
      {segments.map((segment, index) => {
        const last = index === segments.length - 1;
        if (segment.kind === 'text') {
          return (
            <AssistantMarkdown
              key={`text-${messageIdentity}-${index}`}
              content={segment.text}
              streaming={streaming && last}
              artifactFiles={artifactFiles}
              className={className}
              sessionId={sessionId}
              messageId={messageId}
            />
          );
        }
        uiSeen += 1;
        if (uiSeen > MAX_CUTEUI_BLOCKS_PER_MESSAGE) {
          if (uiSeen === MAX_CUTEUI_BLOCKS_PER_MESSAGE + 1) {
            return (
              <div
                key={`ui-limit-${messageIdentity}`}
                className="my-3 rounded-lg border border-warning-bd bg-warning-soft p-3 text-ui-sm text-warning"
                role="alert"
                data-cute-error="limit"
              >
                本条消息最多显示 {MAX_CUTEUI_BLOCKS_PER_MESSAGE} 个智能界面块，已省略其余{' '}
                {totalUiBlocks - MAX_CUTEUI_BLOCKS_PER_MESSAGE} 个。
              </div>
            );
          }
          return null;
        }
        return (
          <CuteUiBlockSegment
            key={`ui-${messageIdentity}-${index}`}
            block={segment}
            final={!streaming || segment.closed}
            runtime={runtime}
            messageIdentity={messageIdentity}
            sessionId={sessionId}
            messageId={messageId}
            repairId={repairId}
            openedAsHistory={openedAsHistory}
          />
        );
      })}
    </>
  );
}

function CuteUiBlockSegment({
  block,
  final,
  runtime,
  messageIdentity,
  sessionId,
  messageId,
  repairId,
  openedAsHistory,
}: {
  block: CuteUiBlockSegment;
  final: boolean;
  runtime: MessageRuntime;
  messageIdentity: string;
  sessionId?: string;
  messageId?: string;
  repairId?: string;
  openedAsHistory: boolean;
}) {
  if (final && !block.closed) {
    // 轮次已终态但围栏未闭合：run 真中断。明确中断卡，原始代码折叠，
    // 不裸奔、也不当定版代码去编译摊诊断。
    return (
      <div
        className="my-3 rounded-lg border border-warning-bd bg-warning-soft p-3"
        role="alert"
        data-cute-interrupted
      >
        <div className="text-ui-sm text-warning">
          界面生成中断，未能完整显示
        </div>
        <details className="mt-2 text-xs text-chat-text-soft">
          <summary className="cursor-pointer select-none">查看原始代码</summary>
          <pre className="mt-2 overflow-auto whitespace-pre-wrap break-words font-mono leading-relaxed">
            {block.code}
          </pre>
        </details>
      </div>
    );
  }
  return (
    <SourceBlock
      blockId={scopedBlockId(messageIdentity, block.blockId)}
      code={block.code}
      final={final}
      runtime={runtime}
      sessionId={sessionId}
      messageId={messageId}
      repairId={repairId}
      openedAsHistory={openedAsHistory}
    />
  );
}

export default CuteUiMarkdown;
