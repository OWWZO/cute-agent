import { Lock, WifiOff, type LucideIcon } from "lucide-react";
import type { ComponentProps, ReactNode } from "react";

import { cn } from "@/lib/utils";

/** 同一 variant 的所有尺寸/间距集中在这里，新增变体只改此表 */
const EMPTY_STATE_VARIANTS = {
  default: {
    root: "px-4 py-12",
    icon: "mb-4 h-12 w-12",
    iconSize: "h-6 w-6",
    title: "text-[length:var(--content-font-size)]",
    description: "text-ui-caption",
    action: "mt-4",
  },
  compact: {
    root: "px-4 py-6",
    icon: "mb-3 h-9 w-9",
    iconSize: "h-[18px] w-[18px]",
    title: "text-ui-base",
    description: "text-ui-sm",
    action: "mt-3",
  },
  /** 离线/无权限通用档：与 compact 同密度，标题+说明+重试，不造插画。 */
  unavailable: {
    root: "px-4 py-6",
    icon: "mb-3 h-9 w-9",
    iconSize: "h-[18px] w-[18px]",
    title: "text-ui-base",
    description: "text-ui-sm",
    action: "mt-3",
  },
} as const;

export type EmptyStateVariant =
  | keyof typeof EMPTY_STATE_VARIANTS
  | "row"
  | "menu";

/** unavailable 档的成因：决定默认图标与默认文案，调用方可覆盖。 */
export type EmptyStateUnavailableKind = "offline" | "forbidden" | "error";

const UNAVAILABLE_DEFAULTS: Record<
  EmptyStateUnavailableKind,
  { icon: LucideIcon; title: string; description: string }
> = {
  offline: {
    icon: WifiOff,
    title: "当前离线",
    description: "网络恢复后重试，本地内容不受影响。",
  },
  forbidden: {
    icon: Lock,
    title: "没有访问权限",
    description: "当前账号无权查看这里的内容。",
  },
  error: {
    icon: WifiOff,
    title: "加载失败",
    description: "请稍后重试。",
  },
};

export interface EmptyStateProps extends Omit<ComponentProps<"div">, "title"> {
  icon?: LucideIcon;
  title?: ReactNode;
  description?: ReactNode;
  action?: ReactNode;
  /**
   * default/compact：居中块；row：行级弱灰文字+行尾动作；
   * menu：菜单内一行灰字；unavailable：离线/无权限/失败通用档。
   */
  variant?: EmptyStateVariant;
  /** 仅 variant="unavailable" 时生效。 */
  unavailableKind?: EmptyStateUnavailableKind;
  /** 标题标签，默认 h3；row/menu 档忽略，恒为行内文字。 */
  titleAs?: "h1" | "h2" | "h3" | "h4";
}

function EmptyState({
  icon,
  title,
  description,
  action,
  variant = "default",
  unavailableKind = "error",
  titleAs: TitleTag = "h3",
  className,
  ...props
}: EmptyStateProps) {
  if (variant === "menu") {
    return (
      <div
        data-slot="empty-state"
        data-variant="menu"
        className={cn(
          "px-2 py-2 text-ui-sm text-chat-text-muted",
          className
        )}
        {...props}
      >
        {title}
        {description ? <span className="ml-1">{description}</span> : null}
      </div>
    );
  }

  if (variant === "row") {
    return (
      <div
        data-slot="empty-state"
        data-variant="row"
        className={cn(
          "flex min-h-9 items-center gap-2 px-3 py-2 text-ui-sm text-chat-text-muted",
          className
        )}
        {...props}
      >
        <span className="min-w-0">
          {title}
          {description ? (
            <span className="ml-1 text-chat-text-soft">{description}</span>
          ) : null}
        </span>
        {action ? <span className="ml-auto shrink-0">{action}</span> : null}
      </div>
    );
  }

  const styles = EMPTY_STATE_VARIANTS[variant];
  const defaults =
    variant === "unavailable" ? UNAVAILABLE_DEFAULTS[unavailableKind] : null;
  const Icon = icon ?? defaults?.icon;
  const resolvedTitle = title ?? defaults?.title;
  const resolvedDescription = description ?? defaults?.description;

  return (
    <div
      data-slot="empty-state"
      data-variant={variant}
      className={cn(
        "cute-empty-enter flex flex-col items-center justify-center text-center",
        styles.root,
        className
      )}
      {...props}
    >
      {Icon && (
        <div
          className={cn(
            "flex items-center justify-center rounded-full bg-[var(--apple-fill-2)] text-[var(--apple-label-3)]",
            styles.icon
          )}
        >
          <Icon className={styles.iconSize} />
        </div>
      )}
      {resolvedTitle && (
        <TitleTag
          className={cn(
            "font-semibold text-chat-text",
            styles.title
          )}
        >
          {resolvedTitle}
        </TitleTag>
      )}
      {resolvedDescription && (
        <p
          className={cn(
            "mt-1 text-chat-text-muted",
            styles.description
          )}
        >
          {resolvedDescription}
        </p>
      )}
      {action && <div className={styles.action}>{action}</div>}
    </div>
  );
}

export { EmptyState };
