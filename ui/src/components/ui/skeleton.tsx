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
