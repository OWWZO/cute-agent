import {
  Bot,
  ClipboardCheck,
  CodeXml,
  FileText,
  Lightbulb,
  ListChecks,
  ListTodo,
  MessageCircleQuestion,
  MonitorSmartphone,
  Search,
  Wrench,
  type LucideIcon,
} from "lucide-react";

/**
 * 时间线消息类型 → Lucide 图标。
 *
 * 键来自后端 `messageType`，因此查表必须用 `Object.hasOwn`：`"toString" in map`
 * 会命中原型方法并把函数当组件渲染。
 */
const TOOL_ICON_MAP: Record<string, LucideIcon> = {
  plan: ListChecks,
  plan_thought: Lightbulb,
  tool_call: Wrench,
  tool_result: Wrench,
  ask_user_question: MessageCircleQuestion,
  desktop_control: MonitorSmartphone,
  plan_approval: ClipboardCheck,
  session_tasks: ListTodo,
  browser: Search,
  deep_search: Search,
  file: FileText,
  code: CodeXml,
  html: CodeXml,
  Agent: Bot,
};

export function resolveToolIcon(type: string): LucideIcon {
  return Object.hasOwn(TOOL_ICON_MAP, type) ? TOOL_ICON_MAP[type] : Wrench;
}

export function ToolIcon({
  type,
  className,
}: {
  type: string;
  className?: string;
}) {
  const Icon = resolveToolIcon(type);
  return <Icon className={className} aria-hidden="true" />;
}
