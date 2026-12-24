import { useState } from "react";
import { ChevronDownIcon, Clock3, Zap } from "lucide-react";

import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuLabel,
  DropdownMenuRadioGroup,
  DropdownMenuRadioItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { cn } from "@/lib/utils";

export type DeliveryMode = "guide" | "queue";

type Props = {
  mode: DeliveryMode;
  onChange: (mode: DeliveryMode) => void;
  /** 带附件时只能排队（服务端无附件注入接口）。 */
  guideDisabledReason?: string | null;
  disabled?: boolean;
};

const OPTIONS: Array<{
  value: DeliveryMode;
  label: string;
  description: string;
  Icon: typeof Zap;
}> = [
  {
    value: "guide",
    label: "立即指导",
    description: "发送后立即作为指导送达当前任务",
    Icon: Zap,
  },
  {
    value: "queue",
    label: "本轮后排队",
    description: "保存在本机，本轮结束后自动发送",
    Icon: Clock3,
  },
];

/**
 * busy 时的发送方式选择。放在输入栏底部右侧、停止/发送键旁——
 * 它决定的是「按下发送后这条消息去哪」，与发送键同组；
 * 不再横在文本区与工具栏之间占一整行。触发器只显示当前模式
 * （单行不换行），两种方式的说明收进菜单。
 */
export default function DeliveryModePicker({
  mode,
  onChange,
  guideDisabledReason,
  disabled,
}: Props) {
  const [open, setOpen] = useState(false);
  const current = OPTIONS.find((option) => option.value === mode) ?? OPTIONS[0];
  const CurrentIcon = current.Icon;

  return (
    <DropdownMenu open={open} onOpenChange={setOpen}>
      <SimpleTooltip
        suppressed={open}
        label={
          guideDisabledReason
            ? guideDisabledReason
            : `发送方式：${current.label}，点击切换`
        }
      >
        <span className="inline-flex">
          <DropdownMenuTrigger asChild>
            <button
              type="button"
              disabled={disabled}
              data-testid="composer-delivery-mode"
              aria-label={`发送方式：${current.label}，点击切换`}
              className={cn(
                // 定宽：立即指导/本轮后排队切换不撑宽右组。
                "cute-composer-tool inline-flex h-8 w-[132px] shrink-0 items-center justify-center gap-1 whitespace-nowrap rounded-full bg-surface-sunken px-3 text-ui-base font-normal text-foreground transition-colors hover:bg-hover",
                "disabled:cursor-not-allowed disabled:opacity-45"
              )}
            >
              <span key={mode} className="cute-icon-swap shrink-0">
                <CurrentIcon className="size-3.5" strokeWidth={2} />
              </span>
              <span key={current.label} className="cute-stage-in whitespace-nowrap">
                {current.label}
              </span>
              <ChevronDownIcon
                className={cn(
                  "size-3.5 shrink-0 text-foreground-subtle transition-transform duration-[var(--duration-feedback)] ease-out motion-reduce:transition-none",
                  open && "rotate-180"
                )}
              />
            </button>
          </DropdownMenuTrigger>
        </span>
      </SimpleTooltip>
      <DropdownMenuContent
        align="end"
        side="top"
        sideOffset={10}
        className="w-[260px] p-1"
      >
        <DropdownMenuLabel className="px-2 pb-1 pt-2 text-ui-sm font-semibold text-foreground-subtle">
          发送方式
        </DropdownMenuLabel>
        <DropdownMenuRadioGroup
          value={mode}
          onValueChange={(value) => {
            onChange(value as DeliveryMode);
            setOpen(false);
          }}
          className="space-y-0.5"
        >
          {OPTIONS.map(({ value, label, description, Icon }) => {
            const optionDisabled =
              value === "guide" && Boolean(guideDisabledReason);
            return (
              <DropdownMenuRadioItem
                key={value}
                value={value}
                disabled={optionDisabled}
                textValue={label}
                className="items-start gap-2 rounded-[11px] py-2 pl-2 pr-9 data-[state=checked]:bg-hover [&_[data-slot=dropdown-menu-radio-item-indicator]]:top-3"
              >
                <Icon
                  className="mt-1 size-4 shrink-0 text-foreground-subtle"
                  strokeWidth={2}
                />
                <span className="min-w-0">
                  <span className="block whitespace-nowrap text-ui-base text-foreground">
                    {label}
                  </span>
                  <span className="block text-ui-sm leading-5 text-foreground-subtle">
                    {optionDisabled ? guideDisabledReason : description}
                  </span>
                </span>
              </DropdownMenuRadioItem>
            );
          })}
        </DropdownMenuRadioGroup>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}
