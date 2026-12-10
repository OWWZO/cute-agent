import { memo, useMemo } from "react";
import { FileText, TerminalSquare } from "lucide-react";

import { OpenUiMarkdown } from "@/components/openui/OpenUiMarkdown";
import { ThinkingBlock } from "@/components/Dialogue/ThinkingBlock";
import { DeepSearchPreviewItem, ToolItem } from "@/components/Dialogue/Timeline";
import { PlanSection } from "@/components/Dialogue/PlanSection";
import { ToolCallView } from "@/components/Dialogue/tools/toolRegistry";
import type { OpenToolPreviewHandler } from "@/components/Dialogue/tools/toolPreviewSource";
import { cn } from "@/lib/utils";

import type {
  ConversationRow,
  ConversationSessionState,
} from "../protocol/rows";
import {
  toConversationHitlTask,
  toConversationToolTask,
} from "./conversationToolTask";

type ConversationRowViewProps = {
  row: ConversationRow;
  chat: CHAT.ChatItem;
  sessionId: string;
  sessionArtifactFiles?: CHAT.TFile[];
  streaming?: boolean;
  stackPosition?: "single" | "first" | "middle" | "last";
  onChangeFile?: CHAT.OpenFileHandler;
  onOpenTask?: (task: CHAT.Task, chat: CHAT.ChatItem) => void;
  onOpenAgent?: (task: CHAT.Task, chat: CHAT.ChatItem) => void;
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
  row: ConversationRow;
  chat: CHAT.ChatItem;
  onChangeFile?: CHAT.OpenFileHandler;
}) {
  const payload = row.payload ?? {};
  const path = text(payload.path);
  const title = text(payload.title) || path.split("/").pop() || "产物";
  const size = typeof payload.size === "number" ? payload.size : 0;
  const file: CHAT.TFile = {
    name: title,
    url: text(payload.downloadUrl) || text(payload.previewUrl),
    type: text(payload.mime),
    size,
    relativePath: path || undefined,
    previewUrl: text(payload.previewUrl) || undefined,
    downloadUrl: text(payload.downloadUrl) || undefined,
    mimeType: text(payload.mime) || null,
  };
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
        {title}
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

export function conversationPlanFromRow(row: ConversationRow): CHAT.Plan {
  const payload = row.payload ?? {};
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
    () =>
      row.kind === "toolCall" ||
      row.kind === "subagent" ||
      (row.kind === "systemNotice" && row.payload?.messageType === "session_tasks")
        ? toConversationToolTask(row)
        : null,
    [row]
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

  if ((row.kind === "toolCall" || row.kind === "subagent") && tool) {
    if (row.payload?.messageType === "deep_search") {
      return (
        <div className="py-0.5" data-conversation-row={row.rowId}>
          <DeepSearchPreviewItem
            tool={tool}
            chat={chat}
            changeActiveChat={(task, targetChat) =>
              (onOpenTask ?? onOpenAgent)?.(task, targetChat)
            }
            animateEntrance={false}
          />
        </div>
      );
    }
    if (row.payload?.messageType === "browser") {
      return (
        <div className="py-0.5" data-conversation-row={row.rowId}>
          <ToolItem
            tool={tool}
            chat={chat}
            changeActiveChat={(task, targetChat) =>
              (onOpenTask ?? onOpenAgent)?.(task, targetChat)
            }
            changeFile={onChangeFile}
            changePlan={onChangePlan}
          />
        </div>
      );
    }
    return (
      <ToolCallView
        tool={tool}
        chat={chat}
        stackPosition={stackPosition}
        streaming={streaming && row.status === "RUNNING"}
        changeActiveChat={(task) => onOpenAgent?.(task, chat)}
        changeFile={onChangeFile}
        changePlan={onChangePlan}
        onOpenToolDiff={onOpenToolDiff}
        onOpenAgent={onOpenAgent}
      />
    );
  }

  if (row.kind === "systemNotice" && tool) {
    return (
      <div className="py-0.5" data-conversation-row={row.rowId}>
        <ToolItem
          tool={tool}
          chat={chat}
          changeActiveChat={(task, targetChat) =>
            onOpenAgent?.(task, targetChat)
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
    return (
      <div className="py-0.5" data-conversation-row={row.rowId}>
        <ToolItem
          tool={toConversationHitlTask(row)}
          chat={chat}
          changeActiveChat={(task, targetChat) =>
            onOpenAgent?.(task, targetChat)
          }
          changePlan={onChangePlan}
          changeFile={onChangeFile}
          onOpenToolDiff={onOpenToolDiff}
          onOpenAgent={onOpenAgent}
        />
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
