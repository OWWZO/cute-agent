import { useEffect, useRef, useState, type FC } from "react";
import { Spinner } from "@/components/ui/spinner";
import { MoonLoader } from "@/components/ui/MoonLoader";
import { ChevronRight } from "lucide-react";
import { formatWorkDuration } from "@/lib/workDuration";
import { cn } from "@/lib/utils";

export type ReplayRequestHandler = (
  requestId: string
) => void | PromiseLike<unknown>;

/**
 * 状态文案表。
 *
 * 2026-12-28 王定版：成功/失败左侧加黑白月球写勾/写叉
 * （`用时 30 分 48 秒` / 红字 `执行失败 7 秒`），停止/超时/等待
 * 保持纯文字不加勾叉；右侧跟展开箭头。历史重挂走 MoonLoader
 * settled 静态终帧不重播，只有刚落定（settle）才播一次写勾/叉。
 */
type ReplayStatusMeta = {
  label: string;
};

const STATUS_META: Record<string, ReplayStatusMeta> = {
  // 对齐 ZCode `chat.history.workedFor`：时长跟在「已工作」之后，而不是「已完成 4m13s」。
  SUCCESS: { label: "用时" },
  FAILED: { label: "执行失败" },
  STOPPED: { label: "已停止" },
  TIMEOUT: { label: "已超时" },
  WAITING_INPUT: { label: "等待回答" },
};

const FALLBACK_STATUS_META: ReplayStatusMeta = { label: "查看回放" };

export type ReplayRequestGate = {
  isLocked: () => boolean;
  request: (
    requestId: string,
    onRequestReplay: ReplayRequestHandler,
    onSettled?: () => void
  ) => boolean;
};

function isPromiseLike(value: void | PromiseLike<unknown>): value is PromiseLike<unknown> {
  return (
    (typeof value === "object" && value !== null) ||
    typeof value === "function"
  ) && typeof (value as PromiseLike<unknown>).then === "function";
}

/**
 * 该轮是否还需要补回放。
 *
 * 折叠/展开是**纯 UI 动作**，不该反复打后端：
 * - 同一个 `requestId` 只自动补一次（`attemptedRequestId` 记录），成功失败都不重试；
 * - `replayLoaded` 是成功路径的额外保险（历史会话进入时它本来就是 `true`）；
 * - `replayAvailable === false` 表示后端没有回放数据，不要白打一次。
 */
// eslint-disable-next-line react-refresh/only-export-components
export function shouldHydrateRunReplay(params: {
  requestId: string;
  replayLoaded?: boolean;
  replayAvailable?: boolean;
}): boolean {
  if (!params.requestId) {
    return false;
  }
  if (params.replayLoaded) {
    return false;
  }
  if (params.replayAvailable === false) {
    return false;
  }
  return true;
}

/** Prevents two synchronous clicks from starting the same replay request. */
// eslint-disable-next-line react-refresh/only-export-components
export function createReplayRequestGate(): ReplayRequestGate {
  let locked = false;

  return {
    isLocked: () => locked,
    request: (requestId, onRequestReplay, onSettled) => {
      if (locked) {
        return false;
      }

      locked = true;
      const settle = () => {
        locked = false;
        onSettled?.();
      };

      try {
        const result = onRequestReplay(requestId);
        if (isPromiseLike(result)) {
          void result.then(settle, settle);
        } else {
          void Promise.resolve().then(settle);
        }
        return true;
      } catch (error) {
        settle();
        throw error;
      }
    },
  };
}

type ReplayDisclosureProps = {
  requestId: string;
  status: string;
  durationMs?: number;
  /** 过程汇总（思考 Xs · N 工具 · 共 Ys）；有则替代「已工作 Y」主文案。 */
  summary?: string;
  /** 工具失败被终答吸收、run 本身 SUCCESS 时，标题追加失败提示。 */
  hasToolFailure?: boolean;
  loading: boolean;
  replayAvailable?: boolean;
  replayLoaded?: boolean;
  onRequestReplay: ReplayRequestHandler;
  replayLoading?: boolean;
  /** 过程区当前是否展开（受控） */
  open?: boolean;
  /**
   * 过程区展开态变化。存在可折叠过程，或终态轮还需要补拉轨迹时传入；
   * 不传则退化为纯回放入口。
   */
  onToggle?: (open: boolean) => void;
  /** 刚由运行态落定到终态：播一次 fade + translateY 落定动画。 */
  settle?: boolean;
};

