/** ask-user 行状态 → 工具卡状态。 */
export function askUserRowStatus(
  status: string
): "running" | "ok" | "error" | "suspended" {
  const normalized = status.trim().toLowerCase();
  if (normalized === "running" || normalized === "pending") return "running";
  if (normalized === "failed" || normalized === "error") return "error";
  if (
    normalized === "cancelled" ||
    normalized === "canceled" ||
    normalized === "stopped"
  ) {
    return "suspended";
  }
  return "ok";
}
