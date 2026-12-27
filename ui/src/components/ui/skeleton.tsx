import type { CSSProperties } from "react";

import { cn } from "@/lib/utils";

/**
 * 骨架占位块（P1 骨架同构）：与真实卡片同尺寸占位，shimmer 1.2s
 * （.cute-skeleton，global.css）。骨架在场时不再叠 spinner，
 * 加载反馈只留一种；reduced-motion 时 shimmer 关掉只剩静态底色。
 */
export function Skeleton({
  className,
  style,
}: {
  className?: string;
  style?: CSSProperties;
}) {
  return (
    <span aria-hidden="true" className={cn("cute-skeleton block", className)} style={style} />
  );
}

/** 会话行骨架：与侧栏会话行同构（标题行 + 次级行），替代「加载中...」小灰字。 */
export function SessionRowSkeleton({ count = 6 }: { count?: number }) {
  return (
    <div role="status" aria-label="会话列表加载中" className="flex flex-col gap-1 px-2 py-1">
      {[72, 56, 64, 48, 68, 52].slice(0, count).map((width, index) => (
        <div key={index} aria-hidden="true" className="rounded-lg px-2 py-2">
          <Skeleton className="h-3.5" style={{ width: `${width}%` }} />
          <Skeleton className="mt-2 h-3 w-2/3" />
        </div>
      ))}
    </div>
  );
}

/** 工作区外壳骨架：侧栏与内容框架先就位，避免首次进入懒加载路由时白屏只剩一颗加载球。 */
export function WorkspaceShellSkeleton() {
  return (
    <div
      role="status"
      aria-label="正在打开工作台"
      className="flex h-full w-full bg-[var(--apple-bg)]"
    >
      <div className="hidden h-full w-[var(--apple-sidebar-width)] shrink-0 flex-col border-r border-[var(--apple-separator)] bg-[var(--apple-sidebar)] px-4 pt-6 lg:flex">
        <Skeleton className="h-5 w-16" />
        <div className="mt-8 space-y-2.5">
          <Skeleton className="h-8 w-full" />
          <Skeleton className="h-8 w-11/12" />
          <Skeleton className="h-8 w-full" />
          <Skeleton className="h-8 w-10/12" />
        </div>
        <Skeleton className="mt-8 h-3 w-16" />
        <div className="mt-3 space-y-3">
          <Skeleton className="h-4 w-4/5" />
          <Skeleton className="h-4 w-3/5" />
          <Skeleton className="h-4 w-4/6" />
        </div>
      </div>
      <div className="flex min-w-0 flex-1 flex-col px-6 pt-6 sm:px-10">
        <div className="flex items-center gap-3">
          <Skeleton className="size-9 rounded-full" />
          <Skeleton className="h-7 w-40" />
        </div>
        <Skeleton className="mt-4 h-4 w-64" />
        <div className="mt-8 space-y-3">
          <Skeleton className="h-24 w-full rounded-[18px]" />
          <Skeleton className="h-24 w-full rounded-[18px]" />
        </div>
      </div>
    </div>
  );
}
