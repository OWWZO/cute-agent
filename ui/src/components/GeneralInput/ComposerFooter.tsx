import { useCallback, useEffect, useRef, useState } from "react";
import { ArrowUpIcon, ListTodo, NetworkIcon, SlidersHorizontal } from "lucide-react";

import { AI_CHAT_FLOATING_CLASS } from "@/components/ai-elements/aiChatSurfaceClass";
import {
  PromptInputAddAttachmentsButton,
  PromptInputFooter,
  PromptInputSubmit,
  PromptInputTools,
} from "@/components/ai-elements/prompt-input";
import {
  Tooltip,
  TooltipContent,
  TooltipTrigger,
} from "@/components/ui/tooltip";
import { cn } from "@/lib/utils";
import type { CatalogModelRecord } from "@/services/catalog";
import type { CollaborationMode } from "@/utils/agentMode";
import AgentBrowserChip from "./AgentBrowserChip";
import BrowserRelayChip from "./BrowserRelayChip";
import { shouldShowPlanToggle } from "./composerMode";
import ContextMeter, { type ContextMeterView } from "./ContextMeter";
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
  selectedModel: string;
  onModelChange: (modelId: string) => void;
  contextUsage: ContextMeterView | null;
  contextWindow?: number | null;
  canSubmit: boolean;
  hasInject: boolean;
  onStop?: () => void;
  subAgentCount: number;
  subAgentRunningCount: number;
  onOpenSubAgents?: () => void;
};

