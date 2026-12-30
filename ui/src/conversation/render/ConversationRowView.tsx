import { memo, useMemo } from "react";
import { FileText, TerminalSquare } from "lucide-react";

import { CuteUiMarkdown } from "@/components/cuteui/CuteUiMarkdown";
import { ThinkingBlock } from "@/components/Dialogue/ThinkingBlock";
import { DeepSearchPreviewItem } from "@/components/Dialogue/DeepSearchPreviewItem";
import { PlanSection } from "@/components/Dialogue/PlanSection";
import SessionTaskList from "@/components/Dialogue/SessionTaskList";
import { DesktopControlToolCall } from "@/components/Dialogue/tools/DesktopControlToolCall";
import { AskUserToolCall } from "@/components/Dialogue/tools/AskUserToolCall";
import { PlanPreviewCard } from "@/components/Dialogue/tools/PlanPreviewCard";
import { ToolCallView } from "@/components/Dialogue/tools/toolRegistry";
import {
  toHitlCardModel,
  type PlanApprovalHitlCardModel,
} from "./hitlCardModel";
import { toSessionTaskCardModel } from "./sessionTaskCardModel";
import {
  planToolCardModelFromHitl,
  toToolCardModel,
  type ToolCardOpenOptions,
  type ToolCardModel,
} from "./toolCardModel";
import {
  toolPreviewRefFromModel,
  type ToolPreviewRef,
} from "./toolPreviewRef";
import type { OpenToolPreviewHandler } from "@/components/Dialogue/tools/toolPreviewSource";
import { cn } from "@/lib/utils";
import { parseTimestampMs } from "@/lib/workDuration";

import type {
  ConversationRow,
  ConversationSessionState,
} from "../protocol/rows";
import { normalizeTaskFile } from "@/utils/taskArtifacts";

type ConversationRowViewProps = {
  row: ConversationRow;
  sessionId: string;
  sessionArtifactFiles?: CHAT.TFile[];
  streaming?: boolean;
  stackPosition?: "single" | "first" | "middle" | "last";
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
  /** 同一批 `session_tasks` 行，用于算 Todo 增量。 */
  sessionTaskRows?: ConversationRow[];
};

function text(value: unknown): string {
  return typeof value === "string" ? value : "";
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return Boolean(value) && typeof value === "object" && !Array.isArray(value);
}

function ArtifactCard({
  row,
  onChangeFile,
}: {
  row: Extract<ConversationRow, { kind: "artifact" }>;
  onChangeFile?: CHAT.OpenFileHandler;
}) {
  const payload = row.payload;
  // DeepSearch 的报告已经由专用工具卡/章节卡承接；再画一张 artifact 卡
  // 会让同一次调用在对话区出现重复入口。
  if (text(payload.toolName) === "deep_search") {
    return null;
  }
  const path = text(payload.path);
  const title = text(payload.title) || path.split("/").pop() || "产物";
  const size = typeof payload.size === "number" ? payload.size : 0;
  const file = normalizeTaskFile(
    {
      fileName: title,
      displayName: title,
      relativePath: path || undefined,
      previewUrl: text(payload.previewUrl) || undefined,
      downloadUrl: text(payload.downloadUrl) || undefined,
      fileSize: size,
      mimeType: text(payload.mime) || null,
      artifactType: text(payload.mime) || undefined,
    },
    { sessionId: row.sessionId }
  );
  // 没有可解析 URL 的 artifact 行不渲染成可点击卡：
  // 否则用户点开只会看到“引用资源不存在或已失效”。
  if (!file || file.missing || (!file.url && !file.downloadUrl)) {
    return null;
  }
  return (
    <button
      type="button"
      data-conversation-row={row.rowId}
      data-conversation-kind="artifact"
      className="flex w-full items-center gap-2 rounded-xl border border-line bg-surface px-3 py-2 text-left transition-colors hover:bg-surface-sunken"
      onClick={() => onChangeFile?.(file)}
      title={path}
    >
      <FileText className="size-4 shrink-0 text-text-muted" />
      <span className="min-w-0 flex-1 truncate text-ui-sm text-text">
        {file.name}
      </span>
      {path ? (
        <span className="max-w-[45%] truncate text-ui-sm text-text-muted">
          {path}
        </span>
      ) : null}
    </button>
  );
}

function planStepText(step: unknown): string {
  if (isRecord(step)) {
    return text(step.title) || text(step.text) || text(step.content);
  }
  return typeof step === "string" ? step : String(step ?? "");
}

