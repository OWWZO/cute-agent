import { useMemo } from "react";
import {
  CheckCircle2,
  Circle,
  LoaderCircle,
  XCircle,
} from "lucide-react";
import { cn } from "@/lib/utils";
import DataChat from "@/components/DataChat";
import { getPrimaryTaskFile } from "@/utils/taskArtifacts";
import type { PanelItemType } from "./type";
import {
  resolveDataQueryViewModel,
  type DataQueryPhaseView,
} from "./dataQueryModel";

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
              phase.status === "pending" && "text-[var(--chat-text-soft)]/60",
              phase.status === "running" && "text-[var(--chat-text)]",
              phase.status === "done" && "text-[var(--chat-text-soft)]",
              phase.status === "failed" && "text-[var(--color-danger)]"
            )}
          >
            <Icon
              className={cn(
                "h-4 w-4 shrink-0",
                phase.status === "running" && "animate-spin"
              )}
            />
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
      <span className="rounded-full bg-[var(--color-danger-soft)] px-2 py-0.5 text-ui-xs font-medium text-[var(--color-danger)]">
        失败
      </span>
    );
  }
  if (view.loading) {
    return (
      <span className="rounded-full bg-[var(--chat-surface-soft)] px-2 py-0.5 text-ui-xs font-medium text-[var(--chat-text-soft)]">
        进行中
      </span>
    );
  }
  return (
    <span className="rounded-full bg-[var(--color-success-soft)] px-2 py-0.5 text-ui-xs font-medium text-[var(--color-success)]">
      已完成
    </span>
  );
}

const DataQueryPanel: CuteType.FC<{ taskItem: PanelItemType }> = ({ taskItem }) => {
  const view = useMemo(() => resolveDataQueryViewModel(taskItem), [taskItem]);
  const primaryFile = useMemo(() => getPrimaryTaskFile(taskItem), [taskItem]);
  const downloadUrl = primaryFile?.downloadUrl || primaryFile?.url || "";

  return (
    <div className="flex h-full min-h-0 flex-col overflow-auto bg-[var(--chat-surface)]">
      <div className="flex items-center justify-between gap-3 border-b border-[var(--chat-border)]/60 px-4 py-3">
        <div className="min-w-0">
          <div className="text-ui-base font-semibold text-[var(--chat-text)]">
            问数
          </div>
          <div className="mt-0.5 truncate text-ui-xs text-[var(--chat-text-soft)]">
            {view.path || "自然语言取数"}
          </div>
        </div>
        <StatusBadge view={view} />
      </div>

      <div className="flex min-h-0 flex-1 flex-col gap-4 p-4">
        <section className="rounded-xl border border-[var(--chat-border)]/60 bg-white p-3">
          <PhaseTimeline phases={view.phases} />
        </section>

        {view.think ? (
          <details
            className="rounded-xl border border-[var(--chat-border)]/60 bg-white p-3"
            open
          >
            <summary className="cursor-pointer text-ui-sm font-medium text-[var(--chat-text)]">
              思考过程
            </summary>
            <pre className="mt-2 max-h-48 overflow-auto whitespace-pre-wrap break-words text-ui-xs leading-5 text-[var(--chat-text-soft)]">
              {view.think}
            </pre>
          </details>
        ) : null}

        {view.sql ? (
          <section className="rounded-xl border border-[var(--chat-border)]/60 bg-white p-3">
            <div className="mb-2 text-ui-sm font-medium text-[var(--chat-text)]">
              生成的 SQL
            </div>
            <pre className="max-h-56 overflow-auto whitespace-pre-wrap break-words rounded-lg bg-[var(--chat-surface-soft)] p-3 font-mono text-ui-xs leading-5 text-[var(--chat-text)]">
              {view.sql}
            </pre>
          </section>
        ) : null}

        {view.error ? (
          <section className="rounded-xl border border-[var(--color-danger)]/20 bg-[var(--color-danger-soft)] p-3 text-ui-sm text-[var(--color-danger)]">
            <div className="font-medium">取数失败</div>
            <div className="mt-1 whitespace-pre-wrap break-words">{view.error}</div>
          </section>
        ) : view.hasResult ? (
          <section className="min-w-0">
            <DataChat data={view.chartConfig} compact />
          </section>
        ) : view.loading ? (
          <div className="flex min-h-40 items-center justify-center rounded-xl border border-dashed border-[var(--chat-border)] bg-white text-ui-sm text-[var(--chat-text-soft)]">
            正在准备结果…
          </div>
        ) : (
          <div className="flex min-h-40 items-center justify-center rounded-xl border border-dashed border-[var(--chat-border)] bg-white text-ui-sm text-[var(--chat-text-soft)]">
            本次查询没有可展示的数据
          </div>
        )}

        {view.path ? (
          <footer className="flex flex-wrap items-center gap-2 border-t border-[var(--chat-border)]/60 pt-3 text-ui-xs text-[var(--chat-text-soft)]">
            <span>
              共 {view.rows} 行
              {view.previewRows ? `，预览 ${view.previewRows} 行` : ""}
            </span>
            {view.previewTruncated ? (
              <span className="text-[var(--color-warning)]">
                仅预览前 {view.previewRows} 行，完整数据请下载 CSV
              </span>
            ) : view.truncated ? (
              <span className="text-[var(--color-warning)]">
                结果已按 maxRows 截断，完整数据请下载 CSV
              </span>
            ) : null}
            {downloadUrl ? (
              <a
                className="ml-auto rounded-md border border-[var(--chat-border)] px-2 py-1 text-[var(--chat-text)] transition-colors hover:bg-[var(--chat-surface-soft)]"
                href={downloadUrl}
                download
              >
                下载 CSV
              </a>
            ) : (
              <span className="ml-auto font-mono">{view.path}</span>
            )}
          </footer>
        ) : null}
      </div>
    </div>
  );
};

DataQueryPanel.displayName = "DataQueryPanel";

export default DataQueryPanel;
