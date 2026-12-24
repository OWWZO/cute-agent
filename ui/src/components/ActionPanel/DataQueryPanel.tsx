import { useMemo } from "react";
import { Alert } from "@/components/ui/alert";
import {
  CheckCircle2,
  Circle,
  LoaderCircle,
  XCircle,
} from "lucide-react";
import { cn } from "@/lib/utils";
import DataChat from "@/components/DataChat";
import type { PanelItemType } from "./type";
import {
  resolveDataQueryViewModel,
  type DataQueryPhaseView,
} from "./dataQueryModel";
import { SpinningIcon } from "@/components/ui/spinner";

const PHASE_ICONS = {
  pending: Circle,
  running: LoaderCircle,
  done: CheckCircle2,
  failed: XCircle,
} as const;

function PhaseTimeline({ phases }: { phases: DataQueryPhaseView[] }) {
  return (
    <ol className="flex flex-col gap-2" aria-label="问数阶段">
      {phases.map((phase) => {
        const Icon = PHASE_ICONS[phase.status];
        return (
          <li
            key={phase.key}
            className={cn(
              "flex items-center gap-2 text-ui-sm",
              phase.status === "pending" && "text-chat-text-soft/60",
              phase.status === "running" && "text-chat-text",
              phase.status === "done" && "text-chat-text-soft",
              phase.status === "failed" && "text-danger"
            )}
          >
            <SpinningIcon spinning={phase.status === "running"}>
              <Icon className="h-4 w-4 shrink-0" />
            </SpinningIcon>
            <span>{phase.label}</span>
          </li>
        );
      })}
    </ol>
  );
}

function StatusBadge({ view }: { view: ReturnType<typeof resolveDataQueryViewModel> }) {
  if (view.error) {
    return (
      <span className="rounded-full bg-danger-soft px-2 py-0.5 text-ui-xs font-normal text-danger">
        失败
      </span>
    );
  }
  if (view.loading) {
    return (
      <span className="rounded-full bg-chat-surface-soft px-2 py-0.5 text-ui-xs font-normal text-chat-text-soft">
        进行中
      </span>
    );
  }
  return (
    <span className="rounded-full bg-success-soft px-2 py-0.5 text-ui-xs font-normal text-success-text">
      已完成
    </span>
  );
}

const DataQueryPanel: CuteType.FC<{
  item: PanelItemType;
  peerItems?: PanelItemType[];
}> = ({ item, peerItems }) => {
  const view = useMemo(
    () => resolveDataQueryViewModel(item, peerItems),
    [item, peerItems]
  );

  return (
    <div className="flex h-full min-h-0 flex-col overflow-auto bg-chat-surface">
      <div className="flex items-center justify-between gap-3 border-b border-chat-border/60 px-4 py-3">
        <div className="min-w-0">
          <div className="text-ui-base font-semibold text-chat-text">
            问数 · 尝试 {view.attempt}
            {view.hasResult && !view.dryRun ? ` · ${view.rows} 行` : ""}
          </div>
          <div className="mt-0.5 truncate text-ui-sm text-chat-text-soft">
            {view.path || "自然语言取数"}
          </div>
        </div>
        <StatusBadge view={view} />
      </div>

      <div className="flex min-h-0 flex-1 flex-col gap-4 p-4">
        {view.phases.length ? (
          <section className="rounded-xl border border-chat-border/60 bg-surface-raised p-3">
            <PhaseTimeline phases={view.phases} />
          </section>
        ) : null}

        {view.sql ? (
          <section className="rounded-xl border border-chat-border/60 bg-surface-raised p-3">
            <div className="mb-2 text-ui-sm font-normal text-chat-text">
              生成的 SQL
            </div>
            <pre className="max-h-56 overflow-auto whitespace-pre-wrap break-words rounded-lg bg-chat-surface-soft p-3 font-mono text-ui-caption leading-5 text-chat-text">
              {view.sql}
            </pre>
          </section>
        ) : null}

        {view.error ? (
          <Alert variant="destructive" className="rounded-xl border border-danger/20 bg-danger-soft p-3 text-ui-sm text-danger">
            <div className="font-normal">取数失败</div>
            <div className="mt-1 whitespace-pre-wrap break-words">{view.error}</div>
          </Alert>
        ) : view.dryRun ? (
          <div className="flex min-h-24 items-center justify-center rounded-xl border border-chat-border bg-surface-raised px-4 text-center text-ui-sm text-chat-text-soft">
            静态校验通过，未连接数据库
          </div>
        ) : view.hasResult ? (
          <section className="min-w-0">
            <DataChat data={view.chartConfig} compact />
          </section>
        ) : view.loading ? (
          <div className="flex min-h-40 items-center justify-center rounded-xl border border-dashed border-chat-border bg-surface-raised text-ui-sm text-chat-text-soft">
            正在准备结果…
          </div>
        ) : (
          <div className="flex min-h-40 items-center justify-center rounded-xl border border-dashed border-chat-border bg-surface-raised text-ui-sm text-chat-text-soft">
            本次查询没有可展示的数据
          </div>
        )}

        {view.path ? (
          <footer className="flex flex-wrap items-center gap-2 border-t border-chat-border/60 pt-3 text-ui-sm text-chat-text-soft">
            <span>
              共 {view.rows} 行
              {view.previewRows ? `，预览 ${view.previewRows} 行` : ""}
            </span>
            {view.previewTruncated ? (
              <span className="text-warning">
                仅预览前 {view.previewRows} 行
              </span>
            ) : view.truncated ? (
              <span className="text-warning">
                结果已按 maxRows 截断
              </span>
            ) : null}
            <span className="ml-auto font-mono">{view.path}</span>
          </footer>
        ) : null}
      </div>
    </div>
  );
};

DataQueryPanel.displayName = "DataQueryPanel";

export default DataQueryPanel;
