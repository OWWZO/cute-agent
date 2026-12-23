import { useEffect, useMemo, useState, type FC } from "react";
import { formatWorkDuration, parseTimestampMs } from "@/lib/workDuration";
import { AnimatedOrb } from "@/components/chat/AnimatedOrb";

export type TurnStageRow = { kind: string; status?: string };

/**
 * 阶段文案从真实行状态推导，不假轮换：有工具在跑说调用工具，
 * 思考行在跑说思考中，终答流式中说生成回复，其余工作中。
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
  if (running.some((row) => row.kind === "toolCall")) return "调用工具中";
  if (running.some((row) => row.kind === "reasoning")) return "思考中";
  if (options.conclusionStreaming) return "生成回复中";
  return "工作中";
}

type TurnWorkStatusProps = {
  /** 具体阶段文案（思考中/调用工具中/生成回复中），缺省「工作中」。 */
  stage?: string;
  /** 本轮开始时间戳（毫秒字符串或 ISO 串），来自 `chat.startedAt`。 */
  startedAt?: string;
  className?: string;
  /**
   * 会话连接中断/重连中：停表并明示，不再用跳动的秒数假装还在活着。
   * 服务端可能仍在跑或已终态，恢复连接拿到快照后才继续/收口。
   */
  connectionInterrupted?: boolean;
};

const TICK_MS = 1000;

/**
 * 运行中的轮次状态条：「工作中 4 分 24 秒」，每秒更新。
 *
 * 对齐 ZCode `AssistantHistoryStatus` 的 running 分支：
 * - 文案用 `chat.history.workingFor`（`工作中 {duration}`），完成态才是「已工作」；
 * - **没有状态图标、也没有 spinner**，活跃感来自每秒跳动的秒数；
 * - running 时该轮的过程区默认展开，所以 ZCode 此时**不渲染右侧箭头**，
 *   这里同样不渲染（箭头只在「已完成且可折叠」时出现，见 `ReplayDisclosure`）。
 *
 * 结束后同一位置交给 `ReplayDisclosure`（已完成态），两者互斥、共用同一套时长写法
 * （`lib/workDuration.ts`），所以「运行中」与「已完成」的数字口径一致。
 */
const TurnWorkStatus: FC<TurnWorkStatusProps> = ({
  stage = "工作中",
  startedAt,
  className,
  connectionInterrupted = false,
}) => {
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

  return (
    // 分隔线与内边距都在外层容器上，与 `ReplayDisclosure` 保持同一套骨架
    // （ZCode `AssistantHistoryStatus` 同款），两种状态切换时不会跳版。
    <div
      className={[
        "flex w-full border-b border-border/50 pb-2",
        className || "",
      ]
        .filter(Boolean)
        .join(" ")}
      role="status"
      aria-live="off"
      data-testid="turn-work-status"
    >
      <span className="inline-flex max-w-full items-center gap-2 text-ui-lg text-foreground-subtle">
        {connectionInterrupted ? null : (
          <span data-testid="turn-work-status-orb" aria-hidden="true">
            <AnimatedOrb size={24} />
          </span>
        )}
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
            </>
          )}
        </span>
      </span>
    </div>
  );
};

export default TurnWorkStatus;
