import { ChevronDownIcon, Cpu, Settings2 } from "lucide-react";

import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuRadioGroup,
  DropdownMenuRadioItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { SimpleTooltip } from "@/components/ui/tooltip";
import type { CatalogModelRecord } from "@/services/catalog";
import { preloadWorkspaceView } from "@/router/preload";

type Props = {
  models: CatalogModelRecord[];
  value: string;
  onChange: (modelId: string) => void;
  disabled?: boolean;
  /** 目录三态；缺省按 ready 处理（已有模型时不影响）。error 时触发器可点开重试。 */
  catalogStatus?: "loading" | "ready" | "error";
  catalogError?: string | null;
  onRetryCatalog?: () => void;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  triggerClassName?: (active?: boolean, disabled?: boolean) => string;
};

const matchesSelectedModel = (model: CatalogModelRecord, value: string) =>
  model.modelId === value || model.modelName === value;

/**
 * RadioGroup 的 value 必须与某个 RadioItem 的 value（modelId）对齐：
 * 当前 value 可能是 modelName 形态，先归一到命中的 modelId，
 * 否则选中勾与 aria-checked 都落不到任何一项上。
 */
export function selectedModelRadioValue(
  models: CatalogModelRecord[],
  value: string
): string {
  return models.find((model) => matchesSelectedModel(model, value))?.modelId ?? value;
}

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
/** 上下文写成人话：1000000 → 1M、1500000 → 1.5M、128000 → 128k。 */
export function formatContextWindow(contextWindow?: number | null): string {
  if (!contextWindow || contextWindow <= 0) return "";
  if (contextWindow >= 1_000_000) {
    const millions = contextWindow / 1_000_000;
    return `${Number.isInteger(millions) ? millions : millions.toFixed(1)}M`;
  }
  if (contextWindow >= 1000) return `${Math.round(contextWindow / 1000)}k`;
  return String(contextWindow);
}

/**
 * 能力标签只认目录真字段：supportsImage → 视觉、supportsThinking → 思考、
 * contextWindow ≥128k → 长上下文。目录没有工具字段，不造「工具」标签。
 */
export function modelCapabilityTags(model: CatalogModelRecord): string[] {
  const tags: string[] = [];
  if (model.supportsImage) tags.push("视觉");
  if (model.supportsThinking) tags.push("思考");
  if (model.contextWindow && model.contextWindow >= 128_000) {
    tags.push("长上下文");
  }
  return tags;
}

export function modelMenuSubtitle(model: CatalogModelRecord): string {
  const title = displayModelName(model.modelName || model.modelId);
  const idPart = displayModelName(model.modelId);
  const parts: string[] = [];
  if (idPart && idPart !== "group" && idPart !== title) parts.push(idPart);
  const context = formatContextWindow(model.contextWindow);
  if (context) parts.push(`上下文 ${context}`);
  return parts.join(" · ");
}

/**
 * 「管理模型」是站内视图切换（/?view=models），不是外链：普通左键走
 * pushState + popstate 让 React Router / Home 直接切视图，不整页刷新
 * 重下全部 chunk（dev 下尤其慢，看起来像莫名跳转后一直加载）。
 * 中键 / Cmd / Ctrl / Shift 点击保留浏览器默认（新标签打开）。
 */
export function isPlainLeftClick(event: {
  button: number;
  metaKey: boolean;
  ctrlKey: boolean;
  shiftKey: boolean;
  altKey: boolean;
}): boolean {
  return (
    event.button === 0 &&
    !event.metaKey &&
    !event.ctrlKey &&
    !event.shiftKey &&
    !event.altKey
  );
}

