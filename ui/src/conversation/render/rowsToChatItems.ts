import { buildSessionFileManifestTask } from "@/components/ActionView/workspaceFiles";

import type { ConversationRow, ConversationRowStatus } from "../protocol/rows";
import type { TurnRenderUnit } from "./buildTurnRenderUnits";
import { conclusionTask } from "./ConversationTurnView";
import { conversationPlanFromRow } from "./ConversationRowView";
import {
  toConversationHitlTask,
  toConversationToolTask,
} from "./conversationToolTask";
import { finalAssistantRow, isMissingAnswerText } from "./finalAssistantRow";

function text(value: unknown): string {
  return typeof value === "string" ? value : "";
}

function runStatus(status: ConversationRowStatus): CHAT.RunStatus {
  switch (status) {
    case "RUNNING":
      return "RUNNING" as CHAT.RunStatus;
    case "WAITING_INPUT":
      return "WAITING_INPUT" as CHAT.RunStatus;
    case "FAILED":
      return "FAILED" as CHAT.RunStatus;
    case "CANCELLED":
      return "STOPPED" as CHAT.RunStatus;
    default:
      return "SUCCESS" as CHAT.RunStatus;
  }
}

function artifactRowToTask(
  row: Extract<ConversationRow, { kind: "artifact" }>
): CHAT.Task | null {
  const payload = row.payload;
  if (payload.fileListOnly === true) {
    return null;
  }
  const path = text(payload.path);
  const name = text(payload.title) || path.split("/").pop() || "产物";
  const previewUrl = text(payload.previewUrl);
  const downloadUrl = text(payload.downloadUrl);
  // 没有可解析 URL 的 artifact 行不进入任务树；否则文件侧栏/预览会拿到
  // 一个永远打不开的死文件。
  if (!previewUrl && !downloadUrl) {
    return null;
  }
  return buildSessionFileManifestTask(
    [
      {
        name,
        url: downloadUrl || previewUrl,
        type: text(payload.mime),
        size: typeof payload.size === "number" ? payload.size : 0,
        relativePath: path || undefined,
        previewUrl: previewUrl || undefined,
        downloadUrl: downloadUrl || undefined,
        mimeType: text(payload.mime) || null,
      },
    ],
    row.createdAt
  ) as CHAT.Task | null;
}

function rowToTask(row: ConversationRow): CHAT.Task | null {
  if (row.kind === "toolCall" || row.kind === "subagent") {
    return toConversationToolTask(row);
  }
  if (
    row.kind === "systemNotice" &&
    row.payload.messageType === "session_tasks"
  ) {
    return toConversationToolTask(row);
  }
  if (row.kind === "hitl") {
    return toConversationHitlTask(row);
  }
  if (row.kind === "artifact") {
    return artifactRowToTask(row);
  }
  return null;
}

/**
 * canonical 行 → 非展示消费者使用的轮次摘要。
 *
 * <p>名册、Agent tab、工作区文件、任务预览只需要“这一轮有哪些任务”，不负责
 * 画时间线。这里直接由 canonical 行生成 `tasks`，不再有任何派生层
 * 事件事实层重建，也不再伪造一个完整的 `CHAT.ChatItem`。</p>
 */
export function conversationUnitsToTurnSummaries(
  units: TurnRenderUnit[],
  sessionId: string
): CHAT.SessionTurnSummary[] {
  return units.map((unit) => {
    const tasks: CHAT.Task[] = [];
    const byToolCallId = new Map<string, CHAT.Task>();
    for (const row of unit.rows) {
      const task = rowToTask(row);
      if (!task) {
        continue;
      }
      const identity = String(
        (task as { toolCallId?: string }).toolCallId ||
          task.messageId ||
          task.id ||
          ""
      );
      const parentId = row.parentRowId
        ? row.parentRowId.replace(/^tool:/, "")
        : "";
      const parent = parentId ? byToolCallId.get(parentId) : undefined;
      if (parent) {
        parent.children = [...(parent.children || []), task];
      } else {
        tasks.push(task);
      }
      if (identity) {
        byToolCallId.set(identity, task);
      }
    }

    const finalRow = finalAssistantRow(unit);
    const hideOutcomeText =
      Boolean(finalRow) &&
      (unit.outcome === "stopped" || unit.outcome === "incomplete") &&
      isMissingAnswerText(
        finalRow?.kind === "assistantText" ? finalRow.payload.text : undefined
      );
    return {
      sessionId,
      requestId: unit.runId,
      query: text(
        unit.userInput?.kind === "userInput"
          ? unit.userInput.payload.text
          : undefined
      ),
      files: [],
      forceStop: false,
      tasks: tasks.length ? [tasks] : [],
      multiAgent: { tasks: [] },
      loading: unit.status === "RUNNING",
      conclusion:
        finalRow && !hideOutcomeText ? conclusionTask(finalRow) : undefined,
      startedAt: unit.startedAt,
      replayLoaded: true,
      replayAvailable: true,
      timelineProjected: true,
      metrics: { status: runStatus(unit.status) },
    };
  });
}

/** canonical 行 → 工作区/文件/HITL 消费的扁平任务列表。 */
export function conversationUnitsToTaskList(
  units: TurnRenderUnit[]
): CHAT.Task[] {
  const tasks: CHAT.Task[] = [];
  for (const unit of units) {
    for (const row of unit.rows) {
      const task = rowToTask(row);
      if (!task) {
        continue;
      }
      const children = task.children || [];
      if (children.length) {
        tasks.push(...children);
      } else {
        tasks.push(task);
      }
    }
  }
  return tasks;
}

/** canonical 行 → 最近一条计划；没有计划行时返回 undefined。 */
export function conversationUnitsToPlan(
  units: TurnRenderUnit[]
): CHAT.Plan | undefined {
  for (let unitIndex = units.length - 1; unitIndex >= 0; unitIndex -= 1) {
    const rows = units[unitIndex].rows;
    for (let rowIndex = rows.length - 1; rowIndex >= 0; rowIndex -= 1) {
      const row = rows[rowIndex];
      if (row.kind === "plan") {
        return conversationPlanFromRow(row);
      }
    }
  }
  return undefined;
}
