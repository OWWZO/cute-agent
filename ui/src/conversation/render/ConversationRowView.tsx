import { memo, useMemo } from "react";
import { FileText, TerminalSquare } from "lucide-react";

import { OpenUiMarkdown } from "@/components/openui/OpenUiMarkdown";
import { ThinkingBlock } from "@/components/Dialogue/ThinkingBlock";
import { DeepSearchPreviewItem, ToolItem } from "@/components/Dialogue/Timeline";
import { PlanSection } from "@/components/Dialogue/PlanSection";
import SessionTaskList from "@/components/Dialogue/SessionTaskList";
import DesktopControlCard from "@/components/Dialogue/DesktopControlCard";
import PlanApprovalCard from "@/components/Dialogue/PlanApprovalCard";
import { AskUserToolCall } from "@/components/Dialogue/tools/AskUserToolCall";
import { ToolCallView } from "@/components/Dialogue/tools/toolRegistry";
import { toHitlCardModel } from "./hitlCardModel";
import { toSessionTaskCardModel } from "./sessionTaskCardModel";
import {
  toToolCardModelFromTask,
  type ToolCardModel,
} from "./toolCardModel";
import {
  toolPreviewRefFromModel,
  type ToolPreviewRef,
} from "./toolPreviewRef";
import type { OpenToolPreviewHandler } from "@/components/Dialogue/tools/toolPreviewSource";
import { cn } from "@/lib/utils";

import type {
  ConversationRow,
  ConversationSessionState,
} from "../protocol/rows";
import { toConversationToolTask } from "./conversationToolTask";
import { normalizeTaskFile } from "@/utils/taskArtifacts";

type ConversationRowViewProps = {
  row: ConversationRow;
  chat: CHAT.SessionTurnSummary;
  sessionId: string;
  sessionArtifactFiles?: CHAT.TFile[];
  streaming?: boolean;
  stackPosition?: "single" | "first" | "middle" | "last";
  onChangeFile?: CHAT.OpenFileHandler;
  onOpenTask?: (task: CHAT.Task, chat: CHAT.SessionTurnSummary) => void;
  onOpenAgent?: (
    ref: ToolPreviewRef,
    chat: CHAT.SessionTurnSummary,
    model: ToolCardModel
  ) => void;
  onOpenToolDiff?: OpenToolPreviewHandler;
  onChangePlan?: () => void;
};

function text(value: unknown): string {
  return typeof value === "string" ? value : "";
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return Boolean(value) && typeof value === "object" && !Array.isArray(value);
}

