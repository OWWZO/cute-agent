import { useCallback, useEffect, useRef, useState } from "react";
import { Spinner, SpinningIcon } from "@/components/ui/spinner";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { useLocation, useNavigate, useParams } from "react-router-dom";
import { RefreshCw } from "lucide-react";
import { TaskReviewReport } from "@/components/TaskReview/TaskReviewReport";
import { getTaskReviewJob, type TaskReviewJob } from "@/services/taskReview";
import { TaskReviewBackButton } from "./TaskReviewBackButton";
import { goBackOrFallback } from "./backNavigation";

const TERMINAL = new Set(["completed", "partial", "failed", "cancelled"]);
const POLL_INTERVAL_MS = 1000;
const POLL_RETRY_MS = 2000;
const POLL_MAX_WAIT_MS = 10 * 60 * 1000;

const STAGE_LABELS: Record<string, string> = {
  exporting: "导出轨迹",
  projecting: "重建步骤",
  deterministic_audit: "确定性体检",
  diagnostics: "失败归因",
  deep_review: "AI 深度复盘",
  narrative: "综合报告",
};

const STAGE_STATUS_LABELS: Record<string, string> = {
  completed: "完成",
  partially_verified: "部分可验证",
  running: "进行中",
  unverified: "未验证",
  failed: "失败",
  cancelled: "已取消",
};

