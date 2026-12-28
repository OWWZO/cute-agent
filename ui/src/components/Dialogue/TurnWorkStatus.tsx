import { useEffect, useMemo, useRef, useState, type FC } from "react";
import { formatWorkDuration, parseTimestampMs } from "@/lib/workDuration";
import { MoonLoader, type MoonLoaderState } from "@/components/ui/MoonLoader";
import { toolLabel } from "@/components/Dialogue/tools/toolMeta";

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
 * 阶段四档（问题 3 文案驻留）：只有档位切换才配淡入，计数与
 * 工具名不配整段重播动画。working 是尚无行产出时的兜底档，
 * 文案仍是「工作中」，不改既有口径。
 */
export type TurnStagePhase =
  | "waiting"
  | "thinking"
  | "tools"
  | "reply"
  | "working";

export interface TurnStage {
  phase: TurnStagePhase;
  /** 主文案：阶段名，或工具档下的真实工具名/并行计数。 */
  headline: string;
  /** 已完成真实终态工具步数，单独 tabular-nums 静更，不进 headline。 */
  doneTools: number;
  /** 已失败工具步数（FAILED/ERROR）；新增时状态条短暂闪 Error。旧构造可缺省。 */
  failedTools?: number;
  /** 单个真实工具名（有才有）；驻留合并只对它生效。 */
  toolName?: string;
}

/**
 * 阶段文案从真实行状态推导，不假轮换、不编百分比：
 * 等待确认 > 子 Agent > 并行/单个工具（带真实工具名）> 思考 > 生成回复。
 * 已完成步数只数真实终态工具行。
 */
export function resolveTurnStage(options: {
  rows: readonly TurnStageRow[];
  status?: string;
  conclusionStreaming?: boolean;
}): TurnStage {
  const doneTools = options.rows.filter(
    (row) =>
      row.kind === "toolCall" &&
      ["SUCCESS", "COMPLETED", "FAILED", "ERROR"].includes(
        (row.status || "").toUpperCase()
      )
  ).length;
  const failedTools = options.rows.filter(
    (row) =>
      row.kind === "toolCall" &&
      ["FAILED", "ERROR"].includes((row.status || "").toUpperCase())
  ).length;
  if (options.status === "WAITING_INPUT") {
    return { phase: "waiting", headline: "等待批准", doneTools, failedTools };
  }
  const running = options.rows.filter(
    (row) => (row.status || "").toUpperCase() === "RUNNING"
  );
  if (running.some((row) => row.kind === "hitl")) {
    return { phase: "waiting", headline: "等待批准", doneTools, failedTools };
  }
  const runningAgents = running.filter((row) => row.kind === "subagent");
  if (runningAgents.length > 1) {
    return {
      phase: "tools",
      headline: `${runningAgents.length} 个子 Agent 运行中`,
      doneTools,
      failedTools,
    };
  }
  if (runningAgents.length === 1) {
    const label = runningAgents[0].agentLabel?.trim();
    return {
      phase: "tools",
      headline: label ? `子 Agent 运行中 · ${label}` : "子 Agent 运行中",
      doneTools,
      failedTools,
    };
  }
  const runningTools = running.filter((row) => row.kind === "toolCall");
  if (runningTools.length > 1) {
    return {
      phase: "tools",
      headline: `${runningTools.length} 个工具并行中`,
      doneTools,
      failedTools,
    };
  }
  if (runningTools.length === 1) {
    const name = runningTools[0].toolName?.trim();
    return name
      ? {
          phase: "tools",
          headline: `正在运行 ${toolLabel(name)}`,
          doneTools,
          failedTools,
          toolName: name,
        }
      : { phase: "tools", headline: "调用工具中", doneTools, failedTools };
  }
  if (running.some((row) => row.kind === "reasoning")) {
    return { phase: "thinking", headline: "思考中", doneTools, failedTools };
  }
  if (options.conclusionStreaming) {
    return { phase: "reply", headline: "生成回复中", doneTools, failedTools };
  }
  return { phase: "working", headline: "工作中", doneTools, failedTools };
}

