package org.wwz.ai.domain.agent.memory.ltm;

import org.wwz.ai.domain.agent.memory.file.MemoryPaths;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;

import java.util.Set;

/**
 * skip_memory 守卫：子 Agent / cron 等路径禁止写用户长期画像与执行遗忘。
 * 记忆写入走通用文件工具，守卫落在 memory 路径写与 forget_confirm 上；
 * flush/review 蒸馏 fork 是捕获通道本身，不设 skip_memory。
 */
public final class LtmMemoryGuard {

    public static final Set<String> MEMORY_WRITE_TOOLS = Set.of(
            "forget_confirm",
            "fact_store",
            "viking_memory"
    );

    private LtmMemoryGuard() {
    }

    public static boolean isSkipMemory(AgentContext context) {
        return context != null && Boolean.TRUE.equals(context.getSkipMemory());
    }

    public static boolean isSideEffectsDisabled(AgentContext context) {
        return context != null && Boolean.TRUE.equals(context.getLtmSideEffectsDisabled());
    }

    public static boolean isMemoryWriteDenied(AgentContext context, String path) {
        return isSkipMemory(context) && MemoryPaths.isMemoryPath(path);
    }

    public static String deniedMessage() {
        return "skip_memory: long-term memory writes are disabled in this execution context "
                + "(subagent/cron). Do not edit memory files or call forget_confirm.";
    }
}
