package org.wwz.ai.domain.agent.memory.ltm;

import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Hermes 式 LTM fork 前缀对齐快照：system + tools[] 与父回合字节级一致，
 * 仅尾部 user directive 为新内容；执行层用 whitelist 限制真实可调用工具。
 */
public final class LtmForkParity {

    /** flush fork：仅 workspace 文件工具写记忆目录（spec 034 第 4 批）。 */
    public static final Set<String> MEMORY_ONLY_WHITELIST = Set.of(
            "workspace_read", "workspace_write", "workspace_edit");

    /**
     * Background review 策展候选工具（再与父会话实际 tools 取交集）。
     * skill 创作路径：workspace_* / skill_view / skills_search / exec_command / write_stdin（Skill Creator）。
     */
    public static final Set<String> CURATOR_CANDIDATE_TOOLS = Set.of(
            "memory_search",
            "memory_get",
            "workspace_read",
            "workspace_write",
            "workspace_edit",
            "workspace_list",
            "workspace_glob",
            "workspace_grep",
            "skill_view",
            "skills_search",
            "exec_command",
            "write_stdin"
    );

    private final String frozenSystemPrompt;
    private final ToolCollection parentTools;
    private final List<Message> conversationSnapshot;
    private final Set<String> dispatchWhitelist;

    private LtmForkParity(String frozenSystemPrompt,
                          ToolCollection parentTools,
                          List<Message> conversationSnapshot,
                          Set<String> dispatchWhitelist) {
        this.frozenSystemPrompt = frozenSystemPrompt;
        this.parentTools = parentTools;
        this.conversationSnapshot = conversationSnapshot == null
                ? List.of()
                : List.copyOf(conversationSnapshot);
        this.dispatchWhitelist = dispatchWhitelist == null || dispatchWhitelist.isEmpty()
                ? MEMORY_ONLY_WHITELIST
                : Set.copyOf(dispatchWhitelist);
    }

    /** @deprecated 默认请用 {@link #forReview} / {@link #forFlush} */
    @Deprecated
    public static LtmForkParity of(String frozenSystemPrompt,
                                   ToolCollection parentTools,
                                   List<Message> conversationSnapshot) {
        return forFlush(frozenSystemPrompt, parentTools, conversationSnapshot);
    }

    /** 压缩前 flush：仅 workspace 文件工具。 */
    public static LtmForkParity forFlush(String frozenSystemPrompt,
                                         ToolCollection parentTools,
                                         List<Message> conversationSnapshot) {
        return new LtmForkParity(
                frozenSystemPrompt,
                parentTools,
                conversationSnapshot,
                MEMORY_ONLY_WHITELIST);
    }

    /** Background review：策展白名单 ∩ 父工具。 */
    public static LtmForkParity forReview(String frozenSystemPrompt,
                                          ToolCollection parentTools,
                                          List<Message> conversationSnapshot) {
        return new LtmForkParity(
                frozenSystemPrompt,
                parentTools,
                conversationSnapshot,
                resolveCuratorWhitelist(parentTools));
    }

    /**
     * 固定策展候选 ∩ 父会话实际工具名；保证至少含 workspace 文件工具。
     */
    public static Set<String> resolveCuratorWhitelist(ToolCollection parentTools) {
        Set<String> out = new LinkedHashSet<>(MEMORY_ONLY_WHITELIST);
        if (parentTools == null) {
            return Set.copyOf(out);
        }
        // 与 hasParentTools() 保持一致：MCP 工具同样算父会话实际暴露的工具，
        // 否则 fork 的 dispatch 白名单会漏掉走 MCP 的策展工具。
        addCandidateNames(out, parentTools.getToolMap() == null ? null : parentTools.getToolMap().keySet());
        addCandidateNames(out, parentTools.getMcpToolMap() == null ? null : parentTools.getMcpToolMap().keySet());
        return Set.copyOf(out);
    }

    private static void addCandidateNames(Set<String> out, Set<String> names) {
        if (names == null) {
            return;
        }
        for (String name : names) {
            if (name != null && CURATOR_CANDIDATE_TOOLS.contains(name)) {
                out.add(name);
            }
        }
    }

    public String getFrozenSystemPrompt() {
        return frozenSystemPrompt;
    }

    public ToolCollection getParentTools() {
        return parentTools;
    }

    public List<Message> getConversationSnapshot() {
        return conversationSnapshot;
    }

    public Set<String> getDispatchWhitelist() {
        return dispatchWhitelist;
    }

    public boolean hasSystemPrompt() {
        return frozenSystemPrompt != null && !frozenSystemPrompt.isBlank();
    }

    public boolean hasParentTools() {
        return parentTools != null
                && ((parentTools.getToolMap() != null && !parentTools.getToolMap().isEmpty())
                || (parentTools.getMcpToolMap() != null && !parentTools.getMcpToolMap().isEmpty()));
    }
}
