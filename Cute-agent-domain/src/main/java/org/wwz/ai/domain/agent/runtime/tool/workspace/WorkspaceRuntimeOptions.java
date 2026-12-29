package org.wwz.ai.domain.agent.runtime.tool.workspace;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 会话工作区运行时配置。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WorkspaceRuntimeOptions {

    /**
     * 是否启用工作区文件工具。
     */
    @Builder.Default
    private boolean enabled = false;

    /**
     * 工作区根目录模板，支持 {sessionId} 占位。
     */
    @Builder.Default
    private String rootTemplate = "{repoRoot}/cute-tool/skilloutput/{sessionId}";

    @Builder.Default
    private int maxListEntries = 200;

    /**
     * 所有用户 Home 的父目录（单个用户 Home = {@code <homeRoot>/<userId>/home}），
     * 与 Python cute-tool 的 {@code CUTE_HOME_ROOT} 同义，默认
     * {@code {repoRoot}/cute-tool/home-data}（与 Python 默认一致）。
     * 过渡期 Java 靠它拼物理路径与 Python 共存同一 Home；阶段3写路径切换后
     * 删除物理路径依赖，此项只剩部署对齐用途。
     */
    @Builder.Default
    private String homeRoot = "{repoRoot}/cute-tool/home-data";
}
