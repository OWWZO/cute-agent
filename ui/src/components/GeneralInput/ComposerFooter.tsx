import { useState } from "react";
import { ArrowUpIcon, ListTodo, NetworkIcon } from "lucide-react";

import { AI_CHAT_FLOATING_CLASS } from "@/components/ai-elements/aiChatSurfaceClass";
import {
  PromptInputActionAddAttachments,
  PromptInputActionMenu,
  PromptInputActionMenuContent,
  PromptInputActionMenuItem,
  PromptInputActionMenuTrigger,
  PromptInputFooter,
  PromptInputSubmit,
  PromptInputTools,
} from "@/components/ai-elements/prompt-input";
import {
  SimpleTooltip,
  Tooltip,
  TooltipContent,
  TooltipTrigger,
} from "@/components/ui/tooltip";
import { Spinner } from "@/components/ui/spinner";
import { useDelayedUnmount } from "@/hooks/useDelayedUnmount";
import { DURATION } from "@/lib/motion";
import { cn } from "@/lib/utils";
import type { CatalogModelRecord } from "@/services/catalog";
import type { CollaborationMode } from "@/utils/agentMode";
import AgentBrowserChip from "./AgentBrowserChip";
import BrowserRelayChip from "./BrowserRelayChip";
import { shouldShowPlanToggle } from "./composerMode";
import ContextMeter, { type ContextMeterView } from "./ContextMeter";
import DeliveryModePicker, {
  type DeliveryMode,
} from "./DeliveryModePicker";
import ModelPicker from "./ModelPicker";
import SubAgentsChip from "./SubAgentsChip";
import ThinkingToggle, { type ThinkingEffort } from "./ThinkingToggle";

export type ComposerFooterProps = {
  disabled: boolean;
  busy: boolean;
  showBtn: boolean;
  collaborationMode: CollaborationMode;
  collaborationLocked: boolean;
  onCollaborationModeChange?: (mode: CollaborationMode) => void;
  forcePlanMode: boolean;
  onToggleForcePlanMode: () => void;
  thinking: boolean;
  thinkingEffort: ThinkingEffort;
  supportsThinking: boolean;
  onThinkingChange: (on: boolean, effort: ThinkingEffort) => void;
  models: CatalogModelRecord[];
  catalogStatus?: "loading" | "ready" | "error";
  catalogError?: string | null;
  onRetryCatalog?: () => void;
  selectedModel: string;
  onModelChange: (modelId: string) => void;
  contextUsage: ContextMeterView | null;
  contextWindow?: number | null;
  /** 当前会话，透传给 ContextMeter 做手动压缩。 */
  sessionId: string;
  canSubmit: boolean;
  /** 发送钮禁用原因；非空时 tooltip 显示原因而不是「发送」。 */
  submitBlockReason?: string | null;
  hasInject: boolean;
  onStop?: () => void;
  /** 已点停止、终态未落定。 */
  stopping?: boolean;
  subAgentCount: number;
  subAgentRunningCount: number;
  onOpenSubAgents?: () => void;
  /** 真实发送成功序号，变化时发送键播一次 morph。 */
  sentPulse?: number;
  /** busy 时发送方式（立即指导 / 本轮后排队），选择器在右侧发送键旁。 */
  deliveryMode: DeliveryMode;
  onDeliveryModeChange: (mode: DeliveryMode) => void;
  deliveryGuideDisabledReason?: string | null;
};

/** 上传菜单宽度：DropdownMenuContent 默认宽绑触发器（32px）且
 *  min-w-32，菜单只有 128px，「上传附件，可一次多选」与提示项
 *  被挤成多行重叠；这里给足一行文案的宽度覆盖默认值。 */
export const COMPOSER_UPLOAD_MENU_CLASS_NAME = "w-56 min-w-56";

const toolBtnClassName = (active?: boolean, disabled?: boolean) =>
  cn(
    "cute-composer-tool inline-flex h-8 max-w-full items-center gap-1 rounded-md px-2 text-ui-base font-normal transition-colors",
    "text-foreground hover:bg-hover",
    active && "text-foreground",
    disabled && "cursor-not-allowed opacity-45 hover:bg-transparent hover:text-foreground"
  );

