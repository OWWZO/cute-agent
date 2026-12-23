import { useEffect, useMemo, useState, type FC } from "react";
import { formatWorkDuration, parseTimestampMs } from "@/lib/workDuration";
import { TriDotMark, type TriDotPhase } from "@/components/ui/TriDotMark";

export type TurnStageRow = {
  kind: string;
  status?: string;
  /** 工具名（toolCall 行真实 payload），有才展示。 */
  toolName?: string;
  /** 子 Agent 名称/描述（subagent 行真实 payload），有才展示。 */
  agentLabel?: string;
  updatedAt?: string;
};

/**
 * 阶段文案从真实行状态推导，不假轮换、不编百分比：
 * 等待确认 > 子 Agent > 并行/单个工具（带真实工具名）> 思考 > 生成回复。
 * 已完成步数只数真实终态工具行。
 */
export function resolveTurnStageLabel(options: {
  rows: readonly TurnStageRow[];
  status?: string;
  conclusionStreaming?: boolean;
}): string {
  if (options.status === "WAITING_INPUT") return "等待输入";
  const running = options.rows.filter(
    (row) => (row.status || "").toUpperCase() === "RUNNING"
  );
  const doneTools = options.rows.filter(
    (row) =>
      row.kind === "toolCall" &&
      ["SUCCESS", "COMPLETED", "FAILED", "ERROR"].includes(
        (row.status || "").toUpperCase()
      )
  ).length;
  const doneSuffix = doneTools > 0 ? `（已完成 ${doneTools} 步）` : "";
  if (running.some((row) => row.kind === "hitl")) return "等待确认";
  const runningAgents = running.filter((row) => row.kind === "subagent");
  if (runningAgents.length > 1) {
    return `${runningAgents.length} 个子 Agent 运行中${doneSuffix}`;
  }
  if (runningAgents.length === 1) {
    const label = runningAgents[0].agentLabel?.trim();
    return label
      ? `子 Agent 运行中 · ${label}${doneSuffix}`
      : `子 Agent 运行中${doneSuffix}`;
  }
  const runningTools = running.filter((row) => row.kind === "toolCall");
  if (runningTools.length > 1) {
    return `${runningTools.length} 个工具并行中${doneSuffix}`;
  }
  if (runningTools.length === 1) {
    const name = runningTools[0].toolName?.trim();
    return name ? `正在运行 ${name}${doneSuffix}` : `调用工具中${doneSuffix}`;
  }
  if (running.some((row) => row.kind === "reasoning")) {
    return `思考中${doneSuffix}`;
  }
  if (options.conclusionStreaming) return "生成回复中";
  return "工作中";
}

/** 规划类工具：运行中即「规划成列」，与普通执行路径区分。 */
const PLANNING_TOOL_NAMES: ReadonlySet<string> = new Set([
  "todo_write",
  "enter_plan_mode",
  "exit_plan_mode",
]);

/**
 * 三圆点队形阶段，与 resolveTurnStageLabel 同源推导（同一批真实行）：
 * 等待 > 协作（子 Agent）> 规划（todo/计划工具）> 执行（工具/生成回复）
 * > 思考 > 连接（尚无任何事件行）。不假轮换，队形只随真实事件变形。
 */
export function resolveTurnPhase(options: {
  rows: readonly TurnStageRow[];
  status?: string;
  conclusionStreaming?: boolean;
}): TriDotPhase {
  if (options.status === "WAITING_INPUT") return "waiting";
  const running = options.rows.filter(
    (row) => (row.status || "").toUpperCase() === "RUNNING"
  );
  if (running.some((row) => row.kind === "hitl")) return "waiting";
  if (running.some((row) => row.kind === "subagent")) return "collaborating";
  const runningTools = running.filter((row) => row.kind === "toolCall");
  if (
    runningTools.some((row) =>
      PLANNING_TOOL_NAMES.has((row.toolName || "").trim())
    )
  ) {
    return "planning";
  }
  if (runningTools.length > 0) return "executing";
  if (running.some((row) => row.kind === "reasoning")) return "thinking";
  if (options.conclusionStreaming) return "executing";
  return options.rows.length === 0 ? "connecting" : "thinking";
}

/** 最近一次真实事件时间（行 updatedAt 最大值），无可解析时间返回 undefined。 */
export function resolveLastActivityMs(
  rows: readonly TurnStageRow[]
): number | undefined {
  let latest: number | undefined;
  for (const row of rows) {
    const ms = parseTimestampMs(row.updatedAt);
    if (ms !== undefined && (latest === undefined || ms > latest)) {
      latest = ms;
    }
  }
  return latest;
}

