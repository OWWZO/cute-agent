import { useEffect, useMemo, useRef, useState } from 'react';
import { OpenUiMarkdown, type OpenUiMarkdownProps } from '@/components/openui/OpenUiMarkdown';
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
import { loadOpenUiStyles } from '@/lib/openui/loadOpenUiStyles';
import { loadCuteUiStyles } from '@/lib/cuteui/loadCuteUiStyles';
import {
  loadCuteUiRepairIntents,
  repairCuteUiSource,
  saveCuteUiRepairIntents,
  type CuteUiRepairDiagnostic,
} from '@/services/cuteUiRepair';
import { CuteUiBlock } from './CuteUiBlock';
import { MessageRuntime } from '@/lib/cuteui/runtime/message-runtime';
import { getSharedRuntimePool } from '@/lib/cuteui/runtime/shared-pool';
import {
  MAX_CUTEUI_BLOCKS_PER_MESSAGE,
  MAX_CUTEUI_REPAIR_BUDGET_MS,
} from '@/lib/cuteui/limits';

export type CuteUiMarkdownProps = OpenUiMarkdownProps;

function scopedBlockId(identity: string, blockId: string): string {
  if (!identity) return blockId;
  return `m${fnv1a(identity)}-${blockId}`;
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
}: {
  blockId: string;
  code: string;
  final: boolean;
  runtime: MessageRuntime;
  sessionId?: string;
  messageId?: string;
}) {
  const scheduler = getSharedCompileScheduler();
  const [compiled, setCompiled] = useState<{ code: string; sourceHash: string } | null>(null);
  const [diagnostics, setDiagnostics] = useState<CompileDiagnostic[]>([]);
  const [runtimeDiagnostics, setRuntimeDiagnostics] = useState<SandboxDiagnostic[]>([]);
  const [patched, setPatched] = useState<{ base: string; source: string } | null>(null);
  const [repairing, setRepairing] = useState(false);
  const [checked, setChecked] = useState(false);
  const [replayCheckedFor, setReplayCheckedFor] = useState<string | null>(null);
  const repairCountRef = useRef(0);
  const attemptedRepairsRef = useRef(new Set<string>());
  const workingCode = patched?.base === code ? patched.source : code;

  useEffect(() => {
    void loadOpenUiStyles().catch(() => undefined);
    void loadCuteUiStyles().catch(() => undefined);
  }, []);

  useEffect(() => () => scheduler.drop(blockId), [scheduler, blockId]);

  useEffect(() => {
    repairCountRef.current = 0;
    attemptedRepairsRef.current.clear();
    setPatched(null);
    setReplayCheckedFor(null);
    setRuntimeDiagnostics([]);
  }, [code]);

  useEffect(() => {
    if (!final || !sessionId || !messageId) return;
    let active = true;
    const controller = new AbortController();
    const replay = async () => {
      try {
        const programHash = await sha256Hex(code);
        const blocks = await loadCuteUiRepairIntents(
          sessionId,
          messageId,
          programHash,
          controller.signal,
        );
        if (!active || blocks.length === 0) return;
        const applied = applyCuteUiRepair(code, blocks);
        if (applied.failures.length === 0 && applied.source !== code) {
          setPatched({ base: code, source: applied.source });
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
  }, [code, final, sessionId, messageId]);

  useEffect(() => {
    if (final && sessionId && messageId && replayCheckedFor !== code) return;
    let active = true;
    void scheduler.request(blockId, workingCode, final).then((outcome) => {
      if (!active) return;
      setChecked(true);
      setDiagnostics(outcome.diagnostics);
      if (outcome.code) {
        setCompiled({ code: outcome.code, sourceHash: outcome.sourceHash });
        setRuntimeDiagnostics([]);
      }
    });
    return () => {
      active = false;
    };
  }, [blockId, workingCode, final, scheduler, code, replayCheckedFor, sessionId, messageId]);

  useEffect(() => {
    if (!final || repairCountRef.current >= 2) return;
    if (
      diagnostics.some(
        (diagnostic) =>
          diagnostic.errorType === 'limit' ||
          diagnostic.errorType === 'infrastructure',
      )
    ) {
      return;
    }
    const combined = [
      ...compileDiagnosticsForRepair(diagnostics),
      ...runtimeDiagnosticsForRepair(runtimeDiagnostics),
    ];
    if (combined.length === 0) return;
    const repairKey = `${fnv1a(workingCode)}:${combined
      .map((diagnostic) => `${diagnostic.phase}:${diagnostic.errorType}:${diagnostic.message}`)
      .join('|')}`;
    if (attemptedRepairsRef.current.has(repairKey)) return;
    attemptedRepairsRef.current.add(repairKey);

    const controller = new AbortController();
    const budgetTimer = window.setTimeout(
      () => controller.abort('repair budget exceeded'),
      MAX_CUTEUI_REPAIR_BUDGET_MS,
    );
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
        if (controller.signal.aborted) return;
        if (response.status === 'disabled' || response.status === 'error') return;
        if (response.status !== 'intent_ok' || response.blocks.length === 0) {
          feedback = response.message ?? '没有返回可用的 SEARCH/REPLACE 块';
          continue;
        }
        const applied = applyCuteUiRepair(workingCode, response.blocks);
        if (applied.failures.length === 0 && applied.source !== workingCode) {
          setDiagnostics([]);
          setRuntimeDiagnostics([]);
          setPatched({ base: code, source: applied.source });
          if (sessionId && messageId) {
            void sha256Hex(code)
              .then((programHash) =>
                saveCuteUiRepairIntents(
                  sessionId,
                  messageId,
                  programHash,
                  response.blocks,
                  response.model,
                ),
              )
              .catch(() => undefined);
          }
          setRepairing(false);
          return;
        }
        feedback = applied.failures.length > 0
          ? `补丁校验失败: ${applied.failures.map((failure) => `#${failure.index} ${failure.reason}`).join(', ')}`
          : '补丁没有改变源码';
      }
    };
    void run()
      .catch(() => undefined)
      .finally(() => {
        window.clearTimeout(budgetTimer);
        if (active) setRepairing(false);
      });
    return () => {
      active = false;
      window.clearTimeout(budgetTimer);
      controller.abort();
      setRepairing(false);
    };
  }, [code, diagnostics, final, runtimeDiagnostics, workingCode, sessionId, messageId]);

  if (compiled) {
    return (
      <>
        <CuteUiBlock
          blockId={blockId}
          code={compiled.code}
          sourceHash={compiled.sourceHash}
          runtime={runtime}
          sessionId={sessionId}
          messageId={messageId}
          onDiagnostics={setRuntimeDiagnostics}
        />
        {diagnostics.length > 0 ? (
          <details className="mt-1 px-1 text-xs text-chat-text-soft">
            <summary className="cursor-pointer select-none">编译诊断</summary>
            <div className="mt-1 whitespace-pre-wrap">
              {diagnostics.map((diagnostic) => diagnostic.message).join('\n')}
            </div>
          </details>
        ) : null}
      </>
    );
  }

  if (!checked) return null;

  if (diagnostics.length === 0) {
    return (
      <div className="my-3 text-xs text-chat-text-soft" aria-live="polite">
        {repairing ? '界面有问题，正在自动修复…' : '正在准备界面…'}
      </div>
    );
  }

  return (
    <div
      className="my-3 rounded-lg border border-warning-bd bg-warning-soft p-3"
      role="alert"
      data-cute-error="message"
    >
      <div className="text-ui-sm text-warning">
        {repairing ? '界面有问题，正在自动修复…' : '界面暂时无法显示'}
      </div>
      <details className="mt-2 text-xs text-chat-text-soft">
        <summary className="cursor-pointer select-none">查看诊断与原始代码</summary>
        <div className="mt-2 whitespace-pre-wrap">{diagnostics[0].message}</div>
        <pre className="mt-2 overflow-auto whitespace-pre-wrap break-words font-mono leading-relaxed">
          {code}
        </pre>
      </details>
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
  onAction,
  sessionId,
  messageId,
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
  const runtimeRef = useRef<{ identity: string; runtime: MessageRuntime } | null>(null);
  if (!runtimeRef.current || runtimeRef.current.identity !== messageIdentity) {
    runtimeRef.current = {
      identity: messageIdentity,
      runtime: new MessageRuntime(getSharedRuntimePool()),
    };
  }
  const runtime = runtimeRef.current.runtime;
  useEffect(() => () => {
    void runtime.dispose();
  }, [runtime]);
  const totalUiBlocks = segments.filter((segment) => segment.kind === 'ui').length;
  let uiSeen = 0;

  return (
    <>
      {segments.map((segment, index) => {
        const last = index === segments.length - 1;
        if (segment.kind === 'text') {
          return (
            <OpenUiMarkdown
              key={`text-${messageIdentity}-${index}`}
              content={segment.text}
              streaming={streaming && last}
              artifactFiles={artifactFiles}
              className={className}
              onAction={onAction}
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
}: {
  block: CuteUiBlockSegment;
  final: boolean;
  runtime: MessageRuntime;
  messageIdentity: string;
  sessionId?: string;
  messageId?: string;
}) {
  return (
    <SourceBlock
      blockId={scopedBlockId(messageIdentity, block.blockId)}
      code={block.code}
      final={final}
      runtime={runtime}
      sessionId={sessionId}
      messageId={messageId}
    />
  );
}

export default CuteUiMarkdown;