function PlanApprovalTimelineCard({
  hitl,
  onOpenToolCard,
}: {
  hitl: PlanApprovalHitlCardModel;
  onOpenToolCard?: (
    model: ToolCardModel,
    options?: ToolCardOpenOptions
  ) => boolean | void;
}) {
  const markdown = (hitl.editedPlanContent || hitl.planContent).trim();
  if (!markdown) {
    return null;
  }
  const planModel = planToolCardModelFromHitl(hitl);
  return (
    <PlanPreviewCard
      markdown={markdown}
      planFilePath={hitl.planFilePath || undefined}
      onOpenFull={onOpenToolCard ? () => onOpenToolCard(planModel) : undefined}
    />
  );
}

function normalizePlanStepStatus(value: unknown): string | undefined {
  const status = text(value).trim().toLowerCase().replace(/-/g, "_");
  switch (status) {
    case "completed":
    case "done":
    case "success":
      return "completed";
    case "in_progress":
    case "inprogress":
    case "running":
      return "in_progress";
    case "not_started":
    case "pending":
    case "todo":
      return "not_started";
    default:
      return undefined;
  }
}

function planStepStatusOf(step: unknown): string | undefined {
  return isRecord(step) ? normalizePlanStepStatus(step.status) : undefined;
}

/**
 * 组装计划卡模型：优先用后端每步 stepStatus（与 steps 同序），
 * 缺失时才按行状态兜底。旧实现无条件全标 in_progress/completed，
 * 运行中进度恒为 0/N、结束瞬间跳 N/N。
 */
function buildConversationPlan(params: {
  title: string;
  rawSteps: unknown[];
  rawStages?: unknown;
  rawStepStatus?: unknown;
  running: boolean;
}): CHAT.Plan {
  const stages = Array.isArray(params.rawStages) ? params.rawStages : [];
  const statuses = Array.isArray(params.rawStepStatus)
    ? params.rawStepStatus
    : [];
  const steps: string[] = [];
  const stageTexts: string[] = [];
  const stepStatus: string[] = [];
  params.rawSteps.forEach((step, index) => {
    const stepText = planStepText(step);
    const stageText = planStepText(stages[index]);
    if (!stepText && !stageText) {
      return;
    }
    steps.push(stepText || stageText);
    stageTexts.push(stageText || stepText);
    stepStatus.push(
      normalizePlanStepStatus(statuses[index]) ??
        planStepStatusOf(step) ??
        (params.running
          ? steps.length === 1
            ? "in_progress"
            : "not_started"
          : "completed")
    );
  });
  return {
    title: params.title,
    steps,
    stages: stageTexts,
    stepStatus,
  } as unknown as CHAT.Plan;
}

export function conversationPlanFromRow(
  row: Extract<ConversationRow, { kind: "plan" }>
): CHAT.Plan {
  const payload = row.payload;
  return buildConversationPlan({
    title: text(payload.title) || "执行计划",
    rawSteps: Array.isArray(payload.steps) ? payload.steps : [],
    rawStages: payload.stages,
    rawStepStatus: payload.stepStatus,
    running: row.status === "RUNNING",
  });
}

/**
 * 会话级 state 里的计划与行投影同源，但刷新时不必再扫全部行找最后一条 plan。
 * `steps` 仍走同一套 planStepText，避免 state 和行渲染出两种步骤文案。
 */
export function conversationPlanFromState(
  plan: ConversationSessionState["plan"] | undefined
): CHAT.Plan | undefined {
  if (!plan) {
    return undefined;
  }
  return buildConversationPlan({
    title: plan.title || "执行计划",
    rawSteps: plan.steps,
    running: plan.status === "RUNNING",
  });
}

