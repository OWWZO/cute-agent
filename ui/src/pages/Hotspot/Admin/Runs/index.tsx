import { useCallback, useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { hotspotAdminApi, type AdminJob } from "@/services/hotspot/adminApi";
import {
  AdminLoading,
  AdminNotice,
  AdminPanel,
  AdminTable,
  errorMessage,
  formatAdminTime,
  Pager,
  StatusBadge,
} from "../shared";

type Row = Record<string, unknown>;

export interface RunsContentProps {
  overview: Row | null;
  jobs: { page: number; pageSize: number; total: number; rows: AdminJob[] } | null;
  loading: boolean;
  error: string | null;
  reason: string;
  group: string;
  jobStatus: string;
  onReason: (value: string) => void;
  onGroup: (value: string) => void;
  onJobStatus: (value: string) => void;
  onReload: () => void;
  onPage: (page: number) => void;
  onRetryJob: (id: number) => void;
  onRequeueFailed: () => void;
}

function list(value: unknown): Row[] {
  return Array.isArray(value) ? (value as Row[]) : [];
}

export function RunsContent({
  overview,
  jobs,
  loading,
  error,
  reason,
  group,
  jobStatus,
  onReason,
  onGroup,
  onJobStatus,
  onReload,
  onPage,
  onRetryJob,
  onRequeueFailed,
}: RunsContentProps) {
  const jobStats = (overview?.jobs ?? {}) as Row;
  const grouping = (overview?.grouping ?? {}) as Row;
  const processes = list(overview?.processes);
  const queues = list(overview?.queues);
  const failedJobs = list(overview?.failedJobs);
  const timeline = list(overview?.timeline);
  const lagging = list(overview?.lagging);
  const errors = list(overview?.errors);
  const receipts = list(overview?.receipts);
  const deliveries = list(overview?.deliveries);

  return (
    <div className="flex flex-col gap-4">
      {error ? <AdminNotice onRetry={onReload}>{error}</AdminNotice> : null}
      <AdminPanel
        title="运行总览"
        actions={
          <div className="flex flex-wrap items-center gap-2">
            <Input
              className="h-8 w-44 text-ui-caption"
              placeholder="操作原因（必填）"
              aria-label="操作原因"
              value={reason}
              onChange={(event) => onReason(event.target.value)}
            />
            <Input
              className="h-8 w-28 text-ui-caption"
              placeholder="失败组，可空"
              aria-label="失败组"
              value={group}
              onChange={(event) => onGroup(event.target.value)}
            />
            <Button type="button" size="sm" variant="outline" onClick={onRequeueFailed}>
              批量重排队失败资料
            </Button>
            <Button type="button" size="sm" variant="outline" onClick={onReload}>
              刷新
            </Button>
          </div>
        }
      >
        {loading && !overview ? (
          <AdminLoading />
        ) : (
          <>
            <div className="mb-3 grid grid-cols-2 gap-2 sm:grid-cols-6">
              {[
                ["待执行", jobStats.pending],
                ["运行中", jobStats.running],
                ["成功", jobStats.succeeded],
                ["失败", jobStats.failed],
                ["死信", jobStats.dead],
                ["重试中", overview?.retrying],
              ].map(([label, value]) => (
                <div key={String(label)} className="rounded-lg border border-card-border bg-background p-2">
                  <div className="text-ui-sm text-foreground-subtle">{String(label)}</div>
                  <div className="text-ui-lg font-semibold text-foreground">{String(value ?? 0)}</div>
                </div>
              ))}
            </div>
            <p className="text-ui-caption text-foreground-subtle">
              归组等待 {String(grouping.pending ?? 0)} · 归组失败 {String(grouping.failed ?? 0)} · 检查时间{" "}
              {formatAdminTime(String(overview?.checkedAt ?? ""))}
            </p>
            <h3 className="mb-1 mt-3 text-ui-caption font-semibold text-foreground">进程心跳</h3>
            <AdminTable
              head={["角色", "存活", "主机", "PID", "最近心跳"]}
              rows={processes.map((item) => [
                String(item.role ?? ""),
                <StatusBadge key="a" value={item.alive ? "ok" : "unknown"} />,
                String(item.host ?? ""),
                String(item.pid ?? ""),
                formatAdminTime(String(item.lastHeartbeat ?? "")),
              ])}
            />
          </>
        )}
      </AdminPanel>

      <AdminPanel title="失败任务">
        <AdminTable
          head={["ID", "队列", "状态", "尝试", "最近错误", "操作"]}
          empty="没有失败或死信任务"
          rows={failedJobs.map((job) => [
            String(job.id ?? ""),
            String(job.queue ?? ""),
            <StatusBadge key="s" value={String(job.status ?? "")} />,
            `${String(job.attempts ?? 0)}/${String(job.maxAttempts ?? 0)}`,
            String(job.lastError ?? "—"),
            <Button key="r" type="button" size="xs" variant="outline" onClick={() => onRetryJob(Number(job.id))}>
              重试
            </Button>,
          ])}
        />
      </AdminPanel>

      <AdminPanel
        title="任务队列"
        actions={
          <select
            aria-label="任务状态"
            className="h-8 rounded-lg border border-card-border bg-background px-2 text-ui-caption"
            value={jobStatus}
            onChange={(event) => onJobStatus(event.target.value)}
          >
            <option value="">全部状态</option>
            {["pending", "running", "succeeded", "failed", "dead"].map((status) => (
              <option key={status} value={status}>{status}</option>
            ))}
          </select>
        }
      >
        <AdminTable
          head={["ID", "队列", "去重键", "状态", "尝试", "可用时间", "更新时间"]}
          rows={(jobs?.rows ?? []).map((job) => [
            String(job.id),
            job.queue,
            job.dedupeKey ?? "—",
            <StatusBadge key="s" value={job.status} />,
            `${job.attempts}/${job.maxAttempts}`,
            formatAdminTime(job.availableAt),
            formatAdminTime(job.updatedAt ?? job.createdAt),
          ])}
        />
        {jobs ? (
          <div className="mt-3">
            <Pager page={jobs.page} pageSize={jobs.pageSize} total={jobs.total} onPage={onPage} />
          </div>
        ) : null}
      </AdminPanel>

      <div className="grid gap-4 lg:grid-cols-2">
        <AdminPanel title="队列积压">
          <AdminTable
            head={["队列", "状态", "数量", "最旧可用时间"]}
            empty="无积压"
            rows={queues.map((row) => [
              String(row.queue ?? ""),
              String(row.status ?? ""),
              String(row.count ?? ""),
              formatAdminTime(String(row.oldestAvailableAt ?? "")),
            ])}
          />
        </AdminPanel>
        <AdminPanel title="节奏与异常">
          <AdminTable
            head={["维度", "状态/对象", "数量"]}
            rows={[
              ...errors.map((row) => ["失败聚合", `${String(row.queue ?? "")} · ${String(row.lastError ?? "")}`, String(row.count ?? 0)]),
              ...receipts.map((row) => ["回执", String(row.key ?? ""), String(row.count ?? "")]),
              ...deliveries.map((row) => ["投递", String(row.key ?? ""), String(row.count ?? "")]),
            ]}
          />
        </AdminPanel>
      </div>

      <div className="grid gap-4 lg:grid-cols-2">
        <AdminPanel title="最近运行记录">
          <AdminTable
            head={["任务", "状态", "开始", "结束", "错误"]}
            empty="暂无运行记录"
            rows={timeline.map((row) => [
              String(row.job ?? ""),
              <StatusBadge key="s" value={String(row.status ?? "")} />,
              formatAdminTime(String(row.startedAt ?? "")),
              formatAdminTime(String(row.finishedAt ?? "")),
              String(row.error ?? "—"),
            ])}
          />
        </AdminPanel>
        <AdminPanel title="滞后信源">
          <AdminTable
            head={["信源", "健康", "失败次数", "上次成功", "错误"]}
            empty="没有滞后信源"
            rows={lagging.map((row) => [
              String(row.name ?? row.id ?? ""),
              <StatusBadge key="s" value={String(row.health ?? "")} />,
              String(row.failCount ?? 0),
              formatAdminTime(String(row.lastOkAt ?? "")),
              String(row.lastError ?? "—"),
            ])}
          />
        </AdminPanel>
      </div>
    </div>
  );
}

export default function RunsPage() {
  const [overview, setOverview] = useState<Row | null>(null);
  const [jobs, setJobs] = useState<RunsContentProps["jobs"]>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [reason, setReason] = useState("人工运维");
  const [group, setGroup] = useState("");
  const [jobStatus, setJobStatus] = useState("");
  const [page, setPage] = useState(1);

  const load = useCallback(async (nextPage = page, nextStatus = jobStatus) => {
    setLoading(true);
    setError(null);
    try {
      const [nextOverview, nextJobs] = await Promise.all([
        hotspotAdminApi.runs.overview(),
        hotspotAdminApi.runs.jobs({
          page: nextPage,
          pageSize: 20,
          status: nextStatus || undefined,
        }),
      ]);
      setOverview(nextOverview);
      setJobs(nextJobs);
    } catch (e) {
      setError(errorMessage(e));
    } finally {
      setLoading(false);
    }
  }, [page, jobStatus]);

  useEffect(() => {
    void load();
  }, [load]);

  async function action(run: () => Promise<unknown>) {
    setError(null);
    try {
      await run();
      await load();
    } catch (e) {
      setError(errorMessage(e));
    }
  }

  return (
    <RunsContent
      overview={overview}
      jobs={jobs}
      loading={loading}
      error={error}
      reason={reason}
      group={group}
      jobStatus={jobStatus}
      onReason={setReason}
      onGroup={setGroup}
      onJobStatus={(value) => {
        setJobStatus(value);
        setPage(1);
        void load(1, value);
      }}
      onReload={() => void load()}
      onPage={(next) => {
        setPage(next);
        void load(next);
      }}
      onRetryJob={(id) => void action(() => hotspotAdminApi.runs.retryJob(id, reason))}
      onRequeueFailed={() => void action(() => hotspotAdminApi.runs.requeueFailed(group || null, reason))}
    />
  );
}