export default function ComposerFooter({
  disabled,
  busy,
  showBtn,
  collaborationMode,
  collaborationLocked,
  onCollaborationModeChange,
  forcePlanMode,
  onToggleForcePlanMode,
  thinking,
  thinkingEffort,
  supportsThinking,
  onThinkingChange,
  models,
  catalogStatus,
  catalogError,
  onRetryCatalog,
  selectedModel,
  onModelChange,
  contextUsage,
  contextWindow,
  sessionId,
  canSubmit,
  submitBlockReason,
  hasInject,
  onStop,
  stopping = false,
  subAgentCount,
  subAgentRunningCount,
  onOpenSubAgents,
  sentPulse = 0,
  deliveryMode,
  onDeliveryModeChange,
  deliveryGuideDisabledReason,
}: ComposerFooterProps) {
  const [modelMenuOpen, setModelMenuOpen] = useState(false);
  const [thinkingMenuOpen, setThinkingMenuOpen] = useState(false);
  const showPlanToggle = shouldShowPlanToggle({
    showBtn,
    collaborationMode,
  });
  // 发送↔停止同槽：busy 且不能注入时停止键接管发送槽，槽宽直达
  // 终值（32↔80，CSS 不逐帧过渡防工具条反复换行），两键交叉淡入；
  // busy 且可注入时两键并排（116）。退出中的键保留挂载播完淡出再
  // 卸载且立即禁用/离开 Tab 顺序，不瞬灭。
  const showStop = busy && Boolean(onStop);
  const showSend = !busy || hasInject;
  const stopPresence = useDelayedUnmount(
    showStop,
    DURATION.dropdown * 1000
  );
  const sendPresence = useDelayedUnmount(
    showSend,
    DURATION.dropdown * 1000
  );
  const deliveryPresence = useDelayedUnmount(
    busy,
    DURATION.dropdown * 1000
  );
  const primarySlotMode =
    showStop && showSend ? "both" : showStop ? "stop" : "send";

  const renderSendControl = () => (
    <Tooltip>
      <TooltipTrigger asChild>
        <span className="inline-flex">
        <PromptInputSubmit
          aria-label={busy && hasInject ? "发送指导" : "发送"}
          aria-hidden={sendPresence.leaving || undefined}
          tabIndex={sendPresence.leaving ? -1 : undefined}
          data-sent-pulse={sentPulse}
          className={cn(
            "cute-send-btn relative flex size-8 max-sm:size-9 items-center justify-center rounded-full border-0 p-0 shadow-none",
            "bg-primary text-primary-foreground hover:bg-primary/80",
            "disabled:cursor-not-allowed"
          )}
          disabled={!canSubmit || sendPresence.leaving}
          variant="ghost"
        >
          <span key={`${busy && hasInject ? "inject" : "send"}-${sentPulse}`} className="cute-send-icon-in inline-flex">
            <ArrowUpIcon className="cute-icon-swap size-[15px] stroke-[2.25]" />
          </span>
        </PromptInputSubmit>
        </span>
      </TooltipTrigger>
      <TooltipContent className={AI_CHAT_FLOATING_CLASS} side="top">
        {!canSubmit && submitBlockReason
          ? submitBlockReason
          : busy && hasInject
            ? "发送指导（注入当前任务）"
            : "发送"}
      </TooltipContent>
    </Tooltip>
  );

  const renderStopControl = () => (
    <Tooltip>
      <TooltipTrigger asChild>
        <button
          type="button"
          disabled={stopping || stopPresence.leaving}
          className="cute-composer-stop group relative flex h-8 w-20 max-sm:h-9 items-center justify-center gap-2 rounded-full border border-transparent px-3 text-ui-caption text-destructive hover:bg-destructive hover:text-destructive-foreground focus-visible:outline-none focus-visible:ring-3 focus-visible:ring-destructive/30 active:scale-[0.97] disabled:cursor-wait disabled:opacity-60 disabled:hover:bg-transparent disabled:hover:text-destructive"
          onClick={(event) => {
            event.preventDefault();
            event.stopPropagation();
            if (!stopping) {
              onStop?.();
            }
          }}
          aria-label={stopping ? "停止中" : "停止生成"}
          aria-hidden={stopPresence.leaving || undefined}
          aria-busy={stopping || undefined}
          tabIndex={stopPresence.leaving ? -1 : undefined}
          data-testid="composer-stop"
        >
          {/* 方块↔Spinner 同槽定宽交叉淡入：停止中按钮宽度不变。 */}
          <span className="relative block size-2.5 shrink-0" aria-hidden="true">
            <span
              className={cn(
                "absolute inset-0 rounded-xs bg-current transition-[opacity,scale] duration-[var(--duration-fast)] ease-out motion-reduce:transition-none",
                stopping ? "scale-[0.8] opacity-0" : "scale-100 opacity-100"
              )}
            />
            {stopping ? (
              <Spinner className="absolute inset-0 size-full" />
            ) : null}
          </span>
          <span
            key={stopping ? "stopping" : "stop"}
            className="cute-icon-swap whitespace-nowrap"
          >
            {stopping ? "停止中" : "停止"}
          </span>
        </button>
      </TooltipTrigger>
      <TooltipContent className={AI_CHAT_FLOATING_CLASS} side="top">
        {stopping ? "正在停止，等待任务落定" : "停止生成（Esc）"}
      </TooltipContent>
    </Tooltip>
  );

  return (
    <PromptInputFooter className="cute-composer-footer items-center justify-between">
      <PromptInputTools className="cute-composer-tools cute-composer-tools-left min-w-0 flex-1 flex-wrap items-center [&>*]:shrink-0">
        {/* 点 + 先出可见菜单再触发原生文件选择器：直接弹系统对话框
            时页面上没有任何反馈，用户（和自动化验收）会以为没反应。 */}
        <PromptInputActionMenu>
          <PromptInputActionMenuTrigger
            aria-label="上传附件，可一次多选"
            data-testid="composer-upload-trigger"
            size="icon-sm"
            variant="ghost"
            disabled={disabled}
            className="cute-composer-icon-button h-8 w-8 rounded-md border-0 bg-transparent text-foreground-subtle shadow-none ring-0 hover:bg-hover hover:text-foreground focus-visible:shadow-[var(--focus-ring)]"
          />
          <PromptInputActionMenuContent
            side="top"
            align="start"
            sideOffset={8}
            className={cn(
              AI_CHAT_FLOATING_CLASS,
              COMPOSER_UPLOAD_MENU_CLASS_NAME
            )}
          >
            <PromptInputActionAddAttachments
              label="上传附件，可一次多选"
              data-testid="composer-upload-menu-item"
              className="whitespace-nowrap"
            />
            <PromptInputActionMenuItem disabled className="whitespace-nowrap">
              选中后会显示在输入框上方
            </PromptInputActionMenuItem>
          </PromptInputActionMenuContent>
        </PromptInputActionMenu>

        <BrowserRelayChip disabled={disabled} />
        <AgentBrowserChip disabled={disabled} />
        <span className="cute-composer-group-sep" aria-hidden="true" />
        <SubAgentsChip
          count={subAgentCount}
          runningCount={subAgentRunningCount}
          disabled={disabled}
          onOpen={onOpenSubAgents}
        />

        {showPlanToggle ? (
          <SimpleTooltip
            label={
              busy
                ? "任务进行中，指导不会进入计划模式"
                : "本轮先规划再执行，发送后复位"
            }
          >
            <span className="inline-flex">
              <button
                type="button"
                aria-pressed={forcePlanMode}
                aria-label={
                  busy ? "计划：任务进行中，指导不会进入计划模式" : "计划"
                }
                disabled={disabled || busy}
                className={cn(
                  toolBtnClassName(false, disabled || busy),
                  forcePlanMode &&
                    "bg-brand text-foreground-inverse hover:bg-brand/90 hover:text-foreground-inverse"
                )}
                onClick={onToggleForcePlanMode}
              >
                <ListTodo className="size-3.5 shrink-0" />
                <span className="cute-composer-tool-label truncate">计划</span>
              </button>
            </span>
          </SimpleTooltip>
        ) : null}

        {/* 集群模式常驻展示，不跟 showBtn 门控：已有会话页 showBtn=false
            时也要能看到当前模式，只是 collaborationLocked 禁用并提示
            新建会话后切换（真切换是后端语义变更，不在这里做）。
            与思考开关脱门控同一理由。 */}
        <SimpleTooltip
          label={
            collaborationLocked
              ? "当前会话已绑定协作模式，请新建会话后切换"
              : "由通用协调者统一调度多个智能体"
          }
        >
          <span className="inline-flex">
            <button
              type="button"
              aria-pressed={collaborationMode === "cluster"}
              aria-label={
                collaborationLocked
                  ? "集群模式：当前会话已绑定协作模式，请新建会话后切换"
                  : "集群模式"
              }
              disabled={disabled || collaborationLocked}
              className={cn(
                toolBtnClassName(
                  collaborationMode === "cluster",
                  disabled || collaborationLocked
                ),
                collaborationMode === "cluster" &&
                  "bg-brand text-foreground-inverse hover:bg-brand/90 hover:text-foreground-inverse"
              )}
              onClick={() =>
                onCollaborationModeChange?.(
                  collaborationMode === "cluster" ? "normal" : "cluster"
                )
              }
            >
              <NetworkIcon className="size-3.5 shrink-0" />
              <span className="cute-composer-tool-label truncate">集群模式</span>
            </button>
          </span>
        </SimpleTooltip>

        <span className="cute-composer-group-sep" aria-hidden="true" />
        {/* 思考是逐轮控制、只看当前模型是否支持，不被 showBtn 门控：会话页 showBtn=false 时切到支持思考的
            模型也必须能开（与模型选择器不进高级工具条同一理由）。 */}
        <ThinkingToggle
          supported={supportsThinking}
          thinking={thinking}
          effort={thinkingEffort}
          disabled={disabled}
          open={thinkingMenuOpen}
          onOpenChange={setThinkingMenuOpen}
          triggerClassName={toolBtnClassName}
          onChange={onThinkingChange}
        />

        {/* 模型选择不属于「高级工具条」：主会话输入框也要能选，
            否则用户只能吃后端默认模型。空列表时组件渲染禁用态触发器。 */}
        <ModelPicker
          models={models}
          catalogStatus={catalogStatus}
          catalogError={catalogError}
          onRetryCatalog={onRetryCatalog}
          value={selectedModel}
          onChange={onModelChange}
          disabled={disabled}
          open={modelMenuOpen}
          onOpenChange={setModelMenuOpen}
          triggerClassName={toolBtnClassName}
        />
      </PromptInputTools>

      <PromptInputTools className="cute-composer-tools cute-composer-tools-right ml-auto shrink-0 items-center self-end">
        {deliveryPresence.mounted ? (
          <span
            className="cute-presence-x"
            data-present={!deliveryPresence.leaving}
            aria-hidden={deliveryPresence.leaving || undefined}
          >
            <span className="cute-presence-x-inner">
              <DeliveryModePicker
                mode={deliveryMode}
                onChange={onDeliveryModeChange}
                guideDisabledReason={deliveryGuideDisabledReason}
                disabled={disabled || deliveryPresence.leaving}
              />
            </span>
          </span>
        ) : null}
        {/* 角标数字 tabular-nums 瞬换（问题 4），不再随运行态翻滚。 */}
        <ContextMeter
          usage={contextUsage}
          contextWindow={contextWindow}
          sessionId={sessionId}
          busy={busy}
        />
        <span
          className="cute-composer-primary-slot"
          data-mode={primarySlotMode}
        >
          {stopPresence.mounted ? (
            <span
              className={cn(
                "cute-composer-slot-item cute-composer-slot-stop",
                stopPresence.leaving && "is-leaving"
              )}
            >
              {renderStopControl()}
            </span>
          ) : null}
          {sendPresence.mounted ? (
            <span
              className={cn(
                "cute-composer-slot-item cute-composer-slot-send",
                sendPresence.leaving && "is-leaving"
              )}
            >
              {renderSendControl()}
            </span>
          ) : (
            <span className="sr-only">任务进行中</span>
          )}
        </span>
      </PromptInputTools>
    </PromptInputFooter>
  );
}
