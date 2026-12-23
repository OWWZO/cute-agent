import type { CSSProperties } from "react";
import {
  BotIcon,
  ChartColumnIcon,
  CheckIcon,
  ChevronsUpDownIcon,
  CodeXmlIcon,
  FileTextIcon,
  NetworkIcon,
  SparklesIcon,
  type LucideIcon,
} from "lucide-react";

import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { cn } from "@/lib/utils";
import type { CollaborationMode } from "@/utils/agentMode";

export interface AgentProfileOption {
  agentKey: string;
  displayName: string;
  whenToUse?: string;
}

type Props = {
  agents: AgentProfileOption[];
  value?: string | null;
  collaborationMode: CollaborationMode;
  disabled?: boolean;
  loading?: boolean;
  error?: string | null;
  onRetry?: () => void;
  onChange: (agentKey: string) => void;
};

/**
 * 智能体语义图标 + Apple 系统色。
 * 像 iOS 设置里的彩色图标块：一眼分清谁是谁，而不是四个一模一样的机器人。
 * 未知智能体回退中性灰 Bot，不编造语义。
 */
function agentVisual(agent: AgentProfileOption | null): {
  Icon: LucideIcon;
  color: string;
} {
  const key = `${agent?.agentKey ?? ""} ${agent?.displayName ?? ""}`.toLowerCase();
  if (/general|通用/.test(key))
    return { Icon: SparklesIcon, color: "var(--apple-system-blue)" };
  if (/data|数据|分析/.test(key))
    return { Icon: ChartColumnIcon, color: "var(--apple-system-purple)" };
  if (/code|代码|编程|开发/.test(key))
    return { Icon: CodeXmlIcon, color: "var(--apple-system-orange)" };
  if (/doc|文档|报告|写作|report/.test(key))
    return { Icon: FileTextIcon, color: "var(--apple-system-teal)" };
  return { Icon: BotIcon, color: "var(--apple-system-gray)" };
}

function tileStyle(color: string): CSSProperties {
  return {
    color,
    backgroundColor: `color-mix(in srgb, ${color} 14%, transparent)`,
    boxShadow: `inset 0 0 0 0.5px color-mix(in srgb, ${color} 18%, transparent)`,
  };
}

export default function AgentProfilePicker({
  agents,
  value,
  collaborationMode,
  disabled = false,
  loading = false,
  error = null,
  onRetry,
  onChange,
}: Props) {
  const isCluster = collaborationMode === "cluster";
  const selected =
    agents.find((agent) => agent.agentKey === value) ||
    (value
      ? {
          agentKey: value,
          displayName: value,
          whenToUse: "该 Agent 当前未在启用目录中，请新建会话或恢复配置。",
        }
      : agents[0]) ||
    null;
  const triggerText = isCluster
    ? "协调者"
    : loading
      ? "加载智能体…"
      : selected?.displayName || "选择智能体";
  const { Icon: TriggerIcon, color: triggerColor } = isCluster
    ? { Icon: NetworkIcon, color: "var(--apple-system-indigo)" }
    : agentVisual(selected);

  return (
    <div className="flex min-w-0 items-center gap-2">
      <DropdownMenu>
        <DropdownMenuTrigger asChild>
          <button
            type="button"
            disabled={disabled || isCluster || loading || agents.length === 0}
            className="group inline-flex h-9 min-w-0 max-w-[240px] select-none items-center gap-2 rounded-full border border-[var(--apple-separator)] bg-[var(--apple-material)] py-1 pl-1 pr-2.5 text-ui-caption font-normal text-chat-text shadow-[var(--apple-shadow-card)] backdrop-blur-xl backdrop-saturate-150 transition-[background-color,box-shadow,transform] duration-[var(--duration-feedback)] ease-out hover:bg-[var(--apple-material-menu)] active:scale-[0.98] focus-visible:outline-none focus-visible:shadow-[var(--focus-ring)] data-[state=open]:bg-[var(--apple-material-menu)] disabled:pointer-events-none disabled:opacity-60 motion-reduce:transition-none motion-reduce:active:scale-100"
            data-testid="agent-profile-picker"
            title={isCluster ? "集群模式由通用协调者执行" : selected?.whenToUse}
            aria-label={`当前智能体：${triggerText}`}
          >
            <span
              className="grid size-7 shrink-0 place-items-center rounded-[8px]"
              style={tileStyle(triggerColor)}
            >
              <TriggerIcon className="size-4" strokeWidth={1.9} />
            </span>
            <span className="min-w-0 truncate">{triggerText}</span>
            {!isCluster ? (
              <ChevronsUpDownIcon className="size-3.5 shrink-0 text-chat-text-muted transition-transform duration-[var(--duration-feedback)] group-data-[state=open]:rotate-180" />
            ) : null}
          </button>
        </DropdownMenuTrigger>
        {/*
          菜单材质/圆角/阴影/来源感展开动画全部继承 DropdownMenuContent 的
          apple-material-menu（毛玻璃 saturate 180% + blur 20px、14px 圆角、
          rim + panel 阴影、从触发器 origin 缩放淡入），这里只给宽度与内边距，
          不再覆盖成实色面。
        */}
        <DropdownMenuContent
          align="start"
          sideOffset={6}
          className="w-[320px] max-w-[calc(100vw-24px)] p-1.5"
        >
          <DropdownMenuLabel className="px-2.5 pb-1 pt-2 text-ui-sm font-semibold text-chat-text-muted">
            选择智能体
          </DropdownMenuLabel>
          {agents.map((agent) => {
            const active = agent.agentKey === selected?.agentKey;
            const { Icon, color } = agentVisual(agent);
            return (
              <DropdownMenuItem
                key={agent.agentKey}
                aria-current={active || undefined}
                className={cn(
                  "items-center gap-3 rounded-[8px] px-2.5 py-2.5",
                  active
                    ? "bg-action-soft focus:bg-action-soft"
                    : "focus:bg-fill-2"
                )}
                onSelect={() => onChange(agent.agentKey)}
              >
                <span
                  className="grid size-8 shrink-0 place-items-center rounded-[8px]"
                  style={tileStyle(color)}
                >
                  <Icon className="size-[18px]" strokeWidth={1.9} />
                </span>
                <span className="min-w-0 flex-1">
                  <span
                    className={cn(
                      "block truncate text-ui-base leading-5",
                      active ? "font-semibold" : "font-normal"
                    )}
                  >
                    {agent.displayName}
                  </span>
                  {agent.whenToUse ? (
                    <span className="mt-0.5 line-clamp-2 block text-ui-sm leading-[1.45] text-chat-text-soft">
                      {agent.whenToUse}
                    </span>
                  ) : null}
                </span>
                <span className="grid w-5 shrink-0 place-items-center">
                  <CheckIcon
                    strokeWidth={2.5}
                    className={cn(
                      "size-4 text-chat-accent transition-[opacity,transform] duration-[var(--duration-feedback)]",
                      active ? "scale-100 opacity-100" : "scale-75 opacity-0"
                    )}
                  />
                </span>
              </DropdownMenuItem>
            );
          })}
        </DropdownMenuContent>
      </DropdownMenu>
      {error ? (
        <button
          type="button"
          className="inline-flex h-7 shrink-0 items-center rounded-full bg-danger-soft px-2.5 text-ui-sm font-normal text-danger transition-opacity hover:opacity-80"
          onClick={onRetry}
          title={error}
        >
          加载失败，重试
        </button>
      ) : null}
    </div>
  );
}
