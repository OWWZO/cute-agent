import { RUN_STATUS_LABELS } from "@/lib/statusLabels";

export function sessionStatusLabel(status?: string | null) {
  const value = (status || "").toUpperCase();
  if (value === "PROCESSING") return RUN_STATUS_LABELS.RUNNING;
  if (value === "ERROR") return RUN_STATUS_LABELS.FAILED;
  if (value === "CANCELLED") return RUN_STATUS_LABELS.STOPPED;
  return RUN_STATUS_LABELS[value as keyof typeof RUN_STATUS_LABELS] || value || "未知";
}

export function isActiveSessionStatus(status?: string | null) {
  const value = (status || "").toUpperCase();
  return value === "RUNNING" || value === "PROCESSING";
}

export function sessionStatusTone(status?: string | null) {
  const value = (status || "").toUpperCase();
  if (isActiveSessionStatus(value)) {
    return {
      text: "text-[var(--chat-accent)]",
      dot: "bg-[var(--chat-accent)]",
    };
  }
  if (value === "FAILED" || value === "ERROR") {
    return {
      text: "text-[var(--color-danger)]",
      dot: "bg-[var(--color-danger)]",
    };
  }
  if (
    value === "WAITING_INPUT" ||
    value === "TIMEOUT" ||
    value === "STOPPED" ||
    value === "CANCELLED"
  ) {
    return {
      text: "text-[var(--color-warning)]",
      dot: "bg-[var(--color-warning)]",
    };
  }
  if (value === "SUCCESS" || value === "COMPLETED") {
    return {
      text: "text-[var(--status-success-text)]",
      dot: "bg-[var(--status-success-text)]",
    };
  }
  return {
    text: "text-[var(--chat-text-muted)]",
    dot: "bg-[var(--chat-text-muted)]",
  };
}
