import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { ActionEvent, OpenUIError, ParseResult } from '@openuidev/react-lang';

import MarkdownRenderer from '@/components/ActionPanel/MarkdownRenderer';
import { useStreamingText } from '@/hooks/useStreamingText';
import {
  normalizeOpenUiProgram,
  normalizeOpenUiUnicodeSyntax,
} from '@/lib/openui/normalize';
import { applyIntents, type ReplaceBlock } from '@/lib/openui/repairIntent';
import { splitOpenUiSegments } from '@/lib/openui/segments';
import {
  computeProgramHash,
  fetchOpenUiRepairIntents,
  repairOpenUiProgram,
  repairOpenUiProgramWithIntent,
  saveOpenUiRepairIntents,
} from '@/services/openUiRepair';
import { dispatchOpenUiAction } from './openUiActionBridge';
import {
  resolveOpenUiDisplay,
  selectRepairForSource,
  type SourceRepair
} from './openUiDisplay';
import { OpenUiRender } from './OpenUiRender';
import {
  createProgramDiagnoser,
  diagnoseProgram,
  ensureLegacySpecLoaded,
  isRenderableProgram,
  isLegacySpecLoaded,
  resolveOpenUiLibrary,
  type OpenUiProgramDiagnoser,
} from './openUiValidation';

export interface OpenUiMarkdownProps {
  content: string;
  streaming?: boolean;
  artifactFiles?: CHAT.TFile[];
  className?: string;
  onAction?: (event: ActionEvent) => void;
  /** 意图落库/重放用；缺省则跳过持久化，修复只在内存生效 */
  sessionId?: string;
  /** 用 requestId 充当消息身份（ChatItem 上没有独立 messageId） */
  messageId?: string;
}

/**
 * assistant 正文渲染：按 `]]>openui:` marker 分段，markdown 段交给原来的渲染器，
 * 程序段交给 OpenUI Renderer。
 *
 * 程序段在流结束（closed）后校验一次，失败后按 plans/038 v4 分层处置：
 * 本地纠偏（normalize）→ 意图修复（SEARCH/REPLACE 块，重试 ≤2 次）→ 整段 Autofix
 * （intent 未启用时的回退）。修复期间保留最后一帧已渲染界面，不切回 DSL 原文。
 */
export function OpenUiMarkdown({
  content,
  streaming = false,
  artifactFiles,
  className,
  onAction,
  sessionId,
  messageId,
}: OpenUiMarkdownProps) {
  const segments = useMemo(() => splitOpenUiSegments(content), [content]);
  const segmentIdentity = `${sessionId ?? ''}\0${messageId ?? ''}`;

  return (
    <>
      {segments.map((segment, index) => {
        if (segment.type === 'markdown') {
          const segmentStreaming =
            streaming && index === segments.length - 1;
          return (
            <StreamingMarkdownSegment
              key={`md-${segmentIdentity}-${index}`}
              text={segment.text}
              streaming={segmentStreaming}
              artifactFiles={artifactFiles}
              className={className}
              sessionId={sessionId}
            />
          );
        }
        const segmentStreaming = streaming && !segment.closed;
        return (
          <OpenUiSegment
            key={`ui-${segmentIdentity}-${index}`}
            text={segment.text}
            streaming={segmentStreaming}
            onAction={onAction ?? dispatchOpenUiAction}
            sessionId={sessionId}
            messageId={messageId}
            segmentIndex={index}
          />
        );
      })}
    </>
  );
}

/**
 * 终答/正文的 markdown 段走逐字追赶 + 内联光标，避免 SSE 突发整段蹦字。
 * 只套最后一段 markdown（正在增长的那段）；OpenUI 程序段不套，
 * 截断的 DSL 逐字揭示只会让界面反复重排。积压超阈值 hook 内部直接对齐。
 */
function StreamingMarkdownSegment({
  text,
  streaming,
  artifactFiles,
  className,
  sessionId,
}: {
  text: string;
  streaming: boolean;
  artifactFiles?: CHAT.TFile[];
  className?: string;
  sessionId?: string;
}) {
  const displayed = useStreamingText(text, streaming);
  const catchingUp = displayed.length < text.length;
  return (
    <MarkdownRenderer
      markDownContent={displayed}
      isStreaming={streaming || catchingUp}
      streamingCursor={streaming || catchingUp}
      artifactFiles={artifactFiles}
      className={className}
      sessionId={sessionId}
    />
  );
}

