package org.wwz.ai.domain.agent.runtime.tool.contract;

/**
 * 工具副作用范围，对齐 ZCode 的 {@code ToolSideEffectScope}。
 *
 * <p>用于权限、Plan Mode 门禁和后续调度判断，替代按工具名散落的集合。</p>
 */
public enum ToolSideEffectScope {
    NONE,
    WORKSPACE,
    GIT,
    NETWORK,
    SYSTEM,
    SESSION,
    USER_INTERACTION;

    /** 是否会改写工作区（含无法证明只读的 shell / 宿主执行）。 */
    public boolean mutatesWorkspace() {
        return this == WORKSPACE || this == GIT || this == SYSTEM;
    }

    /** 只服务协议本身、不看也不动外部世界的范围。 */
    public boolean protocolOnly() {
        return this == SESSION || this == USER_INTERACTION;
    }
}
