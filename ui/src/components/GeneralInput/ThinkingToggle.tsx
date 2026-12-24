import { useEffect } from "react";
import { Lightbulb } from "lucide-react";
import { useDelayedUnmount } from "@/hooks/useDelayedUnmount";
import { DURATION } from "@/lib/motion";
import { cn } from "@/lib/utils";

import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuLabel,
  DropdownMenuRadioGroup,
  DropdownMenuRadioItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { SimpleTooltip } from "@/components/ui/tooltip";

export type ThinkingEffort = "low" | "medium" | "high" | null;

type Props = {
  /** 当前模型是否声明支持思考；false 时不渲染 */
  supported: boolean;
  thinking: boolean;
  effort: ThinkingEffort;
  onChange: (thinking: boolean, effort: ThinkingEffort) => void;
  disabled?: boolean;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  triggerClassName?: (active?: boolean, disabled?: boolean) => string;
};

/** 未传 triggerClassName 时的独立使用样式（与工具条按钮同一套视觉）。 */
const DEFAULT_TRIGGER_CLASS =
  "inline-flex h-8 items-center gap-1 rounded-md px-2 text-ui-sm text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground disabled:opacity-40";

const OPTIONS: Array<{ key: ThinkingEffort; label: string }> = [
  {
    key: null,
    label: "关闭"
  },
  {
    key: "low",
    label: "低"
  },
  {
    key: "medium",
    label: "中"
  },
  {
    key: "high",
    label: "高"
  },
];

/** RadioGroup value 是字符串：关闭档用 "off" 占位，其余直接用 effort。 */
export function thinkingRadioValue(
  thinking: boolean,
  effort: ThinkingEffort
): string {
  return thinking && effort ? effort : "off";
}

export function parseThinkingRadioValue(value: string): {
  thinking: boolean;
  effort: ThinkingEffort;
} {
  return value === "low" || value === "medium" || value === "high"
    ? { thinking: true, effort: value }
    : { thinking: false, effort: null };
}

const ThinkingToggle: CuteType.FC<Props> = ({
  supported,
  thinking,
  effort,
  onChange,
  disabled,
  open,
  onOpenChange,
  triggerClassName,
}) => {
  // 模型切到不支持思考时不瞬灭：横向收缩退出交代去向，菜单同步关闭。
  const presence = useDelayedUnmount(supported, DURATION.dropdown * 1000);
  useEffect(() => {
    if (!supported && open) {
      onOpenChange(false);
    }
  }, [supported, open, onOpenChange]);
  if (!presence.mounted) return null;

  const label = thinking
    ? OPTIONS.find((o) => o.key === effort)?.label ?? "开"
    : null;

  return (
    <span
      className="cute-presence-x"
      data-present={!presence.leaving}
      aria-hidden={presence.leaving || undefined}
    >
      <span className="cute-presence-x-inner">
    <DropdownMenu open={open && !presence.leaving} onOpenChange={onOpenChange}>
      <SimpleTooltip label={thinking ? `深度思考：${label}` : "开启深度思考"}>
        <span className="inline-flex">
          <DropdownMenuTrigger asChild>
            <button
              type="button"
              disabled={disabled || presence.leaving}
              tabIndex={presence.leaving ? -1 : undefined}
              className={
                triggerClassName
                  ? triggerClassName(thinking, disabled)
                  : DEFAULT_TRIGGER_CLASS
              }
            >
              <Lightbulb
                className={cn(
                  "size-3.5 shrink-0 transition-transform duration-[var(--duration-feedback)] ease-out motion-reduce:transition-none",
                  thinking && "scale-110"
                )}
              />
              <span
                key={label ?? "思考"}
                className="cute-stage-in whitespace-nowrap"
              >
                {label ? (
                  <span className="text-ui-sm font-normal">{label}</span>
                ) : (
                  <span className="cute-composer-tool-label truncate">思考</span>
                )}
              </span>
            </button>
          </DropdownMenuTrigger>
        </span>
      </SimpleTooltip>
      <DropdownMenuContent
        align="start"
        side="bottom"
        sideOffset={10}
        className="w-[140px] p-1"
      >
        <DropdownMenuLabel className="px-2 pb-1 pt-1.5 text-ui-sm font-semibold text-foreground-subtle">
          深度思考
        </DropdownMenuLabel>
        {/* 真 RadioItem：方向键 / typeahead / aria-checked 都由 Radix 给，
            勾在右侧指示器位，选中底色与键盘焦点底色分开。 */}
        <DropdownMenuRadioGroup
          value={thinkingRadioValue(thinking, effort)}
          onValueChange={(next) => {
            const parsed = parseThinkingRadioValue(next);
            onChange(parsed.thinking, parsed.effort);
            onOpenChange(false);
          }}
        >
          {OPTIONS.map((o) => (
            <DropdownMenuRadioItem
              key={o.label}
              value={o.key ?? "off"}
              textValue={o.label}
              className="rounded-[10px] py-1.5 pl-2 text-ui-sm data-[state=checked]:bg-hover"
            >
              {o.label}
            </DropdownMenuRadioItem>
          ))}
        </DropdownMenuRadioGroup>
      </DropdownMenuContent>
    </DropdownMenu>
      </span>
    </span>
  );
};

export default ThinkingToggle;
