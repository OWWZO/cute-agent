import { RUN_STATUS_LABELS } from "@/lib/statusLabels";

export function sessionStatusLabel(status?: string | null) {
  const value = (status || "").toUpperCase();
  if (value === "PROCESSING") return RUN_STATUS_LABELS.RUNNING;
  if (value === "ERROR") return RUN_STATUS_LABELS.FAILED;
  if (value === "CANCELLED") return RUN_STATUS_LABELS.STOPPED;
  return RUN_STATUS_LABELS[value as keyof typeof RUN_STATUS_LABELS] || value || "未知";
}

export function sessionDisplayLabel(status?: string | null, latestErrorCode?: string | null) {
  if ((status || "").toUpperCase() === "STOPPED" && latestErrorCode === "SERVER_RESTART") {
    return "服务重启中断";
  }
  return sessionStatusLabel(status);
}

export function runDisplayStatus(
  status?: string | null,
  latestErrorCode?: string | null,
  latestFailureStage?: string | null
) {
  const runStatus = (status || "").toUpperCase();
  if (runStatus === "STOPPED") {
    if (latestErrorCode === "SERVER_RESTART") return "服务重启中断";
    return RUN_STATUS_LABELS.STOPPED;
  }
  if (runStatus === "TIMEOUT") {
    if (latestFailureStage === "BEFORE_FIRST_TOKEN") return "模型未响应";
    if (latestFailureStage === "AFTER_FIRST_TOKEN") return "回复中断";
    return RUN_STATUS_LABELS.TIMEOUT;
  }
  if (runStatus === "FAILED" && latestErrorCode === "SERVER_ERROR") {
    return "模型服务错误";
  }
  if (runStatus === "SUCCESS" || runStatus === "COMPLETED") {
    return RUN_STATUS_LABELS.COMPLETED;
  }
  return sessionStatusLabel(status);
}

export function isActiveSessionStatus(status?: string | null) {
  const value = (status || "").toUpperCase();
  return value === "RUNNING" || value === "PROCESSING";
}

export function sessionStatusTone(status?: string | null) {
  const value = (status || "").toUpperCase();
  if (isActiveSessionStatus(value)) {
    return {
      text: "text-[var(--apple-accent)]",
      dot: "bg-[var(--apple-accent)]",
    };
  }
  if (value === "FAILED" || value === "ERROR") {
    return {
      text: "text-[var(--apple-danger)]",
      dot: "bg-[var(--apple-danger)]",
    };
  }
  if (
    value === "WAITING_INPUT" ||
    value === "TIMEOUT" ||
    value === "STOPPED" ||
    value === "CANCELLED"
  ) {
    return {
      text: "text-[var(--apple-warning)]",
      dot: "bg-[var(--apple-warning)]",
    };
  }
  if (value === "SUCCESS" || value === "COMPLETED") {
    return {
      text: "text-[var(--apple-status-success-text)]",
      dot: "bg-[var(--apple-status-success-text)]",
    };
  }
  return {
    text: "text-[var(--apple-label-3)]",
    dot: "bg-[var(--apple-label-3)]",
  };
}
