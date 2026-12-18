package org.wwz.ai.types.agent.config;

import lombok.Builder;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * WebFetch 配置（{@code autobots.autoagent.web-fetch.*}）。
 *
 * <p>从 {@code CuteConfig} 拆出：这些字段只有 {@code WebFetchTool} 一个消费方，
 * 与 Agent 执行编排无耦合。</p>
 *
 * <p>prefix 必须是 canonical kebab-case；yml 里的键名仍写 {@code web_fetch}，
 * relaxed binding 会把 {@code _} 归一化成 {@code -}。</p>
 */
@Data
@Builder
@ConfigurationProperties(prefix = "autobots.autoagent.web-fetch")
public class WebFetchProperties {

    /** 是否用内部模型按 prompt 提炼抓取正文；关闭后工具直接返回原文且入参只需要 url。 */
    @Builder.Default
    private boolean smartExtract = false;
}
