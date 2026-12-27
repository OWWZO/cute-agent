// Admin shared pieces in the AIHOT admin shell style (adapted, MIT).
import type { ReactNode } from "react";
import { Badge, buttonClass } from "../Public/shell/ui";

export function formatAdminTime(value?: string | null): string {
  if (!value) return "—";
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return String(value);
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
  className = "",
}: {
  title: string;
  actions?: ReactNode;
  children: ReactNode;
  className?: string;
}) {
  return (
    <section className={`hs-card p-4 hs-lg:p-5 ${className}`}>
      <div className="mb-3 flex flex-wrap items-center gap-2">
        <h2 className="text-ui-lg font-semibold text-foreground">{title}</h2>
        {actions ? <div className="ml-auto flex flex-wrap items-center gap-2">{actions}</div> : null}
      </div>
      {children}
    </section>
  );
}

export function AdminLoading({ label = "加载中…" }: { label?: string }) {
  return (
    <div className="flex items-center gap-2 py-6 text-ui-caption text-foreground-subtle" role="status">
      <span className="live-dot text-action" aria-hidden="true" />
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
      className={`flex items-center gap-2 rounded-sm border px-3 py-2 text-ui-caption ${
        tone === "error"
          ? "border-danger/30/30 bg-danger-soft text-danger"
          : "border-line bg-fill-2 text-foreground-subtle"
      }`}
    >
      <span>{children}</span>
      {onRetry ? (
        <button type="button" onClick={onRetry} className={`${buttonClass("secondary", "sm")} ml-auto`}>
          重试
        </button>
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
  const btn =
    "inline-flex h-9 items-center rounded-full border border-line-strong bg-card px-3 text-ui-caption text-foreground transition-colors hover:border-line-strong hover:text-foreground disabled:opacity-40";
  return (
    <div className="flex items-center gap-2 text-ui-sm text-foreground-subtle">
      <span>
        共 {total} 条 · 第 {page}/{pages} 页
      </span>
      <button type="button" className={btn} disabled={page <= 1} onClick={() => onPage(page - 1)}>
        上一页
      </button>
      <button type="button" className={btn} disabled={page >= pages} onClick={() => onPage(page + 1)}>
        下一页
      </button>
    </div>
  );
}

export function StatusBadge({ value }: { value?: string | null }) {
  const text = value || "unknown";
  const tone = ["ok", "succeeded", "public", "resolved", "enabled"].includes(text)
    ? "ok"
    : ["failed", "failing", "dead", "withdrawn", "spam"].includes(text)
      ? "hot"
      : "neutral";
  return <Badge tone={tone}>{text}</Badge>;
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
    <div className="scrollbar-thin overflow-x-auto">
      <table className="w-full min-w-[640px] border-collapse text-left text-ui-caption">
        <thead>
          <tr className="border-b border-line text-foreground-subtle">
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
              <tr key={index} className="border-b border-line/60 align-top transition-colors hover:bg-surface-sunken/60">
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
  if (error instanceof Error) return error.message;
  return "请求失败";
}