export const ConversationRowView = memo(function ConversationRowView({
  row,
  sessionId,
  sessionArtifactFiles,
  streaming = false,
  stackPosition = "single",
  onChangeFile,
  onOpenToolCard,
  onOpenAgent,
  onOpenToolDiff,
  sessionTaskRows,
}: ConversationRowViewProps) {
  const toolCardModel = useMemo(
    () =>
      row.kind === "toolCall" || row.kind === "subagent"
        ? toToolCardModel(row)
        : null,
    [row]
  );
  const previewRef = useMemo(
    () => (toolCardModel ? toolPreviewRefFromModel(toolCardModel) : null),
    [toolCardModel]
  );

  if (row.kind === "assistantText") {
    const content = text(row.payload?.text);
    if (!content) {
      return null;
    }
    const final = row.payload?.phase === "final";
    if (!final) {
      return (
        <div
          className="timeline-assistant-reply mt-0.5 mb-2 w-full max-w-[94%] px-1"
          data-conversation-row={row.rowId}
        >
          <CuteUiMarkdown
            content={content}
            streaming={streaming}
            artifactFiles={sessionArtifactFiles}
            className="chat-markdown cute-markdown"
            sessionId={sessionId}
            messageId={row.assistantResponseId ?? row.rowId}
            repairId={row.runId || row.assistantResponseId || row.rowId}
          />
        </div>
      );
    }
    return (
      <div
        className={cn(
          "w-full",
          final &&
            "rounded-xl border border-line bg-surface px-4 py-3"
        )}
        data-conversation-row={row.rowId}
      >
        <CuteUiMarkdown
          content={content}
          streaming={streaming}
          artifactFiles={sessionArtifactFiles}
          sessionId={sessionId}
          messageId={row.assistantResponseId ?? row.rowId}
          repairId={row.runId || row.assistantResponseId || row.rowId}
        />
      </div>
    );
  }

  if (row.kind === "reasoning") {
    const content = text(row.payload?.text);
    if (!content) {
      return null;
    }
    return (
      <div className="w-full py-0.5" data-conversation-row={row.rowId}>
        <ThinkingBlock
          text={content}
          streaming={streaming && row.status === "RUNNING"}
          durationMs={(() => {
            const start = parseTimestampMs(row.createdAt);
            const end = parseTimestampMs(row.updatedAt);
            return start !== undefined && end !== undefined && end > start
              ? end - start
              : undefined;
          })()}
          autoCollapseOnStreamEnd={row.status !== "RUNNING"}
        />
      </div>
    );
  }

  // SUBAGENT 行只有带派发身份（toolCallId / childSessionId）才是可下钻的
  // Agent 卡；progress 心跳或损坏行不能变成一张点不开的“幽灵派发卡”。
  if (
    row.kind === "subagent" &&
    !text(row.payload?.childSessionId) &&
    !text(row.payload?.toolCallId)
  ) {
    return null;
  }

  if (
    (row.kind === "toolCall" || row.kind === "subagent") &&
    toolCardModel &&
    previewRef
  ) {
    if (toolCardModel.presentation.kind === "deep_search") {
      return (
        <div className="py-0.5" data-conversation-row={row.rowId}>
          <DeepSearchPreviewItem
            view={toolCardModel.presentation.view}
            rowId={toolCardModel.rowId}
            running={streaming}
            onOpen={() => onOpenToolCard?.(toolCardModel)}
            onOpenChapter={(chapterId, chapterTitle) =>
              onOpenToolCard?.(toolCardModel, { chapterId, chapterTitle })
            }
            animateEntrance={false}
          />
        </div>
      );
    }
    return (
      <ToolCallView
        model={toolCardModel}
        previewRef={previewRef}
        stackPosition={stackPosition}
        sessionId={sessionId}
        streaming={streaming && row.status === "RUNNING"}
        onOpenWorkspace={
          onOpenToolCard ? () => onOpenToolCard(toolCardModel) : undefined
        }
        onOpenFile={onChangeFile}
        onOpenToolDiff={onOpenToolDiff}
        onOpenAgent={onOpenAgent}
      />
    );
  }

  if (
    row.kind === "systemNotice" &&
    row.payload.messageType === "session_tasks"
  ) {
    const model = toSessionTaskCardModel(row, sessionTaskRows);
    if (!model) {
      return null;
    }
    return (
      <div className="py-0.5" data-conversation-row={row.rowId}>
        <SessionTaskList model={model} />
      </div>
    );
  }

  if (row.kind === "artifact") {
    if (row.payload?.fileListOnly === true) {
      return null;
    }
    return <ArtifactCard row={row} onChangeFile={onChangeFile} />;
  }

  if (row.kind === "plan") {
    return (
      <div className="mb-3 w-full" data-conversation-row={row.rowId}>
        <PlanSection
          plan={conversationPlanFromRow(row)}
          staticSnapshot={row.status !== "RUNNING"}
        />
      </div>
    );
  }

  if (row.kind === "hitl") {
    const hitl = toHitlCardModel(row);
    return (
      <div className="py-0.5" data-conversation-row={row.rowId}>
        {hitl.kind === "plan_approval" ? (
          <PlanApprovalTimelineCard
            hitl={hitl}
            onOpenToolCard={onOpenToolCard}
          />
        ) : hitl.kind === "desktop_control" ? (
          <DesktopControlToolCall
            model={hitl}
            stackPosition={stackPosition}
          />
        ) : (
          <AskUserToolCall model={hitl} />
        )}
      </div>
    );
  }

  if (row.kind === "systemNotice") {
    return (
      <div className="flex items-start gap-2 text-ui-sm text-text-muted">
        <TerminalSquare className="mt-0.5 size-3.5 shrink-0" />
        <span className="whitespace-pre-wrap">
          {text(row.payload?.message) || "系统提示"}
        </span>
      </div>
    );
  }

  return null;
});