const ModelPicker: CuteType.FC<Props> = ({
  models,
  value,
  onChange,
  disabled,
  catalogStatus = "ready",
  catalogError,
  onRetryCatalog,
  open,
  onOpenChange,
  triggerClassName,
}) => {
  const isEmpty = models.length === 0;
  const isLoading = isEmpty && catalogStatus === "loading";
  const isError = isEmpty && catalogStatus === "error";
  // 只有加载中 / 空目录才禁用；失败态保留可点触发器，点开菜单里重试，
  // 不再永久停在「模型列表加载中」。
  const triggerDisabled = disabled || isLoading || (isEmpty && !isError);
  // 未命中目录时回退显示原始 value，不冒充 models[0]。
  const current = models.find((model) => matchesSelectedModel(model, value));
  const triggerLabel = current
    ? displayModelName(current.modelName || current.modelId)
    : value
      ? displayModelName(value)
      : "模型";

  return (
    <DropdownMenu open={open} onOpenChange={onOpenChange}>
      <SimpleTooltip
        suppressed={open}
        label={
          isLoading
            ? "模型列表加载中"
            : isError
              ? "模型列表加载失败，点击重试"
              : isEmpty
                ? "暂无可用模型"
                : "选择本轮模型"
        }
      >
        <span className="inline-flex">
          <DropdownMenuTrigger asChild>
            <button
              type="button"
              // 目录未就绪时保留触发器（禁用），避免工具条因控件消失而抖动。
              disabled={triggerDisabled}
              aria-label={
                isError ? "模型列表加载失败，点击重试" : undefined
              }
              className={
                triggerClassName
                  ? triggerClassName(Boolean(value), triggerDisabled)
                  : undefined
              }
            >
              <Cpu className="size-3.5 shrink-0" />
              <span className="max-w-[120px] truncate">{triggerLabel}</span>
              <ChevronDownIcon className="size-3.5 shrink-0" />
            </button>
          </DropdownMenuTrigger>
        </span>
      </SimpleTooltip>
      <DropdownMenuContent
        align="start"
        side="bottom"
        sideOffset={10}
        className="cute-model-menu w-[300px] p-1"
      >
        <DropdownMenuLabel className="px-2 pb-1 pt-1.5 text-ui-sm font-semibold text-foreground-subtle">
          模型
        </DropdownMenuLabel>
        {isError ? (
          <div className="px-2 pb-2 pt-1" role="alert">
            <p className="text-ui-sm leading-5 text-danger">
              {catalogError || "模型列表加载失败"}
            </p>
            <button
              type="button"
              className="mt-1.5 rounded-md px-2 py-1 text-ui-sm font-normal text-action transition-colors hover:bg-hover"
              onClick={() => {
                onRetryCatalog?.();
                onOpenChange(false);
              }}
            >
              重新加载
            </button>
          </div>
        ) : null}
        {/* 真 RadioItem：方向键 / typeahead / aria-checked 都由 Radix 给，
            选中底色与键盘焦点底色分开，选中态不只靠一枚勾。 */}
        <DropdownMenuRadioGroup
          value={selectedModelRadioValue(models, value)}
          onValueChange={(modelId) => {
            onChange(modelId);
            onOpenChange(false);
          }}
          className="space-y-0.5"
        >
          {models.map((m) => (
            <DropdownMenuRadioItem
              key={m.modelId}
              value={m.modelId}
              textValue={displayModelName(m.modelName || m.modelId)}
              className="items-start gap-2 rounded-[10px] py-2 pl-2 pr-9 data-[state=checked]:bg-hover [&_[data-slot=dropdown-menu-radio-item-indicator]]:top-3"
            >
              <span className="min-w-0 flex-1">
                <span className="flex min-w-0 items-center gap-2">
                  <span className="truncate text-ui-base font-normal text-foreground">
                    {displayModelName(m.modelName || m.modelId)}
                  </span>
                  {modelCapabilityTags(m).map((tag) => (
                    <span
                      key={tag}
                      className="shrink-0 rounded-full bg-fill-2 px-2 text-ui-xs leading-5 text-foreground-subtle"
                    >
                      {tag}
                    </span>
                  ))}
                </span>
                {modelMenuSubtitle(m) ? (
                  <span
                    className="mt-0.5 block truncate text-ui-sm leading-4 text-foreground-subtle"
                    title={m.modelId}
                  >
                    {modelMenuSubtitle(m)}
                  </span>
                ) : null}
              </span>
            </DropdownMenuRadioItem>
          ))}
        </DropdownMenuRadioGroup>
        <DropdownMenuSeparator />
        <DropdownMenuItem asChild className="rounded-[8px] px-2 py-2 text-ui-sm text-foreground-subtle">
          <a
            href="/?view=models"
            onMouseEnter={() => {
              // 悬停即预载模型管理 chunk，点击时直接切视图不等待下载。
              void preloadWorkspaceView("models").catch(() => undefined);
            }}
            onFocus={() => {
              void preloadWorkspaceView("models").catch(() => undefined);
            }}
            onClick={(event) => {
              if (!isPlainLeftClick(event)) return;
              event.preventDefault();
              onOpenChange(false);
              window.history.pushState(null, "", "/?view=models");
              window.dispatchEvent(new PopStateEvent("popstate"));
            }}
          >
            <Settings2 className="size-3.5" aria-hidden />
            管理模型
          </a>
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  );
};

export default ModelPicker;