export default function TaskReviewDetailPage() {
  const { jobId = "" } = useParams();
  const navigate = useNavigate();
  const location = useLocation();
  const handleBack = () => {
    goBackOrFallback(navigate, {
      fromChatPushState: false,
      backToChatMarker: Boolean(
        (location.state as { cuteTaskReviewBackToChat?: unknown } | null)
          ?.cuteTaskReviewBackToChat
      ),
      preferHistoryBack: true,
      fallbackPath: "/?view=task-review",
    });
  };
  const [job, setJob] = useState<TaskReviewJob | null>(null);
  const [error, setError] = useState("");
  const [refreshing, setRefreshing] = useState(false);
  const loadSeqRef = useRef(0);
  const jobSnapshotRef = useRef("");

  const load = useCallback(async () => {
    if (!jobId) return null;
    const seq = ++loadSeqRef.current;
    try {
      const next = await getTaskReviewJob(jobId);
      if (seq !== loadSeqRef.current) return null;
      // 轮询同值不重设 job：报告/图表不因每秒新对象重画入场。
      const sameJobSnapshot = JSON.stringify(next) === jobSnapshotRef.current;
      if (!sameJobSnapshot) {
        jobSnapshotRef.current = JSON.stringify(next);
        setJob(next);
      }
      setError("");
      return next;
    } catch (reason) {
      if (seq !== loadSeqRef.current) return null;
      setError(reason instanceof Error ? reason.message : "无法读取复盘结果");
      return null;
    }
  }, [jobId]);

  useEffect(() => {
    jobSnapshotRef.current = "";
    let cancelled = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const deadline = Date.now() + POLL_MAX_WAIT_MS;
    const poll = async () => {
      const next = await load();
      if (cancelled || (next && TERMINAL.has(next.status))) return;
      if (Date.now() >= deadline) {
        setError("复盘仍在进行，请稍后手动刷新查看结果");
        return;
      }
      timer = setTimeout(poll, next ? POLL_INTERVAL_MS : POLL_RETRY_MS);
    };
    void poll();
    return () => {
      cancelled = true;
      if (timer) clearTimeout(timer);
    };
  }, [load]);

  const refresh = async () => {
    setRefreshing(true);
    await load();
    setRefreshing(false);
  };

  const scopeLabel =
    job?.scope === "tree"
      ? [
          "整棵 Agent 树",
          job.fast.subject.sessions?.length
            ? `${job.fast.subject.sessions.length} 个会话`
            : "",
          job.fast.subject.runCount ? `${job.fast.subject.runCount} 个 Run` : "",
        ]
          .filter(Boolean)
          .join(" · ")
      : job?.requestIds?.length
        ? `${job.requestIds.length} 个 Run`
        : "";

  return (
    <main className="relative min-h-screen overflow-hidden bg-chat-nav text-chat-text">
      <div className="pointer-events-none fixed inset-0 bg-[radial-gradient(circle_at_50%_-10%,var(--apple-bg-elevated),transparent_48%)]" />
      <div className="relative mx-auto w-full max-w-[var(--container-content)] px-4 pb-16 pt-7 sm:px-6 sm:pt-10">
        <header className="mb-7 flex flex-wrap items-start justify-between gap-4 px-1">
          <div className="min-w-0">
            <TaskReviewBackButton onBack={handleBack} />
            <h1 className="truncate text-display-sm font-semibold leading-tight">
              {job?.title || "任务复盘"}
            </h1>
            <p className="mt-2 truncate text-ui-sm text-chat-text-soft">
              {job ? scopeLabel || "正在读取任务" : "正在读取任务"}
            </p>
            {job ? (
              <div className="mt-3 flex flex-wrap gap-2">
                {[
                  typeof job.fast.metrics.riskScore === "number"
                    ? `风险分 ${job.fast.metrics.riskScore}`
                    : null,
                  job.fast.execution.toolCount != null
                    ? `${job.fast.execution.toolCount} 次工具`
                    : null,
                  job.fast.execution.failedToolCount
                    ? `${job.fast.execution.failedToolCount} 次工具失败`
                    : null,
                  job.fast.execution.totalTokens
                    ? `${new Intl.NumberFormat("zh-CN").format(job.fast.execution.totalTokens)} Token`
                    : null,
                  job.model || null,
                ]
                  .filter(Boolean)
                  .map((metric) => (
                    <span
                      key={metric as string}
                      className="rounded-full bg-chat-surface-soft px-3 py-1 text-ui-sm tabular-nums text-chat-text-soft"
                    >
                      {metric}
                    </span>
                  ))}
              </div>
            ) : null}
          </div>
          <Button variant="plain" size="sm"
            type="button"
            onClick={() => void refresh()}
            disabled={refreshing}
            className="inline-flex h-9 items-center gap-1.5 rounded-full bg-chat-surface/65 px-3 text-ui-sm font-normal text-chat-text-soft shadow-xs border border-chat-border transition hover:bg-chat-surface hover:text-chat-text disabled:opacity-50"
          >
            <SpinningIcon spinning={refreshing}><RefreshCw className="size-3.5" /></SpinningIcon>
            刷新
          </Button>
        </header>

        {error ? (
          <Alert variant="destructive" className="mb-4 rounded-lg bg-danger/10 px-4 py-3 text-ui-caption leading-5 text-danger border border-danger/15">
            {error}
          </Alert>
        ) : null}

        {!job && !error ? (
          <section className="rounded-xl border border-chat-border bg-chat-surface shadow-sm">
            <div className="flex items-center gap-2.5 px-6 py-7 text-ui-caption text-chat-text-soft">
              <Spinner className="size-4" />
              正在读取复盘结果
            </div>
          </section>
        ) : null}

        {job && !TERMINAL.has(job.status) ? (
          <section className="mb-4 rounded-xl border border-chat-border bg-chat-surface px-4 py-4 shadow-sm sm:px-5">
            <div className="flex items-center gap-2 text-ui-caption font-normal">
              <Spinner className="size-4 text-chat-accent" />
              {job.status === "deep_running"
                ? "快速体检已完成，AI 正在评分、归因并整理综合报告"
                : "正在生成快速体检"}
            </div>
            <div className="mt-3 flex flex-wrap gap-2">
              {job.progress.map((item) => (
                <span
                  key={item.stage}
                  className="rounded-full bg-chat-surface-soft px-3 py-1 text-ui-xs font-normal text-chat-text-soft"
                >
                  {STAGE_LABELS[item.stage] || item.stage} ·{" "}
                  {STAGE_STATUS_LABELS[item.status] || item.status}
                </span>
              ))}
            </div>
          </section>
        ) : null}

        {job ? <TaskReviewReport job={job} /> : null}
      </div>
    </main>
  );
}
