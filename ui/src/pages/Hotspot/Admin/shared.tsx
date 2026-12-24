import type { ReactNode } from "react";
import { Loader2 } from "lucide-react";
import { Button } from "@/components/ui/button";
import { cn } from "@/lib/utils";

export function formatAdminTime(value?: string | null): string {
  if (!value) {
    return "—";
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return String(value);
  }
  return new Intl.DateTimeFormat("zh-CN", {
    timeZone: "Asia/Shanghai",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
  }).format(date);
}

export function AdminPanel({
  title,
  actions,
  children,
  className,
}: {
  title: string;
  actions?: ReactNode;
  children: ReactNode;
  className?: string;
}) {
  return (
    <section className={cn("rounded-xl border border-card-border bg-surface p-4", className)}>
      <div className="mb-3 flex flex-wrap items-center gap-2">
        <h2 className="text-ui-base font-semibold text-foreground">{title}</h2>
        {actions ? <div className="ml-auto flex flex-wrap items-center gap-2">{actions}</div> : null}
      </div>
      {children}
    </section>
  );
}

export function AdminLoading({ label = "加载中…" }: { label?: string }) {
  return (
    <div className="flex items-center gap-2 py-6 text-ui-caption text-foreground-subtle">
      <Loader2 className="size-4 animate-spin" />
      <span>{label}</span>
    </div>
  );
}

export function AdminNotice({
  tone = "error",
  children,
  onRetry,
}: {
  tone?: "error" | "info";
  children: ReactNode;
  onRetry?: () => void;
}) {
  return (
    <div
      role={tone === "error" ? "alert" : "status"}
      className={cn(
        "flex items-center gap-2 rounded-lg border px-3 py-2 text-ui-caption",
        tone === "error"
          ? "border-danger/30 bg-danger/5 text-danger"
          : "border-card-border bg-muted text-foreground-subtle"
      )}
    >
      <span>{children}</span>
      {onRetry ? (
        <Button type="button" variant="outline" size="xs" className="ml-auto" onClick={onRetry}>
          重试
        </Button>
      ) : null}
    </div>
  );
}

export function Pager({
  page,
  pageSize,
  total,
  onPage,
}: {
  page: number;
  pageSize: number;
  total: number;
  onPage: (page: number) => void;
}) {
  const pages = Math.max(1, Math.ceil(total / Math.max(1, pageSize)));
  if (pages <= 1) {
    return <p className="text-ui-sm text-foreground-subtle">共 {total} 条</p>;
  }
  return (
    <div className="flex items-center gap-2 text-ui-sm text-foreground-subtle">
      <span>共 {total} 条 · 第 {page}/{pages} 页</span>
      <Button type="button" variant="outline" size="xs" disabled={page <= 1} onClick={() => onPage(page - 1)}>
        上一页
      </Button>
      <Button type="button" variant="outline" size="xs" disabled={page >= pages} onClick={() => onPage(page + 1)}>
        下一页
      </Button>
    </div>
  );
}

export function StatusBadge({ value }: { value?: string | null }) {
  const text = value || "unknown";
  const tone =
    ["ok", "succeeded", "public", "resolved", "enabled"].includes(text)
      ? "text-foreground"
      : ["failed", "failing", "dead", "withdrawn", "spam"].includes(text)
        ? "text-danger"
        : "text-foreground-subtle";
  return (
    <span className={cn("rounded-full bg-muted px-2 py-0.5 text-ui-sm", tone)}>{text}</span>
  );
}

export function AdminTable({
  head,
  rows,
  empty = "暂无数据",
}: {
  head: string[];
  rows: ReactNode[][];
  empty?: string;
}) {
  return (
    <div className="overflow-x-auto">
      <table className="w-full min-w-[640px] border-collapse text-left text-ui-caption">
        <thead>
          <tr className="border-b border-card-border text-foreground-subtle">
            {head.map((column) => (
              <th key={column} className="px-2 py-2 font-semibold">
                {column}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.length === 0 ? (
            <tr>
              <td colSpan={head.length} className="px-2 py-6 text-center text-foreground-subtle">
                {empty}
              </td>
            </tr>
          ) : (
            rows.map((row, index) => (
              <tr key={index} className="border-b border-card-border/60 align-top">
                {row.map((cell, cellIndex) => (
                  <td key={cellIndex} className="px-2 py-2 text-foreground">
                    {cell}
                  </td>
                ))}
              </tr>
            ))
          )}
        </tbody>
      </table>
    </div>
  );
}

export function errorMessage(error: unknown): string {
  if (error instanceof Error) {
    return error.message;
  }
  return "请求失败";
}
