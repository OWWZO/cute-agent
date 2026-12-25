package org.wwz.ai.types.agent.config;

import lombok.Builder;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * WebSearch 搜索提供方配置（{@code autobots.autoagent.web-search.*}）。
 *
 * <p>从 {@code CuteConfig} 拆出：这些搜索配置字段只有 {@code WebSearchTool} 一个消费方，
 * 与 Agent 执行编排无耦合，混在共享配置里纯粹放大 CuteConfig 的面。</p>
 *
 * <p>放在 types 层而非 app：{@code WebSearchTool} 是 domain 的 BaseTool，
 * 只能从 {@code AgentContext} 拿配置，因此配置对象必须能被
 * {@code CuteRuntimeDependencies}（domain）引用——与 {@link CodeModeProperties}、
 * {@link HostCliProperties} 同一归属。</p>
 *
 * <p>字段默认值与拆出前 CuteConfig 上同名 {@code @Value} 冒号后的值逐一相同。</p>
 *
 * <p><b>注意 prefix 与 yml 键名的关系</b>：{@code @ConfigurationProperties} 的 prefix 本身
 * 必须是 canonical kebab-case，写 {@code web_search} 会启动报
 * {@code Invalid characters: '_'}。yml 里的键名仍写 {@code web_search}——
 * relaxed binding 会把 {@code _} 归一化成 {@code -}，两者等价，无需改配置。</p>
 */
@Data
@Builder
@ConfigurationProperties(prefix = "autobots.autoagent.web-search")
public class WebSearchProperties {

    /**
     * WebSearch 模式：auto | gpt | grok | exa | anysearch | langsearch | diffbot | keenable | firecrawl | tavily | tavily-keyless | brave | ddgs | exa-mcp | parallel-mcp | firecrawl-public | disabled。
     * auto 时按 Exa、Tavily、Firecrawl、AnySearch、LangSearch、Diffbot、Keenable 顺序尝试有 Key 后端，
     * 再尝试 Tavily Keyless、DDGS、Exa MCP、Parallel MCP，最后回退 Brave/Grok/GPT。
     */
    @Builder.Default
    private String mode = "auto";

    /** Grok/xAI 原生搜索凭证；为空时回退 llm.default / llm.settings。 */
    @Builder.Default
    private String grokApiKey = "";

    @Builder.Default
    private String grokBaseUrl = "";

    @Builder.Default
    private String grokModel = "";

    @Builder.Default
    private String grokInterfaceUrl = "/v1/chat/completions";

    /** OpenAI Responses API 搜索凭证；支持官方 OpenAI 或兼容 Responses API 的代理。 */
    @Builder.Default
    private String gptApiKey = "";

    @Builder.Default
    private String gptBaseUrl = "https://api.openai.com/v1";

    @Builder.Default
    private String gptModel = "gpt-4.1";

    @Builder.Default
    private String gptInterfaceUrl = "/responses";

    @Builder.Default
    private String exaApiKey = "";

    @Builder.Default
    private String exaSearchUrl = "https://api.exa.ai/search";

    @Builder.Default
    private String anysearchApiKey = "";

    @Builder.Default
    private String anysearchSearchUrl = "https://api.anysearch.com/v1/search";

    @Builder.Default
    private String langsearchApiKey = "";

    @Builder.Default
    private String langsearchSearchUrl = "https://api.langsearch.com/v1/web-search";

    @Builder.Default
    private String diffbotApiKey = "";

    @Builder.Default
    private String diffbotSearchUrl = "https://llm.diffbot.com/api/v1/web_search";

    /** Keenable 备用搜索；排在其他有 Key 后端之后、keyless 之前。 */
    @Builder.Default
    private String keenableApiKey = "";

    @Builder.Default
    private String keenableSearchUrl = "https://api.keenable.ai/v1/search";

    @Builder.Default
    private String firecrawlApiKey = "";

    @Builder.Default
    private String firecrawlSearchUrl = "https://api.firecrawl.dev/v2/search";

    @Builder.Default
    private String tavilyApiKey = "";

    @Builder.Default
    private String tavilySearchUrl = "https://api.tavily.com/search";

    /** Tavily 官方匿名 keyless 层；需要 X-Tavily-Access-Mode: keyless，受匿名限流约束。 */
    @Builder.Default
    private boolean tavilyKeylessEnabled = true;

    /** 无 Key 后端总开关；关闭后只使用配置了 Key 的 provider 和 Grok/GPT。 */
    @Builder.Default
    private boolean keylessFallbackEnabled = true;

    @Builder.Default
    private String ddgsSearchUrl = "";

    @Builder.Default
    private String exaMcpUrl = "https://mcp.exa.ai/mcp";

    @Builder.Default
    private String parallelMcpUrl = "https://search.parallel.ai/mcp";

    @Builder.Default
    private String firecrawlMcpUrl = "https://mcp.firecrawl.dev/v2/mcp";

    @Builder.Default
    private String braveApiKey = "";
}
