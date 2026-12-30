import {
  type ReactNode,
  memo,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from "react";
import { ChevronRight, Play, Sparkles } from "lucide-react";

import AttachmentList from "@/components/AttachmentList";
import { Message, MessageContent } from "@/components/ai-elements/message";
import ConclusionSection from "@/components/Dialogue/ConclusionSection";
import { MessageToolbar } from "@/components/Dialogue/MessageToolbar";
import ReplayDisclosure from "@/components/Dialogue/ReplayDisclosure";
import TurnWorkStatus, {
  resolveLastActivityMs,
  resolveTurnStage,
} from "@/components/Dialogue/TurnWorkStatus";
import { UserPromptContexts } from "@/components/Dialogue/UserPromptContexts";
import {
  buildGroupTitle,
  buildProcessSummary,
} from "@/components/Dialogue/processGroupTitle";
import { parseTimestampMs } from "@/lib/workDuration";
import {
  parseSummaryArtifactKeys,
  stripSummaryArtifactSection,
} from "@/components/Dialogue/contentHelpers";
import { ToolGroup } from "@/components/Dialogue/tools";
import { toolLabel } from "@/components/Dialogue/tools/toolMeta";
import { cn } from "@/lib/utils";
import { useToolEntranceAnimation } from "@/components/Dialogue/tools/useToolEntranceAnimation";
import type { OpenToolPreviewHandler } from "@/components/Dialogue/tools/toolPreviewSource";
import {
  Collapsible,
  CollapsibleContent,
} from "@/components/ui/collapsible";
import { usePinScrollOnToggle } from "@/hooks/usePinScrollOnToggle";
import { parseComposerPromptContexts } from "@/lib/promptContexts";

import type { ConversationRow } from "../protocol/rows";
import type { ToolCardOpenOptions, ToolCardModel } from "./toolCardModel";
import type { ToolPreviewRef } from "./toolPreviewRef";
import { ConversationRowView } from "./ConversationRowView";
import {
  buildProcessSegments,
  foldConsecutiveFailures,
  isFailedToolRow,
} from "./failedToolFold";
import { finalAssistantRow, isMissingAnswerText } from "./finalAssistantRow";
import type { TurnRenderUnit } from "./buildTurnRenderUnits";

type ConversationTurnViewProps = {
  unit: TurnRenderUnit;
  sessionId: string;
  streaming?: boolean;
  /** 会话连接中断/重连中：运行态计时停表，不假活。 */
  connectionInterrupted?: boolean;
  sessionArtifactFiles?: CHAT.TFile[];
  onChangeFile?: CHAT.OpenFileHandler;
  /** 点开工具卡右侧预览（canonical 模型）。 */
  onOpenToolCard?: (
    model: ToolCardModel,
    options?: ToolCardOpenOptions
  ) => boolean | void;
  onOpenAgent?: (
    ref: ToolPreviewRef,
    model: ToolCardModel
  ) => void;
  onOpenToolDiff?: OpenToolPreviewHandler;
  onUndo?: () => void;
  onReview?: (sessionId: string, requestIds: string[]) => void;
  onReplayTurn?: (turnId: string) => void;
  replayInstanceId?: string;
  replayControls?: ReactNode;
  onRequestReplay?: (requestId: string) => Promise<unknown> | void;
  replayLoading?: boolean;
  /** summary 首屏之后，用户展开某一轮时补完整执行轨迹。 */
  onLoadTrajectory?: (turnId: string) => Promise<unknown> | void;
  onOpenWorkspaceFiles?: () => void;
  /** 详情预览等“检查执行轨迹”场景默认展开工具组。 */
  defaultToolGroupsOpen?: boolean;
  /**
   * 行里还没有 userInput 时的本地兜底文本（只用于刚提交、投影尚未落行的当前轮）。
   * 一旦行里带上提示词，就以行为准。
   */
  fallbackUserText?: string;
  /**
   * 会话级失败原因（服务端 `control.lastError`）。
   * 只在最后一轮且 control.phase === "failed" 时由调用方传入，
   * 历史失败轮不冒充当前原因。
   */
  failureReason?: string | null;
  /** 接着已完成步骤做：发一条新消息让 Agent 基于已有结果接着做。 */
  onContinueFailedTurn?: () => void;
  /** 当前轮长时间无新进展时露出的停止/注入（只对可停的当前轮传）。 */
  onStopRun?: () => void;
  stopping?: boolean;
  onInjectFocus?: () => void;
};

function text(value: unknown): string {
  return typeof value === "string" ? value : "";
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return Boolean(value) && typeof value === "object" && !Array.isArray(value);
}

function headerPayload(unit: TurnRenderUnit) {
  return unit.header?.kind === "turnHeader" ? unit.header.payload : undefined;
}

function userInputPayload(unit: TurnRenderUnit) {
  return unit.userInput?.kind === "userInput" ? unit.userInput.payload : undefined;
}

function outcomeNotice(unit: TurnRenderUnit, finalRow?: ConversationRow) {
  if (unit.outcome === "stopped") {
    if (finalRow && !isMissingAnswerText(assistantTextOf(finalRow))) {
      return null;
    }
    return "已停止。你可以继续发送新消息。";
  }
  if (
    unit.outcome === "incomplete" &&
    (!finalRow || isMissingAnswerText(assistantTextOf(finalRow)))
  ) {
    return "本轮已结束，但没有生成面向用户的最终说明；工具结果已保留。";
  }
  return null;
}

function assistantTextOf(row: ConversationRow | undefined): string | undefined {
  return row?.kind === "assistantText" ? row.payload.text : undefined;
}

type RenderBlock =
  | { type: "row"; row: ConversationRow }
  | { type: "toolGroup"; rows: ConversationRow[] };

/**
 * 连续工具行落成一个折叠组；其他行（思考、过程回复、HITL…）保持独立。
 * 这与旧 `AgentStepTimeline` 的纯工具组语义一致，不新增任何事实。
 */
function buildRenderBlocks(rows: ConversationRow[]): RenderBlock[] {
  const blocks: RenderBlock[] = [];
  let tools: ConversationRow[] = [];
  const flush = () => {
    if (tools.length) {
      blocks.push({ type: "toolGroup", rows: tools });
      tools = [];
    }
  };
  for (const row of rows) {
    const displayKind =
      row.kind === "toolCall"
        ? row.payload.output?.display?.kind ?? ""
        : "";
    const richInlineTool =
      row.kind === "toolCall" &&
      (displayKind === "deep_search" || displayKind === "browser");
    if (row.kind === "toolCall" && !richInlineTool) {
      tools.push(row);
      continue;
    }
    flush();
    blocks.push({ type: "row", row });
  }
  flush();
  return blocks;
}

/**
 * 同工具连续失败的折叠行：红字一行（王 2026-12-28 纯文本定版，
 * 不再红点 + 灰字），展开才看每条原文。
 */
function FailedToolFoldRow({
  toolName,
  count,
  children,
}: {
  toolName: string;
  count: number;
  children: ReactNode;
}) {
  const [open, setOpen] = useState(false);
  const label = `${toolLabel(toolName)} 连续失败 ${count} 次`;
  return (
    <div>
      <button
        type="button"
        aria-expanded={open}
        aria-label={open ? `收起${label}` : `展开${label}`}
        onClick={() => setOpen((value) => !value)}
        className="group/fold flex min-h-8 w-full items-center gap-2 rounded-md px-1 text-left text-ui-caption text-destructive transition-colors hover:bg-fill-2"
      >
        <span className="min-w-0 flex-1 truncate">{label}</span>
        <ChevronRight
          aria-hidden
          className={cn(
            "size-3.5 shrink-0 opacity-0 transition-[opacity,transform] duration-[var(--duration-feedback)] group-hover/fold:opacity-100 group-focus-visible/fold:opacity-100",
            open && "rotate-90"
          )}
        />
      </button>
      {open ? <div className="flex flex-col gap-1 pl-4">{children}</div> : null}
    </div>
  );
}

/**
 * summary 首屏是否还有未加载的执行轨迹。
 * 轮头带 hasTrajectory、但行里还没有工具/思考行时，展开需要按轮补拉。
 */
export function hasHiddenTrajectory(unit: TurnRenderUnit): boolean {
  if (headerPayload(unit)?.hasTrajectory !== true) {
    return false;
  }
  return !unit.rows.some(
    (row) => row.kind === "toolCall" || row.kind === "reasoning"
  );
}

function attachmentFiles(unit: TurnRenderUnit): CHAT.TFile[] {
  const raw = userInputPayload(unit)?.attachments;
  if (!Array.isArray(raw)) {
    return [];
  }
  const files: CHAT.TFile[] = [];
  for (const item of raw) {
    if (!isRecord(item)) continue;
    const name = text(item.name);
    const url = text(item.url);
    if (!name && !url) continue;
    files.push({
      name: name || url,
      url,
      type: text(item.type),
      size: typeof item.size === "number" ? item.size : 0,
      previewUrl: text(item.previewUrl) || undefined,
      downloadUrl: text(item.downloadUrl) || undefined,
      mimeType: text(item.type) || null,
      relativePath: text(item.relativePath) || undefined,
    });
  }
  return files;
}

function reviewRequestIds(unit: TurnRenderUnit): string[] {
  const raw = headerPayload(unit)?.runIds;
  const ids = Array.isArray(raw)
    ? raw.filter((value): value is string => typeof value === "string" && value.length > 0)
    : [];
  if (ids.length) {
    return ids;
  }
  return unit.runId ? [unit.runId] : [];
}

function UserInput({
  unit,
  onUndo,
  fallbackUserText,
}: {
  unit: TurnRenderUnit;
  onUndo?: () => void;
  fallbackUserText?: string;
}) {
  const rowText = String(userInputPayload(unit)?.text ?? "");
  const query = rowText || fallbackUserText || "";
  const contexts = useMemo(() => parseComposerPromptContexts(query), [query]);
  // 气泡进场只播真正新发送的：本轮正在跑（或乐观待对账的
  // fallbackUserText）才算新出现；历史轮首开是终态，不播。
  // 去重表只防同会话内重挂重播，挡不住首次打开历史会话——
  // 此前 active 恒 true，首开历史每轮都升起一次。
  const liveEnter =
    unit.status === "RUNNING" ||
    unit.status === "WAITING_INPUT" ||
    Boolean(fallbackUserText);
  const playEnter = useToolEntranceAnimation(`user:${unit.turnId}`, liveEnter);
  if (!contexts.visibleContent) {
    return null;
  }
  return (
    <div
      className={`${playEnter ? "user-message-enter " : ""}mt-5 ml-auto flex w-full max-w-[78%] flex-col items-end gap-1`}
      data-user-message-anchor
    >
      {contexts.visibleContent ? (
        <Message from="user" className="max-w-full">
          <MessageContent>{contexts.visibleContent}</MessageContent>
        </Message>
      ) : null}
      <UserPromptContexts contexts={contexts} />
      {onUndo ? <MessageToolbar onUndo={onUndo} /> : null}
    </div>
  );
}

/**
 * 单轮会话轨迹。
 *
 * 与 `Dialogue` 的区别只在数据来源：这里的一行完全来自服务端投影，
 * 不再读 `chat.tasks` / `multiAgent.tasks`。视觉叶子与主会话共用同一批组件。
 */
export const ConversationTurnView = memo(function ConversationTurnView({
  unit,
  sessionId,
  streaming = false,
  connectionInterrupted = false,
  sessionArtifactFiles,
  onChangeFile,
  onOpenToolCard,
  onOpenAgent,
  onOpenToolDiff,
  onUndo,
  onReview,
  onReplayTurn,
  replayInstanceId,
  replayControls,
  onRequestReplay,
  replayLoading = false,
  onLoadTrajectory,
  onOpenWorkspaceFiles,
  defaultToolGroupsOpen = false,
  fallbackUserText,
  failureReason,
  onContinueFailedTurn,
  onStopRun,
  stopping,
  onInjectFocus,
}: ConversationTurnViewProps) {
  const files = useMemo(() => attachmentFiles(unit), [unit]);
  const replayMode = Boolean(replayInstanceId);
  // 轮次非终态即流式：刷新恢复时快照先到、SSE 后到，streaming prop
  // 可能还是 false，但 unit.status 已是 RUNNING。未闭合 cute-ui 围栏
  // 必须继续走 partial 渲染，不能降级成定版编译摊原始代码。
  const streamingActive =
    streaming ||
    replayMode ||
    unit.status === "RUNNING" ||
    unit.status === "WAITING_INPUT";
  const conclusionRow = useMemo(() => finalAssistantRow(unit), [unit]);
  // 终答身份由服务端 closed + conclusionRowId 裁决（finalAssistantRow
  // 已处理旧数据回退），不再要求它必须是最后一行：实时/冷号混排时
  // 思考行可能暂时排在终答之后，若因此不抽结论区，整轮会退化成
  // 正文在上、思考在下。抽走后过程区过滤该行，不会重复渲染。
  const finalRow = conclusionRow;
  const tail = unit.rows.at(-1);
  const liveInterface =
    !conclusionRow && (unit.status === "RUNNING" || replayMode) &&
    tail?.kind === "assistantText" && assistantTextOf(tail)?.includes("```cute-ui")
      ? tail
      : undefined;
  const answerRow = finalRow ?? liveInterface;
  // 回复打开动效只播亲眼见过本轮在跑、终答随后出现的：与完成落定
  // settled 同一口径。历史轮首开终答已在、没见过 RUNNING，不播；
  // 去重表只防同会话内虚拟重挂重播，挡不住首次打开历史会话。
  // 回放是显式重演，允许播。seenLiveRef 不被 settled 消费，单独记。
  const seenLiveRef = useRef(
    unit.status === "RUNNING" ||
      unit.status === "WAITING_INPUT" ||
      Boolean(fallbackUserText)
  );
  useEffect(() => {
    if (
      unit.status === "RUNNING" ||
      unit.status === "WAITING_INPUT" ||
      fallbackUserText
    ) {
      seenLiveRef.current = true;
    }
  }, [unit.status, fallbackUserText]);
  const playReplyEnter = useToolEntranceAnimation(
    `assistant:${answerRow?.assistantResponseId ?? answerRow?.rowId ?? unit.turnId}`,
    Boolean(answerRow) && (seenLiveRef.current || replayMode)
  );
  const notice = outcomeNotice(unit, conclusionRow);
  const turnFailed = unit.outcome === "failed" || unit.status === "FAILED";
  const showConclusion =
    Boolean(finalRow) &&
    !(
      finalRow &&
      isMissingAnswerText(assistantTextOf(finalRow)) &&
      (Boolean(notice) || turnFailed)
    );
  const processRows = useMemo(
    () => (answerRow ? unit.rows.filter((row) => row !== answerRow) : unit.rows),
    [answerRow, unit.rows]
  );
  // 失败重试跨度（失败→思考→同工具再失败）先收成一段，段内再按
  // 工具组渲染；其余行保持原有分组，不摊开一串红。
  const segments = useMemo(
    () =>
      buildProcessSegments(processRows).map((segment) => ({
        ...segment,
        blocks: buildRenderBlocks(segment.rows),
      })),
    [processRows]
  );
  const blocks = useMemo(
    () => segments.flatMap((segment) => segment.blocks),
    [segments]
  );
  const workSegments = unit.workSegments ?? [];
  const latestWorkSegment = workSegments[workSegments.length - 1];
  const turnRunning = latestWorkSegment
    ? latestWorkSegment.state === "RUNNING"
    : unit.status === "RUNNING";
  const requestIds = useMemo(() => reviewRequestIds(unit), [unit]);
  const backgroundResult =
    headerPayload(unit)?.origin === "backgroundResult";
  const backgroundTitle =
    backgroundResult &&
    headerPayload(unit)?.originMeta?.backgroundSource &&
    headerPayload(unit)?.originMeta?.workId
      ? headerPayload(unit)?.originMeta?.title
      : undefined;
  // 内容没变时保持数组引用：unit.rows 每帧是新数组，filter 出的新数组
  // 会击穿尾轮全部 RowView 的 memo（sessionTaskRows 是它们的 prop）。
  const sessionTaskRowsRef = useRef<ConversationRow[]>([]);
  const sessionTaskRows = useMemo(() => {
    const next = unit.rows.filter(
      (
        row
      ): row is Extract<ConversationRow, { kind: "systemNotice" }> =>
        row.kind === "systemNotice" &&
        row.payload.messageType === "session_tasks"
    );
    const previous = sessionTaskRowsRef.current;
    if (
      previous.length === next.length &&
      previous.every((row, index) => row === next[index])
    ) {
      return previous;
    }
    sessionTaskRowsRef.current = next;
    return next;
  }, [unit.rows]);
  const [processOpen, setProcessOpen] = useState(
    () =>
      unit.status === "RUNNING" ||
      unit.status === "WAITING_INPUT" ||
      unit.status === "FAILED" ||
      unit.status === "CANCELLED" ||
      !finalRow
  );
  const hiddenTrajectory = hasHiddenTrajectory(unit);
  /**
   * 停止/失败的轮次即使首屏没有任何过程行，也必须保留展开入口：
   * summary 的 hasTrajectory 只统计工具/思考行，子 Agent 派发卡可能还没回来。
   * 否则用户只能看到一行不可点击的“已停止 X 分 Y 秒”。
   */
  const needsTrajectoryProbe =
    blocks.length === 0 &&
    (unit.outcome === "stopped" || unit.outcome === "failed");
  const canToggleProcess =
    blocks.length > 0 ||
    hiddenTrajectory ||
    (needsTrajectoryProbe && Boolean(onLoadTrajectory));
  const [trajectoryLoading, setTrajectoryLoading] = useState(false);
  // 完成落定：只在「本组件亲眼见过 RUNNING → 终态」边沿播一次，
  // 历史轮首屏/虚拟列表重挂载不重播。
  const wasRunningRef = useRef(unit.status === "RUNNING");
  const [settled, setSettled] = useState(false);
  useEffect(() => {
    if (unit.status === "RUNNING") {
      wasRunningRef.current = true;
    } else if (wasRunningRef.current) {
      wasRunningRef.current = false;
      setSettled(true);
    }
  }, [unit.status]);
  const [processHeadRef, pinProcessScroll] =
    usePinScrollOnToggle<HTMLDivElement>();
  const trajectoryRequestedRef = useRef(false);
  useEffect(() => {
    if (replayInstanceId) {
      setProcessOpen(true);
    }
  }, [replayInstanceId]);
  const loadTrajectory = useCallback(() => {
    if ((!hiddenTrajectory && !needsTrajectoryProbe) || !onLoadTrajectory) {
      return;
    }
    setTrajectoryLoading(true);
    void Promise.resolve(onLoadTrajectory(unit.turnId)).finally(() =>
      setTrajectoryLoading(false)
    );
  }, [hiddenTrajectory, needsTrajectoryProbe, onLoadTrajectory, unit.turnId]);
  const handleProcessToggle = useCallback(
    (next: boolean) => {
      pinProcessScroll({ expanding: next });
      setProcessOpen(next);
      if (!next) {
        return;
      }
      trajectoryRequestedRef.current = true;
      loadTrajectory();
    },
    [loadTrajectory, pinProcessScroll]
  );
  // 终态轮（停止/失败）默认展开；summary 首屏只有轮头+终答时，
  // 必须主动补拉一次完整轨迹，否则用户看到的是一个永远空白的过程区。
  useEffect(() => {
    if (!processOpen || trajectoryRequestedRef.current) {
      return;
    }
    trajectoryRequestedRef.current = true;
    loadTrajectory();
  }, [loadTrajectory, processOpen]);
  const turnRunStatus: CHAT.RunStatus =
    unit.status === "FAILED"
      ? "FAILED"
      : unit.status === "CANCELLED"
        ? "STOPPED"
        : unit.status === "WAITING_INPUT"
          ? "WAITING_INPUT"
          : unit.status === "RUNNING"
            ? "RUNNING"
            : "SUCCESS";
  const conclusionStreaming =
    replayLoading || (streamingActive && turnRunning);
  // live tail memo 隔离（动效批次 A，问题 1 低风险项）：阶段文案与
  // 最近活动时间只随行集合变化重算，不在每次增量渲染时重扫全行；
  // 终答产物键同理，避免 ConclusionSection 的 memo 被新数组打穿。
  const turnStage = useMemo(
    () =>
      resolveTurnStage({
        rows: unit.rows.map((row) => ({
          kind: row.kind,
          status: row.status,
          toolName:
            row.kind === "toolCall" ? row.payload.toolName : undefined,
          agentLabel:
            row.kind === "subagent"
              ? row.payload.description || row.payload.agentName
              : undefined,
          updatedAt: row.updatedAt,
        })),
        status: unit.status,
        conclusionStreaming,
      }),
    [conclusionStreaming, unit.rows, unit.status]
  );
  const lastActivityMs = useMemo(
    () => resolveLastActivityMs(unit.rows),
    [unit.rows]
  );
  const finalArtifactKeys = useMemo(
    () =>
      finalRow
        ? parseSummaryArtifactKeys(text(finalRow.payload?.text))
        : [],
    [finalRow]
  );
  const handleReview = useCallback(() => {
    if (!onReview || !sessionId || !requestIds.length) {
      return;
    }
    onReview(sessionId, requestIds);
  }, [onReview, requestIds, sessionId]);
  const handleReplayTurn = useCallback(() => {
    if (!onReplayTurn || !unit.turnId) {
      return;
    }
    onReplayTurn(unit.turnId);
  }, [onReplayTurn, unit.turnId]);

  const renderBlock = (block: RenderBlock) => {
    if (block.type === "row") {
      return (
        <ConversationRowView
          key={block.row.rowId}
          row={block.row}
          sessionId={sessionId}
          sessionArtifactFiles={sessionArtifactFiles}
          streaming={streamingActive && turnRunning}
          onChangeFile={onChangeFile}
          onOpenToolCard={onOpenToolCard}
          onOpenAgent={onOpenAgent}
          onOpenToolDiff={onOpenToolDiff}
          sessionTaskRows={sessionTaskRows}
        />
      );
    }
    // 工具组只在“本轮确实还在运行”时显示运行态；轮次已收口后，
    // 即使某一行迟到状态还是 RUNNING，也不能再出现扫光。
    const groupRunning =
      turnRunning &&
      block.rows.some((row) => row.status === "RUNNING");
    if (block.rows.length === 1 && !groupRunning) {
      return (
        <ConversationRowView
          key={block.rows[0].rowId}
          row={block.rows[0]}
          sessionId={sessionId}
          sessionArtifactFiles={sessionArtifactFiles}
          streaming={streamingActive && turnRunning}
          onChangeFile={onChangeFile}
          onOpenToolCard={onOpenToolCard}
          onOpenAgent={onOpenAgent}
          onOpenToolDiff={onOpenToolDiff}
          sessionTaskRows={sessionTaskRows}
        />
      );
    }
    return (
      <ToolGroup
        key={`group:${block.rows[0].rowId}`}
        title={buildGroupTitle(
          block.rows.length,
          false,
          groupRunning,
          [...new Set(block.rows.map((row) =>
            row.kind === "toolCall" ? toolLabel(row.payload.toolName ?? "") : ""
          ).filter(Boolean))].slice(0, 3).join("、") +
            (new Set(block.rows.map((row) =>
              row.kind === "toolCall" ? toolLabel(row.payload.toolName ?? "") : ""
            ).filter(Boolean)).size > 3 ? " 等" : "")
        )}
        count={block.rows.length}
        failureCount={block.rows.filter(isFailedToolRow).length}
        defaultOpen={groupRunning || defaultToolGroupsOpen}
        storageKey={`${defaultToolGroupsOpen ? "tool-group-inspect" : "tool-group"}:${sessionId}:${block.rows[0].rowId}`}
      >
        {foldConsecutiveFailures(block.rows).map((item, index, folded) =>
          item.type === "failedFold" ? (
            <FailedToolFoldRow
              key={`failed-fold:${item.rows[0].rowId}`}
              toolName={item.toolName}
              count={item.rows.length}
            >
              {item.rows.map((row) => (
                <ConversationRowView
                  key={row.rowId}
                  row={row}
                  sessionId={sessionId}
                  sessionArtifactFiles={sessionArtifactFiles}
                  streaming={streamingActive && turnRunning}
                  stackPosition="middle"
                  onChangeFile={onChangeFile}
                  onOpenToolCard={onOpenToolCard}
                  onOpenAgent={onOpenAgent}
                  onOpenToolDiff={onOpenToolDiff}
                  sessionTaskRows={sessionTaskRows}
                />
              ))}
            </FailedToolFoldRow>
          ) : (
            <ConversationRowView
              key={item.row.rowId}
              row={item.row}
              sessionId={sessionId}
              sessionArtifactFiles={sessionArtifactFiles}
              streaming={streamingActive && turnRunning}
              stackPosition={
                folded.length === 1
                  ? "single"
                  : index === 0
                    ? "first"
                    : index === folded.length - 1
                      ? "last"
                      : "middle"
              }
              onChangeFile={onChangeFile}
              onOpenToolCard={onOpenToolCard}
              onOpenAgent={onOpenAgent}
              onOpenToolDiff={onOpenToolDiff}
              sessionTaskRows={sessionTaskRows}
            />
          )
        )}
      </ToolGroup>
    );
  };

  return (
    <section
      className="chat-dialogue flex h-full w-full flex-col font-normal"
      data-conversation-turn={unit.turnId}
      data-request-id={unit.turnId}
    >
      {files.length ? (
        <div className="mt-5 flex w-full justify-end">
          <AttachmentList
            files={files}
            preview
            review={(file) => onChangeFile?.(file)}
          />
        </div>
      ) : null}
      {backgroundResult ? (
        backgroundTitle ? (
          <div
            className="mt-10 flex items-center gap-2 text-sm text-muted-foreground"
            data-testid="background-result-heading"
          >
            <Sparkles className="size-4" aria-hidden="true" />
            <span>{backgroundTitle}</span>
          </div>
        ) : null
      ) : (
        <UserInput
          unit={unit}
          onUndo={onUndo}
          fallbackUserText={fallbackUserText}
        />
      )}
      {replayControls ? (
        <div className="mt-3 w-full">
          {replayControls}
        </div>
      ) : null}
      {unit.status === "RUNNING" && unit.startedAt ? null : (
        <div ref={processHeadRef} className="mt-2 w-full">
          <ReplayDisclosure
            requestId={unit.turnId}
            status={turnRunStatus}
            durationMs={unit.durationMs}
            summary={buildProcessSummary({
              thinkingMs: unit.rows
                .filter((row) => row.kind === "reasoning")
                .reduce((sum, row) => {
                  const start = parseTimestampMs(row.createdAt);
                  const end = parseTimestampMs(row.updatedAt);
                  return start !== undefined && end !== undefined && end > start
                    ? sum + (end - start)
                    : sum;
                }, 0),
              toolCount: unit.rows.filter((row) => row.kind === "toolCall")
                .length,
              totalMs: unit.durationMs,
            })}
            hasToolFailure={unit.hasToolFailure}
            loading={false}
            replayAvailable
            replayLoaded
            onRequestReplay={() => onRequestReplay?.(unit.runId)}
            open={processOpen}
            onToggle={canToggleProcess ? handleProcessToggle : undefined}
            replayLoading={replayLoading || trajectoryLoading}
            settle={settled}
          />
        </div>
      )}
      {blocks.length ? (
        <Collapsible open={processOpen} onOpenChange={setProcessOpen}>
          <CollapsibleContent>
            <div className="agent-step-timeline mt-5 flex w-full flex-col gap-1">
          {segments.map((segment) =>
            segment.type === "failedSpan" ? (
              <FailedToolFoldRow
                key={`failed-span:${segment.rows[0].rowId}`}
                toolName={segment.toolName}
                count={segment.count}
              >
                {segment.blocks.map(renderBlock)}
              </FailedToolFoldRow>
            ) : (
              segment.blocks.map(renderBlock)
            )
          )}
            </div>
          </CollapsibleContent>
        </Collapsible>
      ) : null}
      {answerRow && (liveInterface || showConclusion) ? (
        <div
          key={answerRow.assistantResponseId ?? answerRow.rowId}
          className={`${playReplyEnter ? "assistant-reply-enter " : ""}mt-3 w-full`}
        >
          <ConclusionSection
            content={stripSummaryArtifactSection(
              text(answerRow.payload?.text)
            )}
            streaming={Boolean(liveInterface) || conclusionStreaming}
            sessionId={sessionId}
            messageId={answerRow.assistantResponseId ?? answerRow.rowId}
            repairId={answerRow.runId || answerRow.assistantResponseId || answerRow.rowId}
            artifactKeys={finalArtifactKeys}
            changeFile={onChangeFile}
            sessionArtifactFiles={sessionArtifactFiles}
            onOpenWorkspaceFiles={onOpenWorkspaceFiles}
            onReview={onReview ? handleReview : undefined}
            onReplay={
              onReplayTurn &&
              unit.status !== "RUNNING" &&
              unit.status !== "WAITING_INPUT"
                ? handleReplayTurn
                : undefined
            }
            replayActive={replayMode}
          />
        </div>
      ) : null}
      {unit.status === "RUNNING" && unit.startedAt ? (
        <div className="mt-3 w-full">
          <TurnWorkStatus
            stageInfo={turnStage}
            lastActivityMs={lastActivityMs}
            startedAt={unit.startedAt}
            connectionInterrupted={connectionInterrupted}
            onStop={onStopRun}
            stopping={stopping}
            onInjectFocus={onInjectFocus}
          />
        </div>
      ) : null}
      {turnFailed ? (
        <div
          className="timeline-segment-enter mt-3 w-full rounded-xl border border-line bg-surface px-4 py-3"
          data-testid="turn-failure-card"
          data-turn-outcome="failed"
          role="alert"
        >
          <div className="flex items-center gap-2 text-sm font-semibold text-foreground">
            <span
              aria-hidden="true"
              className="size-[7px] shrink-0 rounded-full bg-danger"
            />
            本轮执行失败
          </div>
          <p className="mt-1.5 whitespace-pre-wrap break-words text-sm text-muted-foreground">
            {failureReason?.trim()
              ? failureReason.trim()
              : "这一轮没有正常完成，已完成的步骤保留在上方。"}
          </p>
          {onContinueFailedTurn ? (
            <div className="mt-3 flex flex-wrap items-center gap-2">
              <button
                type="button"
                onClick={onContinueFailedTurn}
                className="inline-flex min-h-8 items-center gap-1.5 rounded-full bg-chat-surface-muted px-3 py-1.5 text-ui-sm text-foreground transition-colors hover:bg-hover"
              >
                <Play className="size-3.5" aria-hidden="true" />
                接着已完成步骤做
              </button>
            </div>
          ) : null}
        </div>
      ) : null}
      {notice ? (
        <div
          className="timeline-segment-enter mt-3 w-full rounded-xl border border-line bg-surface px-4 py-3 text-sm text-muted-foreground"
          data-turn-outcome={unit.outcome}
        >
          {notice}
        </div>
      ) : null}
    </section>
  );
});
