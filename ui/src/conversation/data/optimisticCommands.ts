/**
 * 已上行、未对账的命令。
 *
 * 只负责“用户已经提交了什么”这一条线索，不生成任何模型事实。
 * 快照里出现同一 runId / turnId 后立即回收；sourceCommandId 是可选扩展身份。
 */

import {
  CONVERSATION_PROTOCOL_VERSION,
  type ConversationRow,
  type ConversationSessionState,
  type UserInputPayload,
} from "../protocol/rows";

export type OptimisticCommand = {
  commandId: string;
  requestId: string;
  sessionId: string;
  text: string;
  createdAt: number;
  interrupted: boolean;
};

function commandIdOf(row: ConversationRow): string | null {
  if (row.kind !== "userInput") {
    return null;
  }
  const value = (row.payload as UserInputPayload).sourceCommandId;
  return typeof value === "string" && value ? value : null;
}

/**
 * 服务端一旦以任一行身份确认了这条命令，就不再需要本地占位：
 * - userInput 行带 sourceCommandId（可选扩展）；
 * - 队列项 clientMessageId 就是提交时的 requestId。
 */
export function reconcileOptimisticCommands(
  commands: Record<string, OptimisticCommand>,
  sessionId: string,
  rows: Iterable<ConversationRow>,
  sessionState: ConversationSessionState | null
): Record<string, OptimisticCommand> {
  const pending = Object.values(commands).filter(
    (command) => command.sessionId === sessionId
  );
  if (!pending.length) {
    return commands;
  }
  const acknowledged = new Set<string>();
  for (const row of rows) {
    if (row.sessionId !== sessionId) {
      continue;
    }
    const commandId = commandIdOf(row);
    if (commandId) {
      acknowledged.add(commandId);
    }
    if (row.turnId) {
      acknowledged.add(row.turnId);
    }
    if (row.runId) {
      acknowledged.add(row.runId);
    }
  }
  for (const item of sessionState?.queue.items ?? []) {
    if (item.clientMessageId) {
      acknowledged.add(item.clientMessageId);
    }
    if (item.itemId) {
      acknowledged.add(item.itemId);
    }
  }
  let changed = false;
  const next: Record<string, OptimisticCommand> = { ...commands };
  for (const command of pending) {
    if (
      acknowledged.has(command.commandId) ||
      acknowledged.has(command.requestId)
    ) {
      delete next[command.commandId];
      changed = true;
    }
  }
  return changed ? next : commands;
}

function titleOf(text: string): string {
  const normalized = text.replace(/\s+/g, " ").trim();
  return normalized.length > 40 ? `${normalized.slice(0, 40)}…` : normalized;
}

/**
 * 把未对账命令画成“临时轮次”。
 *
 * 行身份固定由 requestId 派生，停止后只改状态，不换行、不换轮，
 * 避免服务端快照到达时出现两条同文案的用户消息。
 */
export function buildOptimisticRows(
  commands: OptimisticCommand[],
  existingRows: ConversationRow[],
  sessionId: string
): ConversationRow[] {
  if (!commands.length) {
    return [];
  }
  const maxOrderKey = existingRows.reduce(
    (max, row) => Math.max(max, row.orderKey),
    0
  );
  const rows: ConversationRow[] = [];
  commands
    .slice()
    .sort((left, right) => left.createdAt - right.createdAt)
    .forEach((command, index) => {
      const base = maxOrderKey + 1 + index * 2;
      const timestamp = new Date(command.createdAt).toISOString();
      const status = command.interrupted ? "CANCELLED" : "RUNNING";
      const outcome = command.interrupted ? "stopped" : "running";
      const turnId = command.requestId;
      rows.push({
        protocolVersion: CONVERSATION_PROTOCOL_VERSION,
        rowId: `turn:${turnId}:header`,
        entityId: `turn:${turnId}:header`,
        sessionId,
        runId: command.requestId,
        turnId,
        status,
        orderKey: base,
        createdAt: timestamp,
        updatedAt: timestamp,
        kind: "turnHeader",
        payload: {
          title: titleOf(command.text),
          startedAt: timestamp,
          endedAt: command.interrupted ? timestamp : undefined,
          state: status,
          status,
          runOutcome: outcome,
          closed: command.interrupted,
          conclusionRowId: null,
          runKind: "user",
          runIds: [command.requestId],
          toolCount: 0,
          stepCount: 0,
          hasTrajectory: false,
          hasToolFailure: false,
          workSegments: [
            {
              runId: command.requestId,
              state: status,
              startedAt: timestamp,
              endedAt: command.interrupted ? timestamp : undefined,
            },
          ],
        },
      } satisfies ConversationRow);
      rows.push({
        protocolVersion: CONVERSATION_PROTOCOL_VERSION,
        rowId: `turn:${turnId}`,
        entityId: `turn:${turnId}`,
        sessionId,
        runId: command.requestId,
        turnId,
        status: "COMPLETED",
        orderKey: base + 1,
        createdAt: timestamp,
        updatedAt: timestamp,
        kind: "userInput",
        payload: {
          text: command.text,
          attachments: [],
          accepted: true,
          sourceCommandId: command.commandId,
          provisional: true,
        },
      } satisfies ConversationRow);
    });
  return rows;
}