const toolBtnClassName = (active?: boolean, disabled?: boolean) =>
  cn(
    "cute-composer-tool inline-flex h-8 max-w-full items-center gap-1 rounded-md px-2 text-ui-base font-medium transition-colors",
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
  selectedModel,
  onModelChange,
  contextUsage,
  contextWindow,
  canSubmit,
  hasInject,
  onStop,
  subAgentCount,
  subAgentRunningCount,
  onOpenSubAgents,
}: ComposerFooterProps) {
  const [modelMenuOpen, setModelMenuOpen] = useState(false);
  const [thinkingMenuOpen, setThinkingMenuOpen] = useState(false);
  const [overflowOpen, setOverflowOpen] = useState(false);
  const [browserActive, setBrowserActive] = useState(false);
  const [agentBrowserActive, setAgentBrowserActive] = useState(false);
  const overflowRef = useRef<HTMLDivElement>(null);
  const handleBrowserActive = useCallback((active: boolean) => setBrowserActive(active), []);
  const handleAgentBrowserActive = useCallback((active: boolean) => setAgentBrowserActive(active), []);
  // 溢出面板常驻挂载只切显隐：浏览器 chip 的轮询/配对码状态不能随菜单关闭卸载丢失。
  useEffect(() => {
    if (!overflowOpen) return;
    const onPointerDown = (event: MouseEvent) => {
      if (!overflowRef.current?.contains(event.target as Node)) setOverflowOpen(false);
    };
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") setOverflowOpen(false);
    };
    document.addEventListener("mousedown", onPointerDown);
    document.addEventListener("keydown", onKeyDown);
    return () => {
      document.removeEventListener("mousedown", onPointerDown);
      document.removeEventListener("keydown", onKeyDown);
    };
  }, [overflowOpen]);
  const showPlanToggle = shouldShowPlanToggle({
    showBtn,
    collaborationMode,
  });
  const overflowActiveCount = [
    browserActive,
    agentBrowserActive,
    subAgentCount > 0,
    showPlanToggle && forcePlanMode,
    showBtn && collaborationMode === "cluster",
    supportsThinking && thinking,
  ].filter(Boolean).length;

  const renderSubmitControl = () => {
    if (!busy || hasInject) {
      return (
        <Tooltip>
          <TooltipTrigger asChild>
            <PromptInputSubmit
              aria-label={busy && hasInject ? "发送指导" : "发送"}
              className={cn(
                "cute-send-btn relative flex size-8 max-sm:size-9 items-center justify-center rounded-full border-0 p-0 shadow-none transition-opacity",
                "bg-primary text-primary-foreground hover:bg-primary/80",
                "disabled:cursor-not-allowed"
              )}
              disabled={!canSubmit}
              variant="ghost"
            >
              <ArrowUpIcon className="size-[15px] stroke-[2.25]" />
            </PromptInputSubmit>
          </TooltipTrigger>
          <TooltipContent className={AI_CHAT_FLOATING_CLASS} side="top">
            {busy && hasInject ? "发送指导（注入当前任务）" : "发送"}
          </TooltipContent>
        </Tooltip>
      );
    }
    return (
      <Tooltip>
        <TooltipTrigger asChild>
          <span className="sr-only">任务进行中</span>
        </TooltipTrigger>
        <TooltipContent className={AI_CHAT_FLOATING_CLASS} side="top">
          任务进行中
        </TooltipContent>
      </Tooltip>
    );
  };

  return (
    <PromptInputFooter className="cute-composer-footer items-center justify-between gap-2 px-2.5 pb-2 pt-0.5">
      <PromptInputTools className="cute-composer-tools cute-composer-tools-left min-w-0 flex-1 flex-wrap items-center gap-0.5 [&>*]:shrink-0">
        <PromptInputAddAttachmentsButton
          label="上传附件，可一次多选"
          size="icon-sm"
          variant="ghost"
          disabled={disabled}
          className="cute-composer-icon-button h-8 w-8 rounded-md border-0 bg-transparent text-foreground-subtle shadow-none ring-0 hover:bg-hover hover:text-foreground focus-visible:ring-3 focus-visible:ring-action-soft"
        />

        <div ref={overflowRef} className="relative">
          <button
            type="button"
            aria-haspopup="true"
            aria-expanded={overflowOpen}
            aria-label={overflowActiveCount > 0 ? `更多工具，${overflowActiveCount} 项已激活` : "更多工具"}
            title="更多工具"
            disabled={disabled}
            className={cn(toolBtnClassName(overflowOpen, disabled), "relative")}
            onClick={() => setOverflowOpen((open) => !open)}
          >
            <SlidersHorizontal className="size-3.5 shrink-0" />
            <span className="cute-composer-tool-label truncate">工具</span>
            {overflowActiveCount > 0 ? (
              <span className="flex h-4 min-w-4 items-center justify-center rounded-full bg-brand px-1 text-ui-xs font-semibold tabular-nums text-foreground-inverse">
                {overflowActiveCount}
              </span>
            ) : null}
          </button>
          <div
            role="group"
            aria-label="更多工具"
            className={cn(
              "apple-material-menu absolute bottom-full left-0 z-50 mb-2 flex w-60 flex-col items-stretch gap-0.5 p-1.5 [&>*]:w-full [&_button]:justify-start",
              !overflowOpen && "hidden"
            )}
          >
        <BrowserRelayChip disabled={disabled} onActiveChange={handleBrowserActive} />
        <AgentBrowserChip disabled={disabled} onActiveChange={handleAgentBrowserActive} />
        <SubAgentsChip
          count={subAgentCount}
          runningCount={subAgentRunningCount}
          disabled={disabled}
          onOpen={onOpenSubAgents ? () => { setOverflowOpen(false); onOpenSubAgents(); } : undefined}
        />

        {showPlanToggle ? (
          <button
            type="button"
            aria-pressed={forcePlanMode}
            disabled={disabled || busy}
            className={cn(
              toolBtnClassName(false, disabled || busy),
              forcePlanMode &&
                "bg-brand text-foreground-inverse hover:bg-brand/90 hover:text-foreground-inverse"
            )}
            title={
              busy
                ? "任务进行中，指导不会进入计划模式"
                : "本轮先规划再执行，发送后复位"
            }
            onClick={onToggleForcePlanMode}
          >
            <ListTodo className="size-3.5 shrink-0" />
            <span className="cute-composer-tool-label truncate">计划</span>
          </button>
        ) : null}

        {showBtn ? (
          <>
            <button
              type="button"
              aria-pressed={collaborationMode === "cluster"}
              disabled={disabled || collaborationLocked}
              className={cn(
                toolBtnClassName(
                  collaborationMode === "cluster",
                  disabled || collaborationLocked
                ),
                collaborationMode === "cluster" &&
                  "bg-brand text-foreground-inverse hover:bg-brand/90 hover:text-foreground-inverse"
              )}
              title={
                collaborationLocked
                  ? "当前会话已绑定协作模式，请新建会话后切换"
                  : "由通用协调者统一调度多个智能体"
              }
              onClick={() =>
                onCollaborationModeChange?.(
                  collaborationMode === "cluster" ? "normal" : "cluster"
                )
              }
            >
              <NetworkIcon className="size-3.5 shrink-0" />
              <span className="cute-composer-tool-label truncate">集群模式</span>
            </button>
          </>
        ) : null}

        {/* 思考是逐轮控制、只看当前模型是否支持，不跟集群模式一起
            被 showBtn 门控：会话页 showBtn=false 时切到支持思考的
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
          </div>
        </div>

        {/* 模型选择不属于「高级工具条」：主会话输入框也要能选，
            否则用户只能吃后端默认模型。空列表时组件渲染禁用态触发器。 */}
        <ModelPicker
          models={models}
          value={selectedModel}
          onChange={onModelChange}
          disabled={disabled}
          open={modelMenuOpen}
          onOpenChange={setModelMenuOpen}
          triggerClassName={toolBtnClassName}
        />
      </PromptInputTools>

      <PromptInputTools className="cute-composer-tools cute-composer-tools-right ml-auto shrink-0 items-center gap-1.5 self-end">
        <ContextMeter usage={contextUsage} contextWindow={contextWindow} />
        {busy && onStop ? (
          <Tooltip>
            <TooltipTrigger asChild>
              <button
                type="button"
                className="cute-composer-stop group relative flex size-8 max-sm:size-9 items-center justify-center rounded-full border border-transparent p-0 text-destructive transition-[background-color,border-color,color,transform] duration-150 hover:bg-destructive hover:text-destructive-foreground focus-visible:outline-none focus-visible:ring-3 focus-visible:ring-destructive/30 active:scale-[0.97]"
                onClick={(event) => {
                  event.preventDefault();
                  event.stopPropagation();
                  onStop();
                }}
                aria-label="停止生成"
                data-testid="composer-stop"
              >
                <span className="block size-2.5 rounded-xs bg-current" />
              </button>
            </TooltipTrigger>
            <TooltipContent className={AI_CHAT_FLOATING_CLASS} side="top">
              停止生成
            </TooltipContent>
          </Tooltip>
        ) : null}
        {renderSubmitControl()}
      </PromptInputTools>
    </PromptInputFooter>
  );
}
