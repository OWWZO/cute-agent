package org.wwz.ai.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 会话工作区（cwd 模式）配置。
 */
@Data
@ConfigurationProperties(prefix = "autobots.autoagent.workspace")
public class AiAgentWorkspaceProperties {

    /**
     * 是否启用 workspace_* 工具。
     */
    private boolean enabled = true;

    /**
     * 工作区根目录模板，支持 {sessionId}、{repoRoot}、${java.io.tmpdir}。
     * 默认 skilloutput 布局由 WorkspacePaths 解析 monorepo 根，勿依赖 Spring 展开的 ${user.dir}。
     */
    private String rootTemplate = "{repoRoot}/cute-tool/skilloutput/{sessionId}";

    private int maxListEntries = 200;

    /**
     * 所有用户 Home 的父目录，与 Python {@code CUTE_HOME_ROOT} 同义，
     * 默认 {@code {repoRoot}/cute-tool/home-data}（与 Python 默认一致）。
     */
    private String homeRoot = "{repoRoot}/cute-tool/home-data";
}