/** 兼容旧调用方的整串文案：计数后缀口径与改造前一致。 */
export function resolveTurnStageLabel(options: {
  rows: readonly TurnStageRow[];
  status?: string;
  conclusionStreaming?: boolean;
}): string {
  const stage = resolveTurnStage(options);
  const showDone =
    stage.doneTools > 0 &&
    (stage.phase === "tools" || stage.phase === "thinking");
  return showDone
    ? `${stage.headline}（已完成 ${stage.doneTools} 步）`
    : stage.headline;
}

/** 工具名最小驻留：600ms 内连续切换不逐个点名，合并计数。 */
export const STAGE_DETAIL_DWELL_MS = 600;

export function mergedStepLabel(stepCount: number): string {
  return `正在执行 ${stepCount} 个步骤`;
}

export interface StageDwellState {
  phase: TurnStagePhase;
  /** 当前屏幕上显示的主文案（可能是合并计数）。 */
  displayed: string;
  /** 最新真实主文案，驻留到期后落到它。 */
  latest: string;
  /** displayed 开始显示的时刻 ms。 */
  shownAt: number;
  /** 本驻留窗口内真实到达的步骤数（含窗口首个）。 */
  stepCount: number;
  merged: boolean;
  /** 最新文案是否单个工具名（可合并）；计数类文案只驻留不合并。 */
  latestMergeable: boolean;
  /** 当前 displayed 是否单个工具名。 */
  displayedMergeable: boolean;
  /** 工具档驻留未满时挂起的下一档（working/thinking），到期才切。 */
  pendingPhase?: TurnStagePhase;
}

function freshDwell(stage: TurnStage, now: number): StageDwellState {
  return {
    phase: stage.phase,
    displayed: stage.headline,
    latest: stage.headline,
    shownAt: now,
    stepCount: 1,
    merged: false,
    latestMergeable: Boolean(stage.toolName),
    displayedMergeable: Boolean(stage.toolName),
  };
}

/**
 * 驻留状态机（纯函数，now 注入便于单测）：
 * - 档位切换立即落定（淡入由渲染层 key=phase 承担）；
 * - 同档工具名在 600ms 内连续切换：合并为「正在执行 N 个步骤」，
 *   N 是窗口内真实到达的步骤数，窗口内后续切换只静默更新计数；
 * - 并行/子 Agent 等计数类文案不合并成步骤数，只驻留后静默换字；
 * - 驻留到期（flushAt）落到最新真实文案。
 */
export function advanceStageDwell(
  previous: StageDwellState | null,
  stage: TurnStage,
  now: number
): { state: StageDwellState; flushAt: number | null } {
  if (!previous) {
    return { state: freshDwell(stage, now), flushAt: null };
  }
  if (previous.phase !== stage.phase) {
    // 工具名闪现治理：工具档显示未满 600ms 就切回工作/思考档时，
    // 先驻留满 600ms 再切，避免工具名一闪而过；生成回复与等待
    // 确认是用户要立刻知道的状态，永远立即落定。
    if (
      previous.phase === "tools" &&
      (stage.phase === "working" || stage.phase === "thinking") &&
      now - previous.shownAt < STAGE_DETAIL_DWELL_MS
    ) {
      return {
        state: {
          ...previous,
          latest: stage.headline,
          latestMergeable: false,
          pendingPhase: stage.phase,
        },
        flushAt: previous.shownAt + STAGE_DETAIL_DWELL_MS,
      };
    }
    return { state: freshDwell(stage, now), flushAt: null };
  }
  if (stage.headline === previous.latest) {
    return {
      state: previous,
      flushAt: previous.merged || previous.latest !== previous.displayed
        ? previous.shownAt + STAGE_DETAIL_DWELL_MS
        : null,
    };
  }
  const mergeable = Boolean(stage.toolName);
  const elapsed = now - previous.shownAt;
  if (elapsed >= STAGE_DETAIL_DWELL_MS) {
    return { state: freshDwell(stage, now), flushAt: null };
  }
  if (previous.merged) {
    const stepCount = previous.stepCount + 1;
    return {
      state: {
        ...previous,
        pendingPhase: undefined,
        latest: stage.headline,
        stepCount,
        displayed: mergedStepLabel(stepCount),
        latestMergeable: mergeable,
      },
      flushAt: previous.shownAt + STAGE_DETAIL_DWELL_MS,
    };
  }
  if (mergeable && previous.displayedMergeable) {
    const stepCount = previous.stepCount + 1;
    return {
      state: {
        ...previous,
        pendingPhase: undefined,
        latest: stage.headline,
        stepCount,
        merged: true,
        displayed: mergedStepLabel(stepCount),
        shownAt: now,
        latestMergeable: mergeable,
      },
      flushAt: now + STAGE_DETAIL_DWELL_MS,
    };
  }
  // 计数类文案：驻留当前显示，到期静默换到最新，不编步骤数。
  return {
    state: {
      ...previous,
      pendingPhase: undefined,
      latest: stage.headline,
      latestMergeable: mergeable,
    },
    flushAt: previous.shownAt + STAGE_DETAIL_DWELL_MS,
  };
}