const ReplayDisclosure: FC<ReplayDisclosureProps> = (props) => {
  const {
    requestId,
    status: rawStatus,
    durationMs,
    summary,
    loading,
    replayAvailable,
    replayLoaded,
    onRequestReplay,
    replayLoading = false,
    open = false,
    onToggle,
    settle = false,
  } = props;
  const [requestPending, setRequestPending] = useState(false);
  const [openAfterHydrate, setOpenAfterHydrate] = useState(false);
  const requestGateRef = useRef<ReplayRequestGate | null>(null);
  if (requestGateRef.current === null) {
    requestGateRef.current = createReplayRequestGate();
  }
  const requestGate = requestGateRef.current;

  useEffect(() => {
    if (!openAfterHydrate || !replayLoaded) {
      return;
    }
    setOpenAfterHydrate(false);
    onToggle?.(true);
  }, [onToggle, openAfterHydrate, replayLoaded]);

  // 注意：这里**不再**因 `replayLoaded` 返回 null。
  // 回放补齐后本组件仍要常驻——它同时是该轮过程区的折叠 trigger
  // （对齐 ZCode `AssistantHistoryStatus`：展开后还能再点折叠）。
  if (!requestId || replayAvailable === false || loading) {
    return null;
  }

  const collapsible = typeof onToggle === "function";
  const status = String(rawStatus || "").trim().toUpperCase();
  const statusMeta = STATUS_META[status] || FALLBACK_STATUS_META;
  const duration = formatWorkDuration(durationMs);
  /** 一整句文案：成功「用时 X」、失败「执行失败 X」，无时长不编数字。 */
  const baseLabel =
    summary && status === "SUCCESS"
      ? summary
      : duration
        ? `${statusMeta.label} ${duration}`
        : status === "SUCCESS"
          ? "已完成"
          : statusMeta.label;
  const moonState =
    status === "SUCCESS" ? "done" : status === "FAILED" ? "error" : null;
  // 王定版口径：工具失败被终答吸收、run 本身 SUCCESS 时标「已工作」但带失败提示，
  // 不改 run 状态判定；FAILED 本身已是「执行失败」，不重复追加。
  // 2026-12-23 王定版：标题不带「有工具失败」，失败细节展开过程区可见。
  const label = baseLabel;
  const isLoading = replayLoading || requestPending;

  const handleRequest = () => {
    if (isLoading || requestGate.isLocked()) {
      return;
    }

    // 回放只补一次：补完仍保留本组件，供后续折叠/展开。
    const needsHydrate = shouldHydrateRunReplay({
      requestId,
      replayLoaded,
      replayAvailable,
    });
    if (needsHydrate) {
      // 旧 run 可能是 STOPPED/FAILED，过程区默认 open，但此时只有摘要壳、
      // 尚无可渲染内容。首次点击必须先补回放，不能顺手把 open 翻成 false。
      setOpenAfterHydrate(true);
      const started = requestGate.request(
        requestId,
        onRequestReplay,
        () => setRequestPending(false)
      );
      if (started) {
        setRequestPending(true);
      }
      return;
    }

    onToggle?.(!open);
  };

  let ariaAction = "展开回放";
  let title = "展开当前 run 的完整回放";
  if (collapsible) {
    ariaAction = open ? "折叠过程" : "展开过程";
    title = open ? "折叠本轮执行过程" : "展开本轮执行过程";
  }

  return (
    // 分隔线挂在外层容器上（ZCode `AssistantHistoryStatus` 同款）：`pb-2` 也在外层，
    // 按钮本身只负责文字 + 箭头，不参与分隔线绘制。
    <div className={cn("flex w-full border-b border-border/50 pb-2", settle && "cute-stage-in")}>
      <button
        type="button"
        data-testid="replay-disclosure"
        data-request-id={requestId}
        onClick={handleRequest}
        disabled={isLoading}
        aria-busy={isLoading || undefined}
        aria-label={`${label}，${ariaAction}`}
        title={title}
        data-process-open={collapsible ? String(open) : undefined}
        className="group/history-message inline-flex max-w-full items-center gap-2 text-left text-ui-lg text-foreground-subtle focus-visible:outline-none focus-visible:shadow-[var(--focus-ring)] disabled:cursor-wait disabled:opacity-60"
      >
        {moonState ? (
          <span
            className={cn(
              "inline-flex shrink-0",
              moonState === "error" && "text-destructive"
            )}
            aria-hidden="true"
          >
            <MoonLoader
              size={18}
              state={moonState}
              settled={!settle}
              label={label}
            />
          </span>
        ) : null}
        <span
          className={cn(
            "truncate tabular-nums",
            moonState === "error" && "text-destructive"
          )}
        >
          {label}
        </span>
        {isLoading ? (
          <Spinner
            className="size-[18px] shrink-0 text-foreground-subtlest opacity-70"
            data-testid="replay-loading"
            aria-hidden="true"
          />
        ) : collapsible ? (
          <ChevronRight
            className={cn(
              "cute-replay-chevron size-[18px] shrink-0",
              open ? "rotate-90" : "rotate-0"
            )}
            data-testid="replay-chevron"
            aria-hidden="true"
          />
        ) : null}
      </button>
    </div>
  );
};

export default ReplayDisclosure;
