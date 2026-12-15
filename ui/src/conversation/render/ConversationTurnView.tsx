import {
  type ReactNode,
  memo,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from "react";
import { Sparkles } from "lucide-react";

import AttachmentList from "@/components/AttachmentList";
import { Message, MessageContent } from "@/components/ai-elements/message";
import ConclusionSection from "@/components/Dialogue/ConclusionSection";
import { MessageToolbar } from "@/components/Dialogue/MessageToolbar";
import ReplayDisclosure from "@/components/Dialogue/ReplayDisclosure";
import TurnWorkStatus from "@/components/Dialogue/TurnWorkStatus";
import { UserPromptContexts } from "@/components/Dialogue/UserPromptContexts";
import { buildGroupTitle } from "@/components/Dialogue/processGroupTitle";
import { ToolGroup } from "@/components/Dialogue/tools";
import type { OpenToolPreviewHandler } from "@/components/Dialogue/tools/toolPreviewSource";
import {
  Collapsible,
  CollapsibleContent,
} from "@/components/ui/collapsible";
import { parseComposerPromptContexts } from "@/lib/promptContexts";

import type { ConversationRow } from "../protocol/rows";
import type { ToolCardModel } from "./toolCardModel";
import type { ToolPreviewRef } from "./toolPreviewRef";
import { ConversationRowView } from "./ConversationRowView";
import { toConversationToolTask } from "./conversationToolTask";
import { finalAssistantRow, isMissingAnswerText } from "./finalAssistantRow";
import type { TurnRenderUnit } from "./buildTurnRenderUnits";

type ConversationTurnViewProps = {
  unit: TurnRenderUnit;
  sessionId: string;
  streaming?: boolean;
  sessionArtifactFiles?: CHAT.TFile[];
  onChangeFile?: CHAT.OpenFileHandler;
  onOpenTask?: (task: CHAT.Task, chat: CHAT.SessionTurnSummary) => void;
  onOpenAgent?: (
    ref: ToolPreviewRef,
    chat: CHAT.SessionTurnSummary,
    model: ToolCardModel
  ) => void;
  onOpenToolDiff?: OpenToolPreviewHandler;
  onChangePlan?: () => void;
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
    const messageType =
      row.kind === "toolCall" ? text(row.payload.messageType) : "";
    const richInlineTool =
      row.kind === "toolCall" &&
      (messageType === "deep_search" || messageType === "browser");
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

export function conclusionTask(
  row: Extract<ConversationRow, { kind: "assistantText" }>
): CHAT.Task {
  const content = text(row.payload.text);
  const running = row.status === "RUNNING";
  return {
    id: row.rowId,
    taskId: row.rowId,
    messageId: row.rowId,
    messageType: "agent_stream",
    status: running ? "streaming" : "success",
    result: content,
    isFinal: !running,
  } as unknown as CHAT.Task;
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
  if (!contexts.visibleContent) {
    return null;
  }
  return (
    <div
      className="user-message-enter mt-5 ml-auto flex w-full max-w-[78%] flex-col items-end gap-1"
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
  sessionArtifactFiles,
  onChangeFile,
  onOpenTask,
  onOpenAgent,
  onOpenToolDiff,
  onChangePlan,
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
}: ConversationTurnViewProps) {
  const files = useMemo(() => attachmentFiles(unit), [unit]);
  const replayMode = Boolean(replayInstanceId);
  const streamingActive = streaming || replayMode;
  const conclusionRow = useMemo(() => finalAssistantRow(unit), [unit]);
  // 终答只允许在本轮最后一行时进入底部结论位；否则原位渲染，保证行不搬家。
  const finalRow = useMemo(
    () =>
      conclusionRow && unit.rows[unit.rows.length - 1] === conclusionRow
        ? conclusionRow
        : undefined,
    [conclusionRow, unit.rows]
  );
  const notice = outcomeNotice(unit, conclusionRow);
  const showConclusion =
    Boolean(finalRow) &&
    !(finalRow && isMissingAnswerText(assistantTextOf(finalRow)) && Boolean(notice));
  const processRows = useMemo(
    () => (finalRow ? unit.rows.filter((row) => row !== finalRow) : unit.rows),
    [finalRow, unit.rows]
  );
  const blocks = useMemo(() => buildRenderBlocks(processRows), [processRows]);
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
  const sessionTaskTools = useMemo(
    () =>
      unit.rows
        .filter(
          (
            row
          ): row is Extract<ConversationRow, { kind: "systemNotice" }> =>
            row.kind === "systemNotice" &&
            row.payload.messageType === "session_tasks"
        )
        .map(toConversationToolTask),
    [unit.rows]
  );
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
      setProcessOpen(next);
      if (!next) {
        return;
      }
      trajectoryRequestedRef.current = true;
      loadTrajectory();
    },
    [loadTrajectory]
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
  const chat = useMemo(
    () =>
      ({
        sessionId,
        requestId: unit.turnId,
        query: String(userInputPayload(unit)?.text ?? ""),
        files,
        multiAgent: { tasks: [] },
        tasks: sessionTaskTools.length ? [sessionTaskTools] : [],
        forceStop: false,
        loading: unit.status === "RUNNING",
      }),
    [
      files,
      sessionId,
      sessionTaskTools,
      unit.status,
      unit.turnId,
      unit.userInput,
    ]
  );
  const conclusionChat = useMemo(
    () =>
      finalRow
        ? ({
            ...chat,
            loading:
              replayLoading ||
              (streamingActive && turnRunning && finalRow.status === "RUNNING"),
            conclusion: conclusionTask(finalRow),
          })
        : chat,
    [chat, finalRow, replayLoading, streamingActive, turnRunning]
  );
  const replayChat = useMemo(
    () =>
      ({
        ...chat,
        requestId: unit.turnId,
        loading: false,
        replayAvailable: true,
        replayLoaded: true,
        runDurationMs: unit.durationMs,
        metrics: {
          status: (
            unit.status === "FAILED"
              ? "FAILED"
              : unit.status === "CANCELLED"
                ? "STOPPED"
                : unit.status === "WAITING_INPUT"
                  ? "WAITING_INPUT"
                  : unit.status === "RUNNING"
                    ? "RUNNING"
                    : "SUCCESS"
          ) as CHAT.RunStatus,
        },
      }),
    [chat, unit.durationMs, unit.status, unit.turnId]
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
            review={(file) => onChangeFile?.(file, chat)}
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
        <div className="mt-3 w-full max-w-[min(960px,100%)]">
          {replayControls}
        </div>
      ) : null}
      {unit.status === "RUNNING" && unit.startedAt ? (
        <div className="mt-2 w-full">
          <TurnWorkStatus startedAt={unit.startedAt} />
        </div>
      ) : (
        <div className="mt-2 w-full">
          <ReplayDisclosure
            chat={replayChat}
            onRequestReplay={() => onRequestReplay?.(unit.runId)}
            open={processOpen}
            onToggle={canToggleProcess ? handleProcessToggle : undefined}
            replayLoading={replayLoading || trajectoryLoading}
          />
        </div>
      )}
      {blocks.length ? (
        <Collapsible open={processOpen} onOpenChange={setProcessOpen}>
          <CollapsibleContent className="chat-process-collapse">
            <div className="agent-step-timeline mt-5 flex w-full max-w-[min(960px,100%)] flex-col gap-1">
          {blocks.map((block) => {
            if (block.type === "row") {
              return (
                <ConversationRowView
                  key={block.row.rowId}
                  row={block.row}
                  chat={chat}
                  sessionId={sessionId}
                  sessionArtifactFiles={sessionArtifactFiles}
                  streaming={streamingActive && turnRunning}
                  onChangeFile={onChangeFile}
                  onOpenTask={onOpenTask}
                  onOpenAgent={onOpenAgent}
                  onOpenToolDiff={onOpenToolDiff}
                  onChangePlan={onChangePlan}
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
                  chat={chat}
                  sessionId={sessionId}
                  sessionArtifactFiles={sessionArtifactFiles}
                  streaming={streamingActive && turnRunning}
                  onChangeFile={onChangeFile}
                  onOpenTask={onOpenTask}
                  onOpenAgent={onOpenAgent}
                  onOpenToolDiff={onOpenToolDiff}
                  onChangePlan={onChangePlan}
                />
              );
            }
            return (
              <ToolGroup
                key={`group:${block.rows[0].rowId}`}
                title={buildGroupTitle(
                  undefined,
                  block.rows.length,
                  false,
                  groupRunning
                )}
                count={block.rows.length}
                defaultOpen={groupRunning || defaultToolGroupsOpen}
                storageKey={`${defaultToolGroupsOpen ? "tool-group-inspect" : "tool-group"}:${sessionId}:${block.rows[0].rowId}`}
              >
                {block.rows.map((row, index) => (
                  <ConversationRowView
                    key={row.rowId}
                    row={row}
                    chat={chat}
                    sessionId={sessionId}
                    sessionArtifactFiles={sessionArtifactFiles}
                    streaming={streamingActive && turnRunning}
                    stackPosition={
                      block.rows.length === 1
                        ? "single"
                        : index === 0
                          ? "first"
                          : index === block.rows.length - 1
                            ? "last"
                            : "middle"
                    }
                    onChangeFile={onChangeFile}
                    onOpenTask={onOpenTask}
                    onOpenAgent={onOpenAgent}
                    onOpenToolDiff={onOpenToolDiff}
                    onChangePlan={onChangePlan}
                  />
                ))}
              </ToolGroup>
            );
          })}
            </div>
          </CollapsibleContent>
        </Collapsible>
      ) : null}
      {finalRow && showConclusion ? (
        <div className="timeline-segment-enter mt-3 w-full max-w-[min(960px,100%)]">
          <ConclusionSection
            chat={conclusionChat}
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
      {notice ? (
        <div
          className="timeline-segment-enter mt-3 w-full max-w-[min(960px,100%)] rounded-xl border border-[var(--color-line)] bg-[var(--color-surface)] px-4 py-3 text-sm text-muted-foreground"
          data-turn-outcome={unit.outcome}
        >
          {notice}
        </div>
      ) : null}
    </section>
  );
});