/**
 * 修好的程序按原文缓存：滚动、切会话、重挂载都不该再打一次修复（那是按次计费的）。
 * 只留最近 50 条，避免长会话里无限涨。
 */
const repairedCache = new Map<string, string>();
const REPAIRED_CACHE_LIMIT = 50;
const safeProgramCache = new Map<string, string>();
const SAFE_PROGRAM_CACHE_LIMIT = 50;

function rememberRepair(source: string, repaired: string) {
  if (repairedCache.size >= REPAIRED_CACHE_LIMIT) {
    const oldest = repairedCache.keys().next().value;
    if (oldest !== undefined) repairedCache.delete(oldest);
  }
  repairedCache.set(source, repaired);
}

function rememberSafeProgram(identity: string, program: string) {
  if (!identity || !program.trim()) {
    return;
  }
  if (safeProgramCache.size >= SAFE_PROGRAM_CACHE_LIMIT) {
    const oldest = safeProgramCache.keys().next().value;
    if (oldest !== undefined) safeProgramCache.delete(oldest);
  }
  safeProgramCache.delete(identity);
  safeProgramCache.set(identity, program);
}

/**
 * 安全帧按「会话 + 段落 + 程序前 512 字符」缓存，而不是按行 id：
 * 服务端在收尾时会用终答行替换流式行，行 id 变了、组件会重挂载，
 * 只按 messageId 缓存会让刚画好的界面在最后一帧变成占位。
 */
function safeProgramKey(
  sessionId: string | undefined,
  segmentIndex: number,
  program: string
) {
  return `${sessionId ?? ''}\0${segmentIndex}\0${program.slice(0, 512)}`;
}

/**
 * 表单状态按「会话 + 消息 + 段落」持久化：刷新或重开会话后 Renderer 用它回填输入框、
 * 勾选和滑块，而不是让模型重新猜一遍用户填了什么。
 */
const STATE_KEY_PREFIX = 'openui:state:';
/** 单个界面的状态上限；超过就放弃持久化，别把 localStorage 撑爆。 */
const STATE_BYTES_LIMIT = 16 * 1024;

function readFormState(key: string | null): Record<string, unknown> | undefined {
  if (!key) return undefined;
  try {
    const raw = window.localStorage.getItem(key);
    if (!raw || raw.length > STATE_BYTES_LIMIT) return undefined;
    const parsed = JSON.parse(raw);
    return parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : undefined;
  } catch {
    return undefined;
  }
}

function writeFormState(key: string | null, state: Record<string, unknown>) {
  if (!key) return;
  try {
    const serialized = JSON.stringify(state);
    if (serialized.length > STATE_BYTES_LIMIT) return;
    window.localStorage.setItem(key, serialized);
  } catch {
    // 隐私模式 / 配额满：回填只是体验优化，失败不影响当前渲染。
  }
}

type RepairState = 'idle' | 'running' | 'failed';

/** 意图修复的最大模型调用次数：首次 + 重试（plans/038 §1.1）。 */
const INTENT_MAX_ATTEMPTS = 3;
/** 修复链路的整体预算：超过就停止等待，给出原文入口，不能永久停在“准备中”。 */
const REPAIR_BUDGET_MS = 45_000;