/** 驻留到期：落到最新真实文案，窗口重置。未到期原样返回。 */
export function flushStageDwell(
  state: StageDwellState,
  now: number
): StageDwellState {
  if (now - state.shownAt < STAGE_DETAIL_DWELL_MS) return state;
  if (
    !state.merged &&
    !state.pendingPhase &&
    state.latest === state.displayed
  ) {
    return state;
  }
  return {
    phase: state.pendingPhase ?? state.phase,
    displayed: state.latest,
    latest: state.latest,
    shownAt: now,
    stepCount: 1,
    merged: false,
    latestMergeable: state.latestMergeable,
    displayedMergeable: state.latestMergeable,
  };
}

/** 把结构化阶段喂给驻留状态机，返回当前应显示的主文案与档位。 */
function useStageHeadline(stage: TurnStage): {
  headline: string;
  phase: TurnStagePhase;
} {
  const [dwell, setDwell] = useState<StageDwellState>(() =>
    freshDwell(stage, Date.now())
  );
  const dwellRef = useRef(dwell);
  const timerRef = useRef<number | null>(null);
  const { phase, headline, toolName } = stage;
  useEffect(() => {
    const { state, flushAt } = advanceStageDwell(
      dwellRef.current,
      { phase, headline, doneTools: 0, toolName },
      Date.now()
    );
    dwellRef.current = state;
    setDwell(state);
    if (timerRef.current !== null) {
      window.clearTimeout(timerRef.current);
      timerRef.current = null;
    }
    if (flushAt !== null) {
      timerRef.current = window.setTimeout(() => {
        timerRef.current = null;
        const flushed = flushStageDwell(dwellRef.current, Date.now());
        dwellRef.current = flushed;
        setDwell(flushed);
      }, Math.max(0, flushAt - Date.now()));
    }
  }, [phase, headline, toolName]);
  useEffect(
    () => () => {
      if (timerRef.current !== null) {
        window.clearTimeout(timerRef.current);
      }
    },
    []
  );
  // 档位刚切换、effect 未同步前直接显示新档文案，避免旧文案
  // 顶着新 key 淡入一帧；工具档驻留挂起期间仍显示工具文案。
  if (dwell.phase === phase || dwell.pendingPhase === phase) {
    return { headline: dwell.displayed, phase: dwell.phase };
  }
  return { headline, phase };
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
  /** 结构化阶段（四档 + 主文案 + 计数），优先于 stage 整串。 */
  stageInfo?: TurnStage;
  /** 具体阶段文案整串（兼容旧调用），缺省「工作中」。 */
  stage?: string;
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

/** 阶段档位 → 月球状态：工具/回复快转，思考与兜底慢转，等待只呼吸。 */
function moonStateForPhase(phase: TurnStagePhase): MoonLoaderState {
  switch (phase) {
    case "waiting":
      return "waiting";
    case "tools":
    case "reply":
      return "working";
    case "thinking":
    case "working":
      return "thinking";
  }
}

/** 步骤失败闪 Error 的时长：写叉约 560ms + 抖动，900ms 后回当前阶段。 */
export const FAILED_FLASH_MS = 900;

/**
 * 监听已失败步数：新增 FAILED/ERROR 行时短暂切 error，约 900ms 后
 * 自动回当前阶段。首挂载已有失败不闪（历史/中途打开不重播）；
 * 闪烁期间再失败则重新计时。
 */
function useFailedFlash(failedTools: number): boolean {
  const previousRef = useRef(failedTools);
  const [flashKey, setFlashKey] = useState(0);
  useEffect(() => {
    const previous = previousRef.current;
    previousRef.current = failedTools;
    if (failedTools > previous) {
      setFlashKey((key) => key + 1);
    }
  }, [failedTools]);
  useEffect(() => {
    if (flashKey === 0) return;
    const timer = window.setTimeout(() => setFlashKey(0), FAILED_FLASH_MS);
    return () => window.clearTimeout(timer);
  }, [flashKey]);
  return flashKey > 0;
}

/**
 * 运行中的轮次状态条：「工作中 4 分 24 秒」，每秒更新。
 *
 * 对齐 ZCode `AssistantHistoryStatus` 的 running 分支：
 * - 文案用 `chat.history.workingFor`（`工作中 {duration}`），完成态才是「已工作」；
 * - 状态标识是黑白 MoonLoader（王 2026-12-28 抹去执行界面彩球，
 *   主页彩球保留）：waiting 呼吸、thinking 相位慢转、
 *   tools/reply 光向快转，working 兜底按 thinking 转；
 * - running 时该轮的过程区默认展开，所以 ZCode 此时**不渲染右侧箭头**，
 *   这里同样不渲染（箭头只在「已完成且可折叠」时出现，见 `ReplayDisclosure`）。
 *
 * 结束后同一位置交给 `ReplayDisclosure`（已完成态），两者互斥、共用同一套时长写法
 * （`lib/workDuration.ts`），所以「运行中」与「已完成」的数字口径一致。
 */
const TurnWorkStatus: FC<TurnWorkStatusProps> = ({
  stageInfo,
  stage = "工作中",
  startedAt,
  className,
  connectionInterrupted = false,
  lastActivityMs,
  onStop,
  stopping = false,
  onInjectFocus,
}) => {
  const resolvedStage: TurnStage = stageInfo ?? {
    phase: "working",
    headline: stage,
    doneTools: 0,
  };
  const { headline, phase: displayPhase } = useStageHeadline(resolvedStage);
  const failedFlash = useFailedFlash(resolvedStage.failedTools ?? 0);
  const startMs = useMemo(() => parseTimestampMs(startedAt), [startedAt]);
  const [nowMs, setNowMs] = useState(() => Date.now());
  const [frozenNowMs, setFrozenNowMs] = useState<number | null>(null);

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

  const waiting = resolvedStage.phase === "waiting";
  const stale =
    !connectionInterrupted &&
    !waiting &&
    isStaleIdle(lastActivityMs, effectiveNowMs);
  return (
    // 分隔线与内边距都在外层容器上，与 `ReplayDisclosure` 保持同一套骨架
    // （ZCode `AssistantHistoryStatus` 同款），两种状态切换时不会跳版。
    <div
      className={[
        "cute-turn-status-foot flex w-full flex-col items-start border-t border-border/50 pt-2",
        className || "",
      ]
        .filter(Boolean)
        .join(" ")}
      role="status"
      aria-live="polite"
      data-testid="turn-work-status"
    >
      <span className="inline-flex max-w-full items-center gap-2 text-ui-lg text-foreground-subtle">
        {connectionInterrupted ? null : (
          <MoonLoader
            size={28}
            state={failedFlash ? "error" : moonStateForPhase(displayPhase)}
            label={headline}
          />
        )}
        <span className="truncate tabular-nums">
          {connectionInterrupted ? (
            `连接中断，计时暂停 ${duration}`
          ) : (
            <>
              {/* 固定容器（问题 3）：只有四档阶段切换才淡入
                  （key=phase），计数 tabular-nums 静更，工具名走
                  600ms 驻留合并，不逐个点名、不整段重播。 */}
              <span
                key={displayPhase}
                className={`cute-stage-fade inline-block ${displayPhase !== "waiting" ? "cute-status-shine" : ""}`}
              >
                {headline}
              </span>
              {resolvedStage.doneTools > 0 &&
              (resolvedStage.phase === "tools" ||
                resolvedStage.phase === "thinking") ? (
                <span className="tabular-nums">
                  （已完成 {resolvedStage.doneTools} 步）
                </span>
              ) : null}{" "}
              <span className="tabular-nums">{duration}</span>
              {idleHint ? (
                <span className="text-foreground-subtle"> · {idleHint}</span>
              ) : null}
            </>
          )}
        </span>
      </span>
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
    </div>
  );
};

export default TurnWorkStatus;
