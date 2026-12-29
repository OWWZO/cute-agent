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

    @Builder.Default
    private int maxListEntries = 200;

    /**
     * 所有用户 Home 的父目录（单个用户 Home = {@code <homeRoot>/<userId>/home}），
     * 与 Python cute-tool 的 {@code CUTE_HOME_ROOT} 同义，默认
     * {@code {repoRoot}/cute-tool/home-data}（与 Python 默认一致）。
     * 环境变量 CUTE_HOME_ROOT 优先于此项；同机本地通道靠它拼物理路径。
     */
    @Builder.Default
    private String homeRoot = "{repoRoot}/cute-tool/home-data";
}