function OpenUiSegment({
  text,
  streaming,
  onAction,
  sessionId,
  messageId,
  segmentIndex,
}: {
  text: string;
  streaming: boolean;
  onAction?: (event: ActionEvent) => void;
  sessionId?: string;
  messageId?: string;
  segmentIndex: number;
}) {
  const [repairResult, setRepairResult] = useState<SourceRepair | null>(() => {
    const cached = repairedCache.get(text);
    return cached ? { source: text, program: cached } : null;
  });
  const [state, setState] = useState<RepairState>('idle');
  const [legacyReady, setLegacyReady] = useState(() => isLegacySpecLoaded());
  const attemptedRef = useRef(false);
  /** 上一帧渲染时的程序文本；文本变长说明还在流式到达（即使上层 streaming 标记没跟上）。 */
  const arrivedTextRef = useRef(text);
  useEffect(() => {
    arrivedTextRef.current = text;
  }, [text]);
  // 每个段落一个增量解析器：流式追加时只解析新增部分，纠偏换了文本会自动退回全量。
  const diagnoserRef = useRef<OpenUiProgramDiagnoser>(createProgramDiagnoser());
  const isRenderable = useCallback(
    (value: string) => diagnoserRef.current.diagnose(value).renderable,
    []
  );
  const lastRenderedProgramRef = useRef<string | null>(null);
  const renderedProgramRef = useRef('');
  const previousTextRef = useRef(text);
  const identityRef = useRef(
    sessionId || messageId ? `${sessionId ?? ''}\0${messageId ?? ''}` : ''
  );
  const safeKey = safeProgramKey(sessionId, segmentIndex, text);
  const safeKeyRef = useRef(safeKey);
  safeKeyRef.current = safeKey;

  // 同一组件被下一条消息复用时清掉旧消息的冻结帧；流式追加则保留。
  const identity =
    sessionId || messageId ? `${sessionId ?? ''}\0${messageId ?? ''}` : '';
  if (identityRef.current !== identity) {
    identityRef.current = identity;
    lastRenderedProgramRef.current = null;
  }
  if (text !== previousTextRef.current) {
    if (!text.startsWith(previousTextRef.current)) {
      lastRenderedProgramRef.current = null;
    }
    previousTextRef.current = text;
  }

  // 程序文本变了（同一段落在流式中不断增长）就把修复状态归零，避免把上一次的结果套到新程序上。
  useEffect(() => {
    setState('idle');
    attemptedRef.current = false;
  }, [text]);

  // 模型常把 action 写成 `@//set/(` 这类路径形态，parser 会在那一行直接中断，
  // 整段被判 incomplete。这是纯形态错误，字符串替换就能掰正，不必花钱打后端。
  // 只有「原文不可渲染 + 纠偏后可渲染」才采用，所以永远不会把本就能渲染的程序改坏。
  const program = useMemo(
    () => {
      // 中文键是否丢字段与原程序能否解析无关：parser 会把裸中文键静默改成 "?"。
      // 只要纯中文语法纠偏结果可渲染，就必须优先采用。
      const unicodeNormalized = normalizeOpenUiUnicodeSyntax(text);
      if (
        unicodeNormalized !== null &&
        isRenderable(unicodeNormalized)
      ) {
        return unicodeNormalized;
      }
      const normalized = normalizeOpenUiProgram(text);
      return normalized === null || isRenderable(text) ? text : normalized;
    },
    [text, isRenderable]
  );
  const repaired =
    selectRepairForSource(text, repairResult) ?? repairedCache.get(text) ?? null;
  // 缓存里可能是同一段程序更早的一帧（严格前缀）；不是前缀说明撞了别的消息，宁可不采用。
  const cachedSafeProgram = useMemo(() => {
    const candidate = safeProgramCache.get(safeKey);
    if (!candidate) return null;
    return text.startsWith(candidate) || program.startsWith(candidate)
      ? candidate
      : null;
  }, [safeKey, text, program]);

  const arrivedThisRender = arrivedTextRef.current !== text;
  const diagnosisTarget = repaired ?? program;
  const officialDiagnosis = useMemo(
    () => (streaming ? null : diagnoseProgram(diagnosisTarget, 'official')),
    [diagnosisTarget, streaming]
  );
  const diagnosis = useMemo(
    () => (streaming ? null : diagnoseProgram(diagnosisTarget)),
    [diagnosisTarget, streaming, legacyReady]
  );
  // 官方库解析不了时才按需加载 112KB 的历史 spec；加载期间先不判死，
  // 避免历史程序在 legacy 库就绪前被送进付费修复。
  const awaitingLegacy = !streaming
    && !!officialDiagnosis
    && !officialDiagnosis.renderable
    && !legacyReady;
  useEffect(() => {
    if (!awaitingLegacy) return;
    let cancelled = false;
    void ensureLegacySpecLoaded().then(() => {
      if (!cancelled) setLegacyReady(true);
    });
    return () => {
      cancelled = true;
    };
  }, [awaitingLegacy]);
  const invalid = !streaming && !!diagnosis && !diagnosis.renderable;
  /**
   * 还在路上的程序不是"坏程序"：被截断（incomplete）或这一帧文本刚变长，
   * 都说明它还没吐完。这时继续把已有部分交给渲染器逐步长出来，只在结构真损坏
   * 且文本已经稳定时才退回源码。修复链路照旧由 `invalid` 触发，不受这里影响。
   */
  const inFlight = invalid && !!diagnosis && (diagnosis.incomplete || arrivedThisRender);

  const display = resolveOpenUiDisplay({
    program,
    repaired,
    streaming: streaming || inFlight,
    invalid: invalid && !inFlight,
    lastRendered:
      lastRenderedProgramRef.current ??
      cachedSafeProgram,
    hasRoot: Boolean(diagnosis?.hasRoot)
  });
  // 官方库吃不下的旧程序（旧 Card/Chart 入参）回落到历史库，避免老回答变成占位提示。
  const displayText = display?.text ?? '';
  const displayLibrary = useMemo(
    () => (displayText ? resolveOpenUiLibrary(displayText) : 'official'),
    [displayText, legacyReady]
  );
  const formStateKey =
    sessionId && messageId
      ? `${STATE_KEY_PREFIX}${sessionId}:${messageId}:${segmentIndex}`
      : null;
  const initialState = useMemo(() => readFormState(formStateKey), [formStateKey]);
  const handleStateUpdate = useCallback(
    (state: Record<string, unknown>) => writeFormState(formStateKey, state),
    [formStateKey]
  );
  const handleRendererErrors = useCallback((errors: OpenUIError[]) => {
    // 本地 diagnoseProgram 已经覆盖生成错误并驱动修复链路，这里只保留结构化上报，
    // 避免同一个错误被修两次。
    if (errors.length > 0 && import.meta.env.DEV) {
      console.warn('[openui] renderer errors', errors);
    }
  }, []);
  renderedProgramRef.current = display?.text ?? program;

  const handleParseResult = useCallback((result: ParseResult | null) => {
    // root 能解析出来就先记成可回退帧：流式阶段 incomplete/前向引用/个别参数
    // 不合法都是常态，等全部清零才记，往往整段流完都记不到一帧，终态一旦判定
    // 失败就只剩空白占位。root 存在即说明 Renderer 已经画出了东西。
    if (result?.root) {
      lastRenderedProgramRef.current = renderedProgramRef.current;
      rememberSafeProgram(safeKeyRef.current, renderedProgramRef.current);
    }
  }, []);

  const adoptRepair = useCallback(
    (repairedProgram: string, blocks?: ReplaceBlock[], model?: string) => {
      rememberRepair(text, repairedProgram);
      setRepairResult({ source: text, program: repairedProgram });
      setState('idle');
      // 只存通过验收的意图；落库失败不影响渲染（刷新后大不了再修一次）。
      if (sessionId && messageId && blocks?.length) {
        void computeProgramHash(program).then((hash) =>
          saveOpenUiRepairIntents({
            sessionId,
            messageId,
            programHash: hash
          }, blocks, model)
        );
      }
    },
    [text, sessionId, messageId, program]
  );

  /**
   * 意图修复轮：把程序 + 诊断上送，拿回 SEARCH/REPLACE 块，前端执行 + 全量 parse 验收。
   * 验收不过带失败原因重试（上限 INTENT_MAX_ATTEMPTS）。
   * 返回 'repaired'（成功）/ 'unsupported'（后端未启用，走整段回退）/ 'exhausted'（重试耗尽）。
   */
  const runIntentRepair = useCallback(
    async (signal: AbortSignal): Promise<'repaired' | 'unsupported' | 'exhausted'> => {
      const diagnosis = diagnoseProgram(program);
      let feedback: NonNullable<Parameters<typeof repairOpenUiProgramWithIntent>[1]>['feedback'];
      for (let attempt = 0; attempt < INTENT_MAX_ATTEMPTS; attempt++) {
        if (signal.aborted) return 'exhausted';
        const response = await repairOpenUiProgramWithIntent(program, {
          diagnosis: {
            incomplete: diagnosis.incomplete,
            errors: diagnosis.errors
          },
          feedback,
          signal,
        });
        if (signal.aborted) return 'exhausted';
        if (response.status === 'disabled') return 'unsupported';
        // 鉴权/网络错误重试同一个请求不会自愈，直接交给整段 Autofix 回退。
        if (response.status === 'error') return 'unsupported';
        const blocks = response.status === 'intent_ok' ? (response.blocks ?? []) : [];
        if (blocks.length === 0) {
          feedback = {
            invalidBlocks: [],
            parseErrors: diagnosis.errors.slice(0, 5)
          };
          continue;
        }
        const { result, failures } = applyIntents(program, blocks);
        if (result !== null && isRenderableProgram(result)) {
          adoptRepair(result, blocks, response.model);
          return 'repaired';
        }
        feedback = {
          invalidBlocks: failures.map((failure) => ({
            index: failure.index,
            searchText: blocks[failure.index]?.searchText?.slice(0, 200) ?? '',
            reason: failure.reason,
          })),
          parseErrors: diagnoseProgram(result ?? program).errors.slice(0, 5),
        };
      }
      return 'exhausted';
    },
    [program, adoptRepair]
  );

  useEffect(() => {
    // 流还没结束、程序还在路上（截断/这一帧刚到）都不判定；
    // 已经修过 / 修过没成功也不重复调用。
    if (streaming || !invalid || inFlight || awaitingLegacy || attemptedRef.current) return;
    attemptedRef.current = true;
    const controller = new AbortController();
    let budgetExpired = false;
    const budget = setTimeout(() => {
      budgetExpired = true;
      controller.abort(new Error("repair-budget-exceeded"));
    }, REPAIR_BUDGET_MS);
    setState('running');

    const run = async () => {
      try {
        // ① 刷新/重放：库里已有通过验收的意图就不必再调模型。hash 不符会被 applyIntents
        //    的 SEARCH 校验自然挡住，这里先用 hash 做快速短路。
        if (sessionId && messageId) {
          const hash = await computeProgramHash(program);
          if (!controller.signal.aborted) {
            const stored = await fetchOpenUiRepairIntents(sessionId, messageId, hash, controller.signal);
            if (controller.signal.aborted) return;
            if (stored && stored.length > 0) {
              const { result } = applyIntents(
                program,
                stored.map(({ searchText, replaceText }) => ({
                  searchText,
                  replaceText
                }))
              );
              if (result !== null && isRenderableProgram(result)) {
                adoptRepair(result);
                return;
              }
            }
          }
        }
        // ② 意图修复（v4 主链路）。
        const intentOutcome = await runIntentRepair(controller.signal);
        if (controller.signal.aborted) return;
        if (intentOutcome === 'repaired') return;
        // ③ 后端没启用意图模式（intent-enabled=false）→ 回退整段 Autofix，行为与旧版一致。
        if (intentOutcome === 'unsupported') {
          const legacy = await repairOpenUiProgram(program, { signal: controller.signal });
          if (controller.signal.aborted) return;
          const content = legacy.content;
          if (
            (legacy.status === 'fixed' || legacy.status === 'already_valid') &&
            content &&
            isRenderableProgram(content)
          ) {
            adoptRepair(content);
            return;
          }
        }
        // ④ 重试耗尽 / 整段也修不好：保留最后一帧，只记录失败。
        setState('failed');
      } catch (error) {
        if (!controller.signal.aborted) {
          console.warn('[openui] 自动修复失败', error);
          setState('failed');
        }
      } finally {
        clearTimeout(budget);
        if (budgetExpired || !controller.signal.aborted) {
          setState((current) => (current === 'running' ? 'failed' : current));
        }
      }
    };

    void run();
    return () => {
      clearTimeout(budget);
      controller.abort();
    };
  }, [text, program, streaming, invalid, inFlight, awaitingLegacy, sessionId, messageId, runIntentRepair, adoptRepair]);

  if (!display) {
    return (
      <div
        className="my-3 rounded-lg border border-warning-bd bg-warning-soft p-3"
        aria-live="polite"
      >
        <div className="mb-2 flex items-center gap-2 text-xs font-normal text-warning">
          <span>{state === 'failed' ? '界面暂时无法显示' : '正在准备界面…'}</span>
        </div>
        <details>
          <summary className="cursor-pointer text-xs text-chat-text-soft">查看原始内容</summary>
          <pre className="mt-2 overflow-auto whitespace-pre-wrap break-words font-mono text-xs leading-relaxed text-chat-text-soft">
            {repaired ?? program}
          </pre>
        </details>
      </div>
    );
  }

  return (
    <div
      className="openui-block my-3 w-full"
      aria-busy={display.frozen && state === 'running'}
    >
      <OpenUiRender
        text={display.text}
        libraryKind={displayLibrary}
        streaming={display.streaming}
        onAction={onAction}
        initialState={initialState}
        onStateUpdate={handleStateUpdate}
        onError={handleRendererErrors}
        onParseResult={handleParseResult}
      />
      {display.frozen ? (
        <details className="mt-2 px-1 text-xs text-chat-text-soft">
          <summary className="cursor-pointer select-none">
            界面可能不完整 · 查看原始内容
          </summary>
          <pre className="mt-2 overflow-auto whitespace-pre-wrap break-words font-mono text-xs leading-relaxed">
            {repaired ?? program}
          </pre>
        </details>
      ) : null}
    </div>
  );
}

export default OpenUiMarkdown;
