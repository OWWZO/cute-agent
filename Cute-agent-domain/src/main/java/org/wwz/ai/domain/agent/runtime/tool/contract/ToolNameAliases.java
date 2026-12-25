package org.wwz.ai.domain.agent.runtime.tool.contract;

import java.util.Collections;
import java.util.Map;
import java.util.Set;

/**
 * 原生工具 canonical 名称及旧名到 canonical snake_case 名称的唯一契约。
 *
 * <p>只负责 canonical 名称声明和入口、读取边界的名称归一化，不承载工具注册、权限或执行逻辑。
 * 外部 MCP 的 {@code mcp__server__tool} 名称不在映射范围内，保持原样。</p>
 */
public final class ToolNameAliases {

    public static final String MEMORY = "memory";
    public static final String SKILL_VIEW = "skill_view";

    private static final Map<String, String> LEGACY_TO_CANONICAL = Map.ofEntries(
            Map.entry("Agent", "agent"),
            Map.entry("AgentList", "agent_list"),
            Map.entry("TaskStop", "task_stop"),
            Map.entry("SendMessage", "send_message"),
            Map.entry("TodoWrite", "todo_write"),
            Map.entry("EnterPlanMode", "enter_plan_mode"),
            Map.entry("ExitPlanMode", "exit_plan_mode"),
            Map.entry("AskUserQuestion", "ask_user_question"),
            Map.entry("RequestDesktopControl", "request_desktop_control"),
            Map.entry("WebSearch", "web_search"),
            Map.entry("WebFetch", "web_fetch"),
            Map.entry("ToolSearch", "tool_search"),
            Map.entry("ToolDescribe", "tool_describe"),
            Map.entry("ToolCall", "tool_call"),
            Map.entry("ListMcpResources", "list_mcp_resources"),
            Map.entry("ListMcpResourceTemplates", "list_mcp_resource_templates"),
            Map.entry("ReadMcpResource", "read_mcp_resource"),
            Map.entry("image_generation_tool", "image_generation"),
            Map.entry("multimodalagent_tool", "multimodal_agent")
    );

    private ToolNameAliases() {
    }

    public static String canonicalize(String name) {
        if (name == null) {
            return null;
        }
        String trimmed = name.trim();
        return LEGACY_TO_CANONICAL.getOrDefault(trimmed, trimmed);
    }

    public static Set<String> legacyAliases() {
        return Collections.unmodifiableSet(LEGACY_TO_CANONICAL.keySet());
    }

    public static Map<String, String> aliases() {
        return LEGACY_TO_CANONICAL;
    }
}
