import type { DesktopHitlCardModel } from "./hitlCardModel";

export function desktopCardModelFromTask(
  tool: CHAT.Task
): DesktopHitlCardModel {
  const fields = tool as unknown as Record<string, unknown>;
  const status = String(fields.status || "pending");
  const controlId = String(fields.controlId || tool.messageId || "");
  const pending =
    status === "pending" ||
    status === "waiting" ||
    status === "waiting_input" ||
    status === "running";
  return {
    kind: "desktop_control",
    rowId: String(fields.id || fields.messageId || ""),
    identity: `desktop_control:${controlId}`,
    pending,
    settled: !pending,
    controlId,
    reason: String(fields.reason || ""),
    streamUrl: String(fields.streamUrl || ""),
    status,
    sessionId: String(fields.sessionId || ""),
    done: status === "completed" || tool.isFinal === true,
  };
}