/** 无新事件超过该阈值才提示，避免正常工具执行期间刷存在感。 */
export const IDLE_EVENT_HINT_MS = 30_000;
/** 超过该阈值升级为「无新进展」并露出停止/注入入口。 */
export const STALE_IDLE_MS = 60_000;

export function isStaleIdle(
  lastActivityMs: number | undefined,
  nowMs: number
): boolean {
  return (
    lastActivityMs !== undefined && nowMs - lastActivityMs >= STALE_IDLE_MS
  );
}

export function formatIdleEventHint(
  lastActivityMs: number | undefined,
  nowMs: number
): string {
  if (lastActivityMs === undefined) return "";
  const idleMs = nowMs - lastActivityMs;
  if (idleMs < IDLE_EVENT_HINT_MS) return "";
  const seconds = Math.floor(idleMs / 1000);
  if (idleMs >= STALE_IDLE_MS) {
    return seconds < 120
      ? `已 ${seconds} 秒无新进展`
      : `已 ${Math.floor(seconds / 60)} 分 ${seconds % 60} 秒无新进展`;
  }
  return `已 ${seconds} 秒无新事件`;
}

type TurnWorkStatusProps = {
  /** 具体阶段文案（思考中/调用工具中/生成回复中），缺省「工作中」。 */
  stage?: string;
  /** 三圆点队形阶段（resolveTurnPhase 推导），缺省思考呼吸。 */
  phase?: TriDotPhase;
  /** 本轮开始时间戳（毫秒字符串或 ISO 串），来自 `chat.startedAt`。 */
  startedAt?: string;
  className?: string;
  /**
   * 会话连接中断/重连中：停表并明示，不再用跳动的秒数假装还在活着。
   * 服务端可能仍在跑或已终态，恢复连接拿到快照后才继续/收口。
   */
  connectionInterrupted?: boolean;
  /** 最近一次真实事件时间戳 ms；长时间无事件时如实提示，不造假进度。 */
  lastActivityMs?: number;
  /** 超 60 秒无新进展时露出的停止入口（调用方确认当前轮可停才传）。 */
  onStop?: () => void;
  stopping?: boolean;
  /** 超 60 秒无新进展时露出的注入入口（聚焦输入框写指导）。 */
  onInjectFocus?: () => void;
};

const TICK_MS = 1000;

/**
 * 运行中的轮次状态条：「工作中 4 分 24 秒」，每秒更新。
 *
 * 对齐 ZCode `AssistantHistoryStatus` 的 running 分支：
 * - 文案用 `chat.history.workingFor`（`工作中 {duration}`），完成态才是「已工作」；
 * - 状态标识是三圆点品牌标记（队形随真实阶段变形），没有 spinner，
 *   活跃感来自队形与每秒跳动的秒数；
 * - running 时该轮的过程区默认展开，所以 ZCode 此时**不渲染右侧箭头**，
 *   这里同样不渲染（箭头只在「已完成且可折叠」时出现，见 `ReplayDisclosure`）。
 *
 * 结束后同一位置交给 `ReplayDisclosure`（已完成态），两者互斥、共用同一套时长写法
 * （`lib/workDuration.ts`），所以「运行中」与「已完成」的数字口径一致。
 */
