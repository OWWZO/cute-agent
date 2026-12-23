/**
 * 子智能体面板 / 目录的纯模型：形态枚举 + 文案格式化 + 走时时钟。
 * 与组件分离，避免 react-refresh 只能导出组件的限制。
 */

import { useEffect, useState } from "react";
import { AGENT_STATE_LABELS } from "@/lib/statusLabels";
import type { DockTaskItem } from "@/types/agentRuntime";

/** 面板形态：auto=宽屏展开/窄屏胶囊；panel/mini=用户手动指定 */
export type AgentsPanelVariant = "auto" | "panel" | "mini";

export const AGENTS_PANEL_VARIANT_LABELS: Record<AgentsPanelVariant, string> = {
  auto: "自动",
  panel: "展开面板",
  mini: "收起胶囊",
};

/**
 * 运行中条目每秒走时的时钟；无运行中条目时不建 interval。
 * 每次调用拥有独立的定时器与 `now`；面板和目录同时渲染时不会共享时钟。
 */
export function useNowTicker(active: boolean): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (!active) {
      return;
    }
    const timer = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(timer);
  }, [active]);
  return now;
}

/** ZCode `formatBackgroundTaskElapsedLabel`：分钟以上「已运行 X 分 Y 秒」，否则「已运行 X 秒」 */
export function formatSubAgentElapsed(elapsedMs: number): string {
  const totalSeconds = Math.max(1, Math.floor(elapsedMs / 1000));
  const minutes = Math.floor(totalSeconds / 60);
  const seconds = totalSeconds % 60;
  return minutes > 0
    ? `已运行 ${minutes} 分 ${seconds} 秒`
    : `已运行 ${totalSeconds} 秒`;
}

/** 已结束条目的静态耗时，不再使用会持续增长的「已运行」文案。 */
export function formatSubAgentDuration(elapsedMs: number): string {
  const totalSeconds = Math.max(1, Math.floor(elapsedMs / 1000));
  const minutes = Math.floor(totalSeconds / 60);
  const seconds = totalSeconds % 60;
  return minutes > 0
    ? `耗时 ${minutes} 分 ${seconds} 秒`
    : `耗时 ${totalSeconds} 秒`;
}

/**
 * 名册条目第二行的计时文案。
 *
 * - 运行中：派发时刻到 `now` 的实时累计，由 `useNowTicker` 每秒推进。
 * - 已结束：`startedAt → endedAt` 的最终耗时，是静态值。
 *   不能用 `now - endedAtMs`，那算出来的是「结束之后又过了多久」，会一直增长。
 */
export function resolveSubAgentTimingLabel(
  item: Pick<DockTaskItem, "state" | "startedAtMs" | "endedAtMs">,
  now: number
): string {
  if (item.state === "run") {
    return formatSubAgentElapsed(Math.max(0, now - (item.startedAtMs ?? now)));
  }
  if (item.startedAtMs == null || item.endedAtMs == null) {
    return "";
  }
  return formatSubAgentDuration(
    Math.max(0, item.endedAtMs - item.startedAtMs)
  );
}

/**
 * 目录行的相对时间（对齐 ZCode `formatTaskRelativeTime`）：
 * <1 分「刚刚」、<1 时「X 分」、<1 天「X 小时」、其余「X 天」。
 */
export function formatSubAgentRelativeTime(
  timestampMs: number | undefined,
  now: number
): string {
  if (
    typeof timestampMs !== "number" ||
    !Number.isFinite(timestampMs) ||
    !Number.isFinite(now)
  ) {
    return "";
  }
  const diff = Math.max(0, now - timestampMs);
  const minutes = Math.floor(diff / 60_000);
  if (minutes < 1) {
    return "刚刚";
  }
  if (minutes < 60) {
    return `${minutes} 分`;
  }
  const hours = Math.floor(minutes / 60);
  if (hours < 24) {
    return `${hours} 小时`;
  }
  return `${Math.floor(hours / 24)} 天`;
}

/** 目录行的状态文案（运行中 / 已完成 / 失败） */
export function resolveSubAgentStateLabel(
  state: "run" | "done" | "fail" | "stopped"
): string {
  return AGENT_STATE_LABELS[state];
}

/** token 量级文案：有真实用量才展示，未知/为零返回空串不编造。 */
export function formatSubAgentTokens(totalTokens?: number): string {
  if (typeof totalTokens !== "number" || !Number.isFinite(totalTokens) || totalTokens <= 0) {
    return "";
  }
  if (totalTokens < 1000) {
    return `${Math.round(totalTokens)} token`;
  }
  const kilo = totalTokens / 1000;
  return `${kilo >= 100 ? Math.round(kilo) : kilo.toFixed(1)}k token`;
}

/** 摘要首行：去掉 markdown 标记符号，空摘要返回空串。 */
export function subAgentSummaryFirstLine(summary?: string): string {
  if (!summary) {
    return "";
  }
  const first = summary
    .split(/\r?\n/)
    .map((line) => line.trim())
    .find(Boolean);
  return first ? first.replace(/^[#>*\-\s]+/, "").trim() : "";
}

/**
 * 胶囊/面板计数：待处理与失败不能被「N 运行」藏住。
 * 全结束时回落总数文案。
 */
export function resolveSubAgentsCountLabel(
  items: readonly { state: string; attention?: string }[]
): string {
  const waiting = items.filter((item) => item.attention).length;
  const failed = items.filter((item) => item.state === "fail").length;
  const running = items.filter(
    (item) => item.state === "run" && !item.attention
  ).length;
  const parts = [
    waiting > 0 ? `${waiting} 待处理` : "",
    failed > 0 ? `${failed} 失败` : "",
    running > 0 ? `${running} 运行` : "",
  ].filter(Boolean);
  return parts.length ? parts.join(" · ") : `${items.length} 个智能体`;
}

/** 集群汇总：只统计真实字段，token 只累加有上报的条目。 */
export function resolveClusterTotals(
  items: readonly { state: string; attention?: string; totalTokens?: number }[]
): { running: number; waiting: number; failed: number; done: number; totalTokens: number } {
  return {
    running: items.filter((i) => i.state === "run" && !i.attention).length,
    waiting: items.filter((i) => i.attention).length,
    failed: items.filter((i) => i.state === "fail").length,
    done: items.filter((i) => i.state === "done" || i.state === "stopped").length,
    totalTokens: items.reduce(
      (sum, i) =>
        typeof i.totalTokens === "number" && i.totalTokens > 0
          ? sum + i.totalTokens
          : sum,
      0
    ),
  };
}
