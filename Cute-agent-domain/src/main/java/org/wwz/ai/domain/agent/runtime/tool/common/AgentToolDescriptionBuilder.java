package org.wwz.ai.domain.agent.runtime.tool.common;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentDefinition;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.TaskToolNames;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolNameAliases;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Agent 工具 provider-facing 描述，对齐 ZCode buildAgentProviderDescription。
 */
public final class AgentToolDescriptionBuilder {

    private static final Set<String> FORCED_DISALLOWED = Set.of(
            TaskToolNames.ENTER_PLAN_MODE,
            TaskToolNames.EXIT_PLAN_MODE);

    private AgentToolDescriptionBuilder() {
    }

    public static String describe(SubAgentRegistry registry) {
        StringBuilder out = new StringBuilder();
        out.append("Launch a new agent to handle complex, multi-step tasks. ")
                .append("Each agent type has specific capabilities and tools available to it.")
                .append("\n\n")
                .append("Available agent types and the tools they have access to:");
        Collection<SubAgentDefinition> profiles = registry == null ? List.of() : registry.list();
        if (profiles == null || profiles.isEmpty()) {
            out.append("\n- ").append(SubAgentRegistry.TYPE_GENERAL_PURPOSE)
                    .append(": General-purpose agent (Tools: *)");
        } else {
            for (SubAgentDefinition profile : profiles) {
                if (profile == null || StringUtils.isBlank(profile.getAgentType())) {
                    continue;
                }
                String description = StringUtils.defaultIfBlank(
                        profile.getWhenToUse(), profile.getAgentType());
                String tools = effectiveTools(profile);
                out.append("\n- ").append(profile.getAgentType().trim()).append(": ").append(description);
                if (StringUtils.isNotBlank(tools)) {
                    out.append(" (Tools: ").append(tools).append(')');
                }
            }
        }
        out.append("\n\n")
                .append("When using the agent tool, you may optionally specify a subagent_type parameter to select which agent type to use. ")
                .append("If omitted, the general-purpose agent is used.")
                .append("\n\n")
                .append("## When to use")
                .append("\n\n")
                .append("Reach for this when the task matches an available agent type, when you have independent work to run in parallel, ")
                .append("or when answering would mean reading across several files — delegate it and you keep the conclusion, not the file dumps. ")
                .append("For a single-fact lookup where you already know the file, symbol, or value, search directly. ")
                .append("Once you've delegated a search, don't also run it yourself — wait for the result.")
                .append("\n\n")
                .append("- The agent's final message is returned to you as the tool result; it is not shown to the user — relay what matters.\n")
                .append("- A new Agent call starts fresh, so the prompt must be self-contained.\n")
                .append("- `run_in_background: true` runs the agent asynchronously; you'll be notified when it completes.\n")
                .append("- When you launch multiple agents for independent work, send them in a single message with multiple tool uses so they run concurrently.");
        return out.toString();
    }

    static String effectiveTools(SubAgentDefinition definition) {
        if (definition == null) {
            return "";
        }
        if (definition.allowsAllTools()) {
            return "*";
        }
        Set<String> allowed = definition.getAllowedTools();
        if (allowed == null || allowed.isEmpty()) {
            return "";
        }
        Set<String> disallowed = definition.getDisallowedTools() == null
                ? Set.of()
                : canonicalize(definition.getDisallowedTools());
        List<String> tools = new ArrayList<>();
        Set<String> canonicalAllowed = new TreeSet<>();
        for (String name : allowed) {
            if (StringUtils.isNotBlank(name)) {
                canonicalAllowed.add(ToolNameAliases.canonicalize(name));
            }
        }
        for (String name : canonicalAllowed) {
            if ("*".equals(name)
                    || FORCED_DISALLOWED.contains(name)
                    || disallowed.contains(name)) {
                continue;
            }
            tools.add(name);
        }
        return String.join(", ", tools);
    }

    private static Set<String> canonicalize(Collection<String> names) {
        Set<String> result = new TreeSet<>();
        for (String name : names) {
            if (StringUtils.isNotBlank(name)) {
                result.add(ToolNameAliases.canonicalize(name));
            }
        }
        return result;
    }
}
