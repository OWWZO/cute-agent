import { ChevronLeft } from "lucide-react";
import { cn } from "@/lib/utils";

interface ActionViewFrameProps {
  titleNode?: React.ReactNode;
  onClickTitle?: () => void;
  footer?: React.ReactNode;
  children: React.ReactNode;
  /** 内容区（内层滚动容器）的样式；frame 本体的布局由组件自己固定。 */
  contentClassName?: string;
}

const ActionViewFrame: React.FC<ActionViewFrameProps> = ({
  children,
  contentClassName,
  titleNode,
  footer,
  onClickTitle,
}) => {
  return (
    <div className="flex h-full flex-col">
      {/* Header — 与 `ActionView` 顶栏同规格：不画分隔线，层级交给间距。 */}
      {titleNode && (
        <div className="flex h-10 shrink-0 items-center gap-1 px-2">
          <button
            aria-label="返回"
            onClick={onClickTitle}
            className="flex h-7 w-7 shrink-0 items-center justify-center rounded-lg text-foreground-subtle transition-colors hover:bg-surface-hover hover:text-foreground active:scale-[0.97]"
            type="button"
          >
            <ChevronLeft className="size-4" />
          </button>
          <div className="min-w-0 flex-1 truncate px-1 text-ui-base text-foreground">
            {titleNode}
          </div>
        </div>
      )}

      {/* Content */}
      <div
        className={cn(
          "flex-1 overflow-auto [scrollbar-gutter:stable]",
          contentClassName
        )}
      >
        {children}
      </div>

      {/* Footer */}
      {footer}
    </div>
  );
};

export default ActionViewFrame;