const TurnWorkStatus: FC<TurnWorkStatusProps> = ({
  stage = "工作中",
  phase = "thinking",
  startedAt,
  className,
  connectionInterrupted = false,
  lastActivityMs,
  onStop,
  stopping = false,
  onInjectFocus,
}) => {
  const startMs = useMemo(() => parseTimestampMs(startedAt), [startedAt]);
  const [nowMs, setNowMs] = useState(() => Date.now());
  const [frozenNowMs, setFrozenNowMs] = useState<number | null>(null);
  const [expanded, setExpanded] = useState(false);

  useEffect(() => {
    if (startMs === undefined) {
      return;
    }
    if (connectionInterrupted) {
      // 断连瞬间冻结读数；重连成功后由快照决定继续计时还是终态收口。
      setFrozenNowMs((previous) => previous ?? Date.now());
      return;
    }
    setFrozenNowMs(null);
    // 立刻对齐一次，避免首帧用的是挂载时刻的旧值。
    setNowMs(Date.now());
    const timer = window.setInterval(() => setNowMs(Date.now()), TICK_MS);
    return () => window.clearInterval(timer);
  }, [connectionInterrupted, startMs]);

  if (startMs === undefined) {
    return null;
  }

  const effectiveNowMs = connectionInterrupted
    ? frozenNowMs ?? nowMs
    : nowMs;
  const duration = formatWorkDuration(Math.max(0, effectiveNowMs - startMs));
  const idleHint = connectionInterrupted
    ? ""
    : formatIdleEventHint(lastActivityMs, effectiveNowMs);

  const waiting = stage.includes("等待");
  const stale =
    !connectionInterrupted &&
    !waiting &&
    isStaleIdle(lastActivityMs, effectiveNowMs);
  const toneClass = connectionInterrupted
    ? "border-destructive/30 bg-destructive/5"
    : waiting
      ? "border-[var(--apple-warning)]/40 bg-[var(--apple-warning)]/10"
      : "border-border/60 bg-surface/70";
  return (
    // 分隔线与内边距都在外层容器上，与 `ReplayDisclosure` 保持同一套骨架
    // （ZCode `AssistantHistoryStatus` 同款），两种状态切换时不会跳版。
    <div
      className={[
        "flex w-full flex-col items-start border-b border-border/50 pb-2",
        className || "",
      ]
        .filter(Boolean)
        .join(" ")}
      role="status"
      aria-live="off"
      data-testid="turn-work-status"
    >
      <button
        type="button"
        aria-expanded={expanded}
        aria-label={expanded ? "收起任务状态详情" : "展开任务状态详情"}
        onClick={() => setExpanded((v) => !v)}
        className={`inline-flex max-w-full items-center gap-2 rounded-full border px-3 py-1 text-ui-lg text-foreground-subtle shadow-xs backdrop-blur transition-[background-color,border-color,transform] duration-[var(--duration-feedback)] ease-out active:scale-[0.98] motion-reduce:transition-none ${toneClass}`}
      >
        {/* 断连时三点收拢为连接队形，与停表文案一起如实表达，不假活。 */}
        <span data-testid="turn-work-status-mark" aria-hidden="true">
          <TriDotMark
            phase={connectionInterrupted ? "connecting" : phase}
            size={24}
          />
        </span>
        <span className="truncate tabular-nums">
          {connectionInterrupted ? (
            `连接中断，计时暂停 ${duration}`
          ) : (
            <>
              {/* 阶段切换 200ms 交叉淡入：key 变化重播进入动画。 */}
              <span key={stage} className="cute-stage-in inline-block">
                {stage}
              </span>{" "}
              {duration}
              {idleHint ? (
                <span className="text-foreground-subtle"> · {idleHint}</span>
              ) : null}
            </>
          )}
        </span>
        <span aria-hidden="true" className={`text-ui-sm transition-transform duration-[var(--duration-feedback)] ${expanded ? "rotate-180" : ""}`}>⌄</span>
      </button>
      {stale && (onStop || onInjectFocus) ? (
        <div className="mt-1 flex flex-wrap items-center gap-2" data-testid="turn-stale-actions">
          <span className="text-ui-sm text-foreground-subtle">
            长时间没有新进展，可以注入指导或停止本轮
          </span>
          {onInjectFocus ? (
            <button
              type="button"
              onClick={onInjectFocus}
              className="rounded-full border border-border px-3 py-1 text-ui-sm text-foreground transition-colors hover:bg-hover"
            >
              注入指导
            </button>
          ) : null}
          {onStop ? (
            <button
              type="button"
              disabled={stopping}
              onClick={onStop}
              aria-busy={stopping || undefined}
              className="rounded-full px-3 py-1 text-ui-sm text-destructive transition-colors hover:bg-destructive hover:text-destructive-foreground disabled:cursor-wait disabled:opacity-60 disabled:hover:bg-transparent disabled:hover:text-destructive"
            >
              {stopping ? "停止中…" : "停止"}
            </button>
          ) : null}
        </div>
      ) : null}
      {expanded ? (
        <div className="cute-stage-in ml-3 mt-1 text-ui-sm text-foreground-subtle">
          {connectionInterrupted ? "连接恢复后将以服务端快照为准" : waiting ? "需要你的处理后才会继续" : idleHint || "状态来自真实执行事件"}
          {" · 已用时 "}{duration}
        </div>
      ) : null}
    </div>
  );
};

export default TurnWorkStatus;
