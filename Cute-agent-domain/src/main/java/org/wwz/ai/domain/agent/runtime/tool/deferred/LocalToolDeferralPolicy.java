package org.wwz.ai.domain.agent.runtime.tool.deferred;

import org.wwz.ai.domain.agent.runtime.tool.common.DeepSearchTool;
import java.util.Set;

/**
 * 默认的本地工具延迟候选名单。
 * 只有实际装配进当前 ToolCollection 的工具才会被移动到 catalog。
 * <p>名字全部取自各工具类的 {@code TOOL_NAME} 常量，
 * 工具改名时这里会编译失败而不是静默漂移。</p>
 */
public final class LocalToolDeferralPolicy {

    public static final Set<String> DEFERRED_LOCAL_TOOL_NAMES = Set.of(
            DeepSearchTool.TOOL_NAME
    );

    private LocalToolDeferralPolicy() {
    }

    public static boolean isCandidate(String name) {
        return name != null && DEFERRED_LOCAL_TOOL_NAMES.contains(name);
    }
}
