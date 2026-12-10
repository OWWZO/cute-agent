import { useEffect, useState, type ReactNode } from "react";
import { ChevronRightIcon } from "lucide-react";
import { cn } from "@/lib/utils";
import { usePinScrollOnToggle } from "@/hooks/usePinScrollOnToggle";

export function ToolGroup({
  title,
  count,
  defaultOpen = true,
  children,
}: {
  /**
   * 组标题。**必须由 `agentProcessModel.buildGroupTitle()` 统一生成**
   * （「执行了 N 个步骤」/「正在执行 · N 个步骤」），不要在这里另拼文案 ——
   * 曾经这里硬编码「N 个工具 · 已完成」，导致纯工具组和混合组出现两套 UI。
   */
  title: string;
  /** 仅用于无障碍标签。 */
  count: number;
  defaultOpen?: boolean;
  children: ReactNode;
}) {
  const [open, setOpen] = useState(defaultOpen);
  /**
   * 关闭时先保留 children 走完 grid 收起动画，再真正卸载。
   *
   * 常驻挂载会让收起组继续参与 React 协调；立刻卸载又会吃掉
   * `.kimi-tool-group-body` 的 grid-template-rows 过渡。这里两者都保留。
   */
  const [contentMounted, setContentMounted] = useState(defaultOpen);
  const [headRef, pinScroll] = usePinScrollOnToggle<HTMLButtonElement>();

  useEffect(() => {
    if (open) {
      setContentMounted(true);
      return;
    }
    // --duration-base 是 160ms；多留一帧，避免卸载抢在过渡结束前。
    const timer = setTimeout(() => setContentMounted(false), 180);
    return () => clearTimeout(timer);
  }, [open]);

  return (
    <div className={cn("kimi-tool-group", open && "is-open")}>
      <button
        ref={headRef}
        type="button"
        className="kimi-tool-group-head"
        aria-expanded={open}
        aria-label={`${title}（${count} 个工具）`}
        onClick={() => {
          setOpen((v) => !v);
          pinScroll();
        }}
      >
        <span className="kimi-tool-group-title">{title}</span>
        <ChevronRightIcon className="kimi-tool-group-chevron size-3.5" />
      </button>
      <div
        className={cn("kimi-tool-group-body", open && "is-open")}
        inert={!open ? true : undefined}
      >
        <div className="kimi-tool-group-body-inner">
          {contentMounted ? children : null}
        </div>
      </div>
    </div>
  );
}