function ArtifactCard({
  row,
  chat,
  onChangeFile,
}: {
  row: Extract<ConversationRow, { kind: "artifact" }>;
  chat: CHAT.SessionTurnSummary;
  onChangeFile?: CHAT.OpenFileHandler;
}) {
  const payload = row.payload;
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
      className="flex w-full items-center gap-2 rounded-xl border border-[var(--color-line)] bg-[var(--color-surface)] px-3 py-2 text-left transition-colors hover:bg-[var(--color-surface-sunken)]"
      onClick={() => onChangeFile?.(file, chat)}
      title={path}
    >
      <FileText className="size-4 shrink-0 text-[var(--color-text-muted)]" />
      <span className="min-w-0 flex-1 truncate text-ui-sm text-[var(--color-text)]">
        {file.name}
      </span>
      {path ? (
        <span className="max-w-[45%] truncate text-ui-xs text-[var(--color-text-faint)]">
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

export function conversationPlanFromRow(
  row: Extract<ConversationRow, { kind: "plan" }>
): CHAT.Plan {
  const payload = row.payload;
  const steps = Array.isArray(payload.steps)
    ? payload.steps.map(planStepText).filter(Boolean)
    : [];
  return {
    title: text(payload.title) || "执行计划",
    steps,
    stages: steps,
    stepStatus: steps.map(() =>
      row.status === "RUNNING" ? "in_progress" : "completed"
    ),
  } as unknown as CHAT.Plan;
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
  const steps = plan.steps.map(planStepText).filter(Boolean);
  return {
    title: plan.title || "执行计划",
    steps,
    stages: steps,
    stepStatus: steps.map(() =>
      plan.status === "RUNNING" ? "in_progress" : "completed"
    ),
  } as unknown as CHAT.Plan;
}

export const ConversationRowView = memo(function ConversationRowView({
  row,
  chat,
  sessionId,
  sessionArtifactFiles,
  streaming = false,
  stackPosition = "single",
  onChangeFile,
  onOpenTask,
  onOpenAgent,
  onOpenToolDiff,
  onChangePlan,
}: ConversationRowViewProps) {
  const tool = useMemo(
    () => {
      if (row.kind === "toolCall" || row.kind === "subagent") {
        return toConversationToolTask(row);
      }
      if (
        row.kind === "systemNotice" &&
        row.payload.messageType === "session_tasks"
      ) {
        return toConversationToolTask(row);
      }
      return null;
    },
    [row]
  );
  const toolCardModel = useMemo(
    () =>
      tool && (row.kind === "toolCall" || row.kind === "subagent")
        ? toToolCardModelFromTask(tool)
        : null,
    [row, tool]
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
          <OpenUiMarkdown
            content={content}
            streaming={streaming && row.status === "RUNNING"}
            className="chat-markdown kimi-md"
            sessionId={sessionId}
            messageId={row.assistantResponseId ?? row.rowId}
          />
        </div>
      );
    }
    return (
      <div
        className={cn(
          "w-full",
          final &&
            "rounded-2xl border border-[var(--color-line)] bg-[var(--color-surface)] px-4 py-3"
        )}
        data-conversation-row={row.rowId}
      >
        <OpenUiMarkdown
          content={content}
          streaming={streaming && row.status === "RUNNING"}
          artifactFiles={sessionArtifactFiles}
          sessionId={sessionId}
          messageId={row.assistantResponseId ?? row.rowId}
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
    tool &&
    toolCardModel &&
    previewRef
  ) {
    if (toolCardModel.presentation.kind === "deep_search") {
      return (
        <div className="py-0.5" data-conversation-row={row.rowId}>
          <DeepSearchPreviewItem
            view={toolCardModel.presentation.view}
            previewTask={tool}
            rowId={toolCardModel.rowId}
            chat={chat}
            changeActiveChat={(task, targetChat) =>
              onOpenTask?.(task, targetChat)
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
        legacyTask={tool}
        chat={chat}
        stackPosition={stackPosition}
        streaming={streaming && row.status === "RUNNING"}
        changeActiveChat={(task) => onOpenTask?.(task, chat)}
        changeFile={onChangeFile}
        changePlan={onChangePlan}
        onOpenToolDiff={onOpenToolDiff}
        onOpenAgent={onOpenAgent}
      />
    );
  }

  if (row.kind === "systemNotice" && tool) {
    if (row.payload.messageType === "session_tasks") {
      const model = toSessionTaskCardModel(row, chat);
      if (!model) {
        return null;
      }
      return (
        <div className="py-0.5" data-conversation-row={row.rowId}>
          <SessionTaskList model={model} />
        </div>
      );
    }
    return (
      <div className="py-0.5" data-conversation-row={row.rowId}>
        <ToolItem
          tool={tool}
          chat={chat}
          changeActiveChat={(task, targetChat) =>
            onOpenTask?.(task, targetChat)
          }
          changeFile={onChangeFile}
          changePlan={onChangePlan}
        />
      </div>
    );
  }

  if (row.kind === "artifact") {
    if (row.payload?.fileListOnly === true) {
      return null;
    }
    return <ArtifactCard row={row} chat={chat} onChangeFile={onChangeFile} />;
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
          <PlanApprovalCard model={hitl} />
        ) : hitl.kind === "desktop_control" ? (
          <DesktopControlCard model={hitl} />
        ) : (
          <AskUserToolCall model={hitl} />
        )}
      </div>
    );
  }

  if (row.kind === "systemNotice") {
    return (
      <div className="flex items-start gap-2 text-ui-sm text-[var(--color-text-faint)]">
        <TerminalSquare className="mt-0.5 size-3.5 shrink-0" />
        <span className="whitespace-pre-wrap">
          {text(row.payload?.message) || "系统提示"}
        </span>
      </div>
    );
  }

  return null;
});
