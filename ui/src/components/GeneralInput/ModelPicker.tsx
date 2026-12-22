import { CheckIcon, ChevronDownIcon, Cpu } from "lucide-react";

import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { cn } from "@/lib/utils";
import type { CatalogModelRecord } from "@/services/catalog";

type Props = {
  models: CatalogModelRecord[];
  value: string;
  onChange: (modelId: string) => void;
  disabled?: boolean;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  triggerClassName?: (active?: boolean, disabled?: boolean) => string;
};

const matchesSelectedModel = (model: CatalogModelRecord, value: string) =>
  model.modelId === value || model.modelName === value;

/**
 * 展示名剥掉分组/供应商前缀（group/model、[group] model）；
 * 标题与副标题都走这里，原始 modelId 只留在 title 提示里可核对。
 */
export function displayModelName(raw: string): string {
  const trimmed = raw.trim().replace(/^\[[^\]]+\]\s*/, "");
  const slash = trimmed.lastIndexOf("/");
  const name = slash >= 0 ? trimmed.slice(slash + 1).trim() : trimmed;
  return name || raw.trim();
}

/**
 * 菜单副标题：modelId 剥前缀后若只剩 group 这类分组占位、或与标题
 * 重复，就不再展示，只留思考/上下文信息（原始 id 在 title 里核对）。
 */
export function modelMenuSubtitle(model: CatalogModelRecord): string {
  const title = displayModelName(model.modelName || model.modelId);
  const idPart = displayModelName(model.modelId);
  const parts: string[] = [];
  if (idPart && idPart !== "group" && idPart !== title) parts.push(idPart);
  if (model.supportsThinking) parts.push("思考");
  if (model.contextWindow) {
    parts.push(`${(model.contextWindow / 1000).toFixed(0)}k`);
  }
  return parts.join(" · ");
}

const ModelPicker: CuteType.FC<Props> = ({
  models,
  value,
  onChange,
  disabled,
  open,
  onOpenChange,
  triggerClassName,
}) => {
  const isEmpty = models.length === 0;
  // 未命中目录时回退显示原始 value，不冒充 models[0]。
  const current = models.find((model) => matchesSelectedModel(model, value));
  const triggerLabel = current
    ? displayModelName(current.modelName || current.modelId)
    : value
      ? displayModelName(value)
      : "模型";

  return (
    <DropdownMenu open={open} onOpenChange={onOpenChange}>
      <DropdownMenuTrigger asChild>
        <button
          type="button"
          // 目录未就绪时保留触发器（禁用），避免工具条因控件消失而抖动。
          disabled={disabled || isEmpty}
          className={
            triggerClassName
              ? triggerClassName(Boolean(value), disabled || isEmpty)
              : undefined
          }
          title={isEmpty ? "模型列表加载中" : "选择本轮模型"}
        >
          <Cpu className="size-3.5 shrink-0" />
          <span className="max-w-[120px] truncate" title={current?.modelId || value || undefined}>
            {triggerLabel}
          </span>
          <ChevronDownIcon className="size-3.5 shrink-0" />
        </button>
      </DropdownMenuTrigger>
      <DropdownMenuContent
        align="start"
        side="bottom"
        sideOffset={10}
        className="w-[240px] p-1"
      >
        <div className="px-2.5 pb-1 pt-1.5 text-ui-xs font-medium text-foreground-subtle">
          模型
        </div>
        <div className="space-y-0.5">
          {models.map((m) => {
            const active = matchesSelectedModel(m, value);
            return (
              <button
                key={m.modelId}
                type="button"
                className={cn(
                  "flex w-full items-center gap-2 rounded-xl px-2 py-2 text-left transition-colors",
                  active ? "bg-hover" : "hover:bg-hover/80"
                )}
                onClick={() => {
                  onChange(m.modelId);
                  onOpenChange(false);
                }}
              >
                <span className="min-w-0 flex-1">
                  <span className="block text-ui-base font-medium text-foreground">
                    {displayModelName(m.modelName || m.modelId)}
                  </span>
                  <span
                    className="mt-0.5 block text-ui-xs leading-4 text-foreground-subtle"
                    title={m.modelId}
                  >
                    {modelMenuSubtitle(m)}
                  </span>
                </span>
                {active ? (
                  <CheckIcon className="size-3.5 shrink-0 text-foreground" />
                ) : null}
              </button>
            );
          })}
        </div>
      </DropdownMenuContent>
    </DropdownMenu>
  );
};

export default ModelPicker;
