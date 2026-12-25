package org.wwz.ai.domain.agent.runtime.tool.common;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolArgs;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemas;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolResultBudgetPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.types.agent.config.WebSearchProperties;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchBundle;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchDateRange;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchDateSupport;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchHit;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchImage;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchProviderCapabilities;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchProvider.ProviderConfig;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchProvider.SearchRequest;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.BraveSearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.AnySearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.DdgsSearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.ExaSearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.FirecrawlSearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.FirecrawlPublicMcpSearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.GptSearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.GrokSearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.TavilySearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.KeylessMcpSearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.LangSearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.DiffbotSearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.KeenableSearchProvider;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Web 搜索工具。
 * auto 优先级：Exa → Tavily Key → Firecrawl → AnySearch → LangSearch → Diffbot → Keenable → Tavily keyless → DDGS → Exa MCP → Parallel MCP → Brave → Grok → GPT。
 * <p>
 * 各 provider 的请求与响应解析在 {@code websearch.provider} 包；本类只负责
 * 配置解析、优先级编排、失败续试和结果序列化。
 */
@Slf4j
public class WebSearchTool implements BaseTool {

    public static final String TOOL_NAME = "web_search";

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.readOnly(ToolSideEffectScope.NETWORK, true, true).toBuilder()
                .resultBudget(ToolResultBudgetPolicy.ofModelCap(20_000))
                .outputSchema(ToolOutputSchemas.webSearch())
                .build();
    }

    @Override
    public String getDescription() {
        String currentDate = LocalDate.now().toString();
        String timeZone = ZoneId.systemDefault().getId();
        return """
                Search the web. Returns titles, URLs, snippets, and available metadata.
                Current date: %s (%s).

                - start_date / end_date: optional, YYYY-MM-DD, filters by published date, inclusive.
                  Convert relative requests such as "last week" into dates.
                - include_images: when true, returns image URLs (not image files); default false.
                - allowed_domains: only search these domains.
                - blocked_domains: exclude these domains; cannot be used with allowed_domains.

                Cite sources with markdown hyperlinks.
                """.formatted(currentDate, timeZone);
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("type", "string");
        query.put("description", "The search query to use");

        Map<String, Object> allowed = new LinkedHashMap<>();
        allowed.put("type", "array");
        allowed.put("description", "Only include search results from these domains");
        allowed.put("items", Map.of("type", "string"));

        Map<String, Object> blocked = new LinkedHashMap<>();
        blocked.put("type", "array");
        blocked.put("description", "Never include search results from these domains");
        blocked.put("items", Map.of("type", "string"));

        Map<String, Object> startDate = new LinkedHashMap<>();
        startDate.put("type", "string");
        startDate.put("description", "Optional inclusive lower published-date bound, YYYY-MM-DD");

        Map<String, Object> endDate = new LinkedHashMap<>();
        endDate.put("type", "string");
        endDate.put("description", "Optional inclusive upper published-date bound, YYYY-MM-DD");

        Map<String, Object> includeImages = new LinkedHashMap<>();
        includeImages.put("type", "boolean");
        includeImages.put("description", "When true, return image URLs with results; default false");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("query", query);
        properties.put("allowed_domains", allowed);
        properties.put("blocked_domains", blocked);
        properties.put("start_date", startDate);
        properties.put("end_date", endDate);
        properties.put("include_images", includeImages);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of("query"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        long start = System.currentTimeMillis();
        try {
            Map<String, Object> params = ToolArgs.mapStrict(input);
            // 必须用 ToolArgs.str：String.valueOf(null) 会得到字面量 "null"，
            // 长度 4 能绕过下面的 >=2 校验，把 "null" 当查询词发给 provider。
            String query = ToolArgs.str(params.get("query"));
            if (StringUtils.isBlank(query) || query.length() < 2) {
                return failure("web_search 失败：query 至少 2 个字符");
            }

            List<String> allowedDomains = readStringList(params.get("allowed_domains"));
            List<String> blockedDomains = readStringList(params.get("blocked_domains"));
            if (!allowedDomains.isEmpty() && !blockedDomains.isEmpty()) {
                return failure("web_search 失败：不能同时指定 allowed_domains 与 blocked_domains");
            }
            SearchDateRange dateRange;
            try {
                dateRange = readDateRange(params);
            } catch (IllegalArgumentException e) {
                return failure("web_search 失败：" + e.getMessage());
            }
            boolean includeImages = readBoolean(params.get("include_images"));

            List<ProviderPlan> plans = resolveProviderPlans(requireWebSearchProperties(context), context);
            if (plans.isEmpty()) {
                return failure("web_search 未配置。请配置 GPT/OpenAI（web_search.gpt_*）、Grok/xAI 或启用 Tavily keyless。");
            }
            plans = prioritizeProviderPlans(plans, dateRange, includeImages);
            // 缺失 HTTP 端口是配置问题，不是某个 provider 的失败：提前抛，
            // 否则每个 provider 都会以"Grok 缺少 RemoteHttpPort"的名义失败一遍。
            context.requireRuntimeDependencies().requireRemoteHttpPort();

            Exception lastError = null;
            SearchBundle emptyBundle = null;
            String emptyProvider = null;
            // provider 按优先级逐个尝试；单个供应商超时或响应格式异常时，继续使用下一个可用后端。
            for (ProviderPlan plan : plans) {
                try {
                    SearchProvider provider = newProvider(plan, context);
                    SearchBundle bundle = provider.search(new SearchRequest(
                            query, allowedDomains, blockedDomains, dateRange, includeImages, plan.config()));
                    if (bundle.hits() != null && !bundle.hits().isEmpty()) {
                        double durationSeconds = (System.currentTimeMillis() - start) / 1000.0;
                        return buildSuccess(query, plan.name(), bundle, durationSeconds);
                    }
                    // 0 条结果同样视为不可用：例如 Firecrawl 结构变化时曾解析出空数组，
                    // 若直接当成功返回，后面的 AnySearch/LangSearch 等永远轮不到。
                    if (emptyBundle == null) {
                        emptyBundle = bundle;
                        emptyProvider = plan.name();
                    }
                    log.info("{} WebSearch provider {} returned no hits, try next",
                            requestId(context), plan.name());
                } catch (Exception e) {
                    lastError = e;
                    log.warn("{} WebSearch provider {} failed, try next: {}",
                            requestId(context), plan.name(), e.getMessage());
                }
            }
            if (emptyBundle != null) {
                // 所有后端都成功但都没结果时，如实返回空结果，而不是伪装成全部失败。
                double durationSeconds = (System.currentTimeMillis() - start) / 1000.0;
                return buildSuccess(query, emptyProvider, emptyBundle, durationSeconds);
            }
            String msg = "web_search 全部 provider 失败"
                    + (lastError == null ? "" : "：" + lastError.getMessage());
            return failure(msg);
        } catch (Exception e) {
            log.error("{} WebSearch execute error, input={}", requestId(context), input, e);
            return failure("web_search 执行失败：" + StringUtils.defaultIfBlank(e.getMessage(), e.getClass().getSimpleName()));
        }
    }

    /** 按 plan 构造 provider；HTTP 端口惰性取，避免 provider 构造时就要求依赖齐备。 */
    private SearchProvider newProvider(ProviderPlan plan, AgentContext context) {
        return switch (plan.name()) {
            case "grok" -> new GrokSearchProvider(() -> context.requireRuntimeDependencies().requireRemoteHttpPort());
            case "gpt" -> new GptSearchProvider(() -> context.requireRuntimeDependencies().requireRemoteHttpPort());
            case "exa" -> new ExaSearchProvider(() -> context.requireRuntimeDependencies().requireRemoteHttpPort());
            case "anysearch" -> new AnySearchProvider(() -> context.requireRuntimeDependencies().requireRemoteHttpPort());
            case "langsearch" -> new LangSearchProvider(() -> context.requireRuntimeDependencies().requireRemoteHttpPort());
            case "diffbot" -> new DiffbotSearchProvider(() -> context.requireRuntimeDependencies().requireRemoteHttpPort());
            case "keenable" -> new KeenableSearchProvider(() -> context.requireRuntimeDependencies().requireRemoteHttpPort());
            case "firecrawl" -> new FirecrawlSearchProvider(() -> context.requireRuntimeDependencies().requireRemoteHttpPort());
            case "firecrawl-public" -> new FirecrawlPublicMcpSearchProvider(() -> context.requireRuntimeDependencies().requireRemoteHttpPort());
            case "tavily", "tavily-keyless" -> new TavilySearchProvider(() -> context.requireRuntimeDependencies().requireRemoteHttpPort());
            case "ddgs" -> new DdgsSearchProvider(() -> context.requireRuntimeDependencies().requireRemoteHttpPort());
            case "exa-mcp" -> new KeylessMcpSearchProvider("exa-mcp", "web_search_exa",
                    () -> context.requireRuntimeDependencies().requireRemoteHttpPort());
            case "parallel-mcp" -> new KeylessMcpSearchProvider("parallel-mcp", "web_search",
                    () -> context.requireRuntimeDependencies().requireRemoteHttpPort());
            case "brave" -> new BraveSearchProvider(() -> context.requireRuntimeDependencies().requireRemoteHttpPort());
            default -> throw new IllegalStateException("unknown provider: " + plan.name());
        };
    }

    private ToolResultPayload buildSuccess(String query,
                                           String providerName,
                                           SearchBundle bundle,
                                           double durationSeconds) {
        List<SearchHit> hits = bundle.hits() == null ? List.of() : bundle.hits();
        List<Map<String, Object>> hitRows = new ArrayList<>(hits.size());
        for (SearchHit hit : hits) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("title", hit.title());
            row.put("url", hit.url());
            if (StringUtils.isNotBlank(hit.snippet())) {
                row.put("snippet", hit.snippet());
            }
            row.put("publishedDate", StringUtils.defaultIfBlank(hit.publishedDate(), "unknown"));
            row.put("author", StringUtils.defaultIfBlank(hit.author(), "unknown"));
            if (StringUtils.isNotBlank(hit.faviconUrl())) {
                row.put("faviconUrl", hit.faviconUrl());
            }
            if (hit.images() != null && !hit.images().isEmpty()) {
                List<Map<String, Object>> images = new ArrayList<>(hit.images().size());
                for (SearchImage image : hit.images()) {
                    Map<String, Object> imageRow = new LinkedHashMap<>();
                    imageRow.put("imageUrl", image.imageUrl());
                    if (StringUtils.isNotBlank(image.thumbnailUrl())) {
                        imageRow.put("thumbnailUrl", image.thumbnailUrl());
                    }
                    if (StringUtils.isNotBlank(image.pageUrl())) {
                        imageRow.put("pageUrl", image.pageUrl());
                    }
                    if (StringUtils.isNotBlank(image.title())) {
                        imageRow.put("title", image.title());
                    }
                    if (StringUtils.isNotBlank(image.sourceDomain())) {
                        imageRow.put("sourceDomain", image.sourceDomain());
                    }
                    images.add(imageRow);
                }
                row.put("images", images);
            }
            hitRows.add(row);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tool", "web_search");
        data.put("ok", Boolean.TRUE);
        data.put("query", query);
        data.put("provider", providerName);
        data.put("durationSec", Math.round(durationSeconds * 100.0) / 100.0);
        if (StringUtils.isNotBlank(bundle.summary())) {
            data.put("summary", bundle.summary().trim());
        }
        if (bundle.timeFilter() != null) {
            data.put("timeFilter", bundle.timeFilter().toMap());
        }
        data.put("imageResult", bundle.imageResult() == null
                ? SearchDateSupport.imageUnsupported(false).toMap()
                : bundle.imageResult().toMap());
        data.put("hits", hitRows);
        data.put("reminder", "Cite sources with markdown hyperlinks in the final answer.");
        return ToolResultPayload.fromData(data);
    }

    private static SearchDateRange readDateRange(Map<String, Object> params) {
        LocalDate start = readDate(params.get("start_date"), "start_date");
        LocalDate end = readDate(params.get("end_date"), "end_date");
        if (start == null && end == null) {
            return null;
        }
        if (start != null && end != null && start.isAfter(end)) {
            throw new IllegalArgumentException("start_date 不能晚于 end_date");
        }
        return new SearchDateRange(start, end);
    }

    private static LocalDate readDate(Object raw, String field) {
        String text = ToolArgs.str(raw);
        if (StringUtils.isBlank(text)) {
            return null;
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(field + " 必须是 YYYY-MM-DD");
        }
    }

    private static boolean readBoolean(Object raw) {
        if (raw instanceof Boolean bool) {
            return bool;
        }
        return "true".equalsIgnoreCase(ToolArgs.str(raw));
    }

    private static List<ProviderPlan> prioritizeProviderPlans(List<ProviderPlan> plans,
                                                               SearchDateRange dateRange,
                                                               boolean includeImages) {
        if (dateRange == null && !includeImages) {
            return plans;
        }
        List<ProviderPlan> sorted = new ArrayList<>(plans);
        sorted.sort(Comparator
                .comparingInt((ProviderPlan plan) -> datePriority(plan.name(), dateRange))
                .thenComparingInt(plan -> includeImages
                        && !SearchProviderCapabilities.of(plan.name()).supportsImages() ? 1 : 0));
        return sorted;
    }

    private static int datePriority(String providerName, SearchDateRange dateRange) {
        if (dateRange == null) {
            return 0;
        }
        SearchProviderCapabilities capabilities = SearchProviderCapabilities.of(providerName);
        if (capabilities.supportsExactDateRange()) {
            return 0;
        }
        if (capabilities.supportsRelativeDateRange()
                && SearchDateSupport.relativeWindow(dateRange) != null) {
            return 1;
        }
        if (capabilities.supportsQueryDateHint()) {
            return 2;
        }
        return 3;
    }

    /**
     * auto: exa → tavily → firecrawl → anysearch → langsearch → diffbot → keenable → tavily-keyless → ddgs → exa-mcp → parallel-mcp → brave → grok → gpt
     * gpt / grok / exa / anysearch / langsearch / diffbot / keenable / firecrawl / tavily / tavily-keyless / ddgs / exa-mcp / parallel-mcp / firecrawl-public / brave / disabled 为强制模式
     */
    private List<ProviderPlan> resolveProviderPlans(WebSearchProperties config, AgentContext context) {
        String mode = StringUtils.defaultIfBlank(config.getMode(), "auto").trim().toLowerCase(Locale.ROOT);
        List<ProviderPlan> plans = new ArrayList<>();
        if ("disabled".equals(mode)) {
            return plans;
        }

        ProviderPlan grok = resolveGrokPlan(config, context);
        ProviderPlan gpt = resolveGptPlan(config);
        ProviderPlan exa = resolveExaPlan(config);
        ProviderPlan anysearch = resolveAnySearchPlan(config);
        ProviderPlan langsearch = resolveLangSearchPlan(config);
        ProviderPlan diffbot = resolveDiffbotPlan(config);
        ProviderPlan keenable = resolveKeenablePlan(config);
        ProviderPlan firecrawl = resolveFirecrawlPlan(config);
        ProviderPlan tavily = resolveTavilyPlan(config);
        ProviderPlan tavilyKeyless = resolveTavilyKeylessPlan(config);
        String braveKey = StringUtils.trimToNull(config.getBraveApiKey());
        ProviderPlan ddgs = resolveDdgsPlan(config, context);
        ProviderPlan exaMcp = resolveExaMcpPlan(config);
        ProviderPlan parallelMcp = resolveParallelMcpPlan(config);
        ProviderPlan firecrawlPublic = resolveFirecrawlPublicPlan(config);

        // 强制模式：只放该 provider，配置缺失则返回空列表（由调用方报「未配置」）。
        switch (mode) {
            case "grok", "xai" -> addIfPresent(plans, grok);
            case "gpt", "openai" -> addIfPresent(plans, gpt);
            case "exa" -> addIfPresent(plans, exa);
            case "anysearch" -> addIfPresent(plans, anysearch);
            case "langsearch" -> addIfPresent(plans, langsearch);
            case "diffbot" -> addIfPresent(plans, diffbot);
            case "keenable" -> addIfPresent(plans, keenable);
            case "firecrawl" -> addIfPresent(plans, firecrawl);
            case "firecrawl-public" -> addIfPresent(plans, firecrawlPublic);
            case "tavily" -> addIfPresent(plans, tavily);
            case "tavily-keyless", "tavily_keyless" -> addIfPresent(plans, tavilyKeyless);
            case "ddgs" -> addIfPresent(plans, ddgs);
            case "exa-mcp" -> addIfPresent(plans, exaMcp);
            case "parallel-mcp" -> addIfPresent(plans, parallelMcp);
            case "brave" -> addKeyOnly(plans, "brave", braveKey);
            default -> {
                // auto 只加入实际具备凭据的 Provider，执行阶段才能按顺序安全尝试而不制造无意义错误。
                addIfPresent(plans, exa);
                addIfPresent(plans, tavily);
                addIfPresent(plans, firecrawl);
                addIfPresent(plans, anysearch);
                addIfPresent(plans, langsearch);
                addIfPresent(plans, diffbot);
                addIfPresent(plans, keenable);
                if (config.isKeylessFallbackEnabled()) {
                    addIfPresent(plans, tavilyKeyless);
                    addIfPresent(plans, ddgs);
                    addIfPresent(plans, exaMcp);
                    addIfPresent(plans, parallelMcp);
                }
                addKeyOnly(plans, "brave", braveKey);
                addIfPresent(plans, grok);
                addIfPresent(plans, gpt);
            }
        }
        return plans;
    }

    private static void addIfPresent(List<ProviderPlan> plans, ProviderPlan plan) {
        if (plan != null) {
            plans.add(plan);
        }
    }

    private static void addKeyOnly(List<ProviderPlan> plans, String name, String apiKey) {
        if (apiKey != null) {
            plans.add(new ProviderPlan(name, new ProviderConfig(apiKey, null, null, null)));
        }
    }

    private ProviderPlan resolveGptPlan(WebSearchProperties config) {
        String apiKey = StringUtils.trimToNull(config.getGptApiKey());
        if (apiKey == null) {
            return null;
        }
        String baseUrl = StringUtils.defaultIfBlank(
                config.getGptBaseUrl(), "https://api.openai.com/v1").trim();
        String model = StringUtils.defaultIfBlank(config.getGptModel(), "gpt-4.1").trim();
        String interfaceUrl = StringUtils.defaultIfBlank(
                config.getGptInterfaceUrl(), "/responses").trim();
        return new ProviderPlan("gpt", new ProviderConfig(apiKey, baseUrl, interfaceUrl, model));
    }

    private ProviderPlan resolveExaPlan(WebSearchProperties config) {
        String apiKey = StringUtils.trimToNull(config.getExaApiKey());
        if (apiKey == null) {
            return null;
        }
        String searchUrl = StringUtils.defaultIfBlank(
                config.getExaSearchUrl(), "https://api.exa.ai/search").trim();
        return new ProviderPlan("exa", new ProviderConfig(apiKey, searchUrl, null, null));
    }

    private ProviderPlan resolveAnySearchPlan(WebSearchProperties config) {
        String apiKey = StringUtils.trimToNull(config.getAnysearchApiKey());
        if (apiKey == null) {
            return null;
        }
        String searchUrl = StringUtils.defaultIfBlank(
                config.getAnysearchSearchUrl(), "https://api.anysearch.com/v1/search").trim();
        return new ProviderPlan("anysearch", new ProviderConfig(apiKey, searchUrl, null, null));
    }

    private ProviderPlan resolveFirecrawlPlan(WebSearchProperties config) {
        String apiKey = StringUtils.trimToNull(config.getFirecrawlApiKey());
        if (apiKey == null) {
            return null;
        }
        String searchUrl = StringUtils.defaultIfBlank(
                config.getFirecrawlSearchUrl(), "https://api.firecrawl.dev/v2/search").trim();
        return new ProviderPlan("firecrawl", new ProviderConfig(apiKey, searchUrl, null, null));
    }

    private ProviderPlan resolveLangSearchPlan(WebSearchProperties config) {
        String apiKey = StringUtils.trimToNull(config.getLangsearchApiKey());
        if (apiKey == null) return null;
        String endpoint = StringUtils.defaultIfBlank(config.getLangsearchSearchUrl(),
                "https://api.langsearch.com/v1/web-search").trim();
        return new ProviderPlan("langsearch", new ProviderConfig(apiKey, endpoint, null, null));
    }

    private ProviderPlan resolveDiffbotPlan(WebSearchProperties config) {
        String apiKey = StringUtils.trimToNull(config.getDiffbotApiKey());
        if (apiKey == null) return null;
        String endpoint = StringUtils.defaultIfBlank(config.getDiffbotSearchUrl(),
                "https://llm.diffbot.com/api/v1/web_search").trim();
        return new ProviderPlan("diffbot", new ProviderConfig(apiKey, endpoint, null, null));
    }

    private ProviderPlan resolveKeenablePlan(WebSearchProperties config) {
        String apiKey = StringUtils.trimToNull(config.getKeenableApiKey());
        if (apiKey == null) return null;
        String endpoint = StringUtils.defaultIfBlank(config.getKeenableSearchUrl(),
                "https://api.keenable.ai/v1/search").trim();
        return new ProviderPlan("keenable", new ProviderConfig(apiKey, endpoint, null, null));
    }

    private ProviderPlan resolveTavilyPlan(WebSearchProperties config) {
        String apiKey = StringUtils.trimToNull(config.getTavilyApiKey());
        if (apiKey == null) {
            return null;
        }
        String searchUrl = StringUtils.defaultIfBlank(
                config.getTavilySearchUrl(), "https://api.tavily.com/search").trim();
        return new ProviderPlan("tavily", new ProviderConfig(apiKey, searchUrl, null, null));
    }

    private ProviderPlan resolveTavilyKeylessPlan(WebSearchProperties config) {
        if (!config.isTavilyKeylessEnabled()) {
            return null;
        }
        String searchUrl = StringUtils.defaultIfBlank(
                config.getTavilySearchUrl(), "https://api.tavily.com/search").trim();
        return new ProviderPlan("tavily-keyless", new ProviderConfig(null, searchUrl, null, null));
    }

    private ProviderPlan resolveDdgsPlan(WebSearchProperties config, AgentContext context) {
        String endpoint = StringUtils.trimToNull(config.getDdgsSearchUrl());
        if (endpoint == null && context != null && context.getRuntimeDependencies() != null
                && context.getRuntimeDependencies().getCuteConfig() != null) {
            String base = StringUtils.trimToNull(context.getRuntimeDependencies().getCuteConfig().getWebFetchUrl());
            if (base != null) {
                endpoint = StringUtils.removeEnd(base, "/") + "/v1/tool/web_search";
            }
        }
        return endpoint == null ? null : new ProviderPlan("ddgs", new ProviderConfig(null, endpoint, null, null));
    }

    private ProviderPlan resolveExaMcpPlan(WebSearchProperties config) {
        return new ProviderPlan("exa-mcp", new ProviderConfig(null,
                StringUtils.defaultIfBlank(config.getExaMcpUrl(), "https://mcp.exa.ai/mcp"), null, null));
    }

    private ProviderPlan resolveParallelMcpPlan(WebSearchProperties config) {
        return new ProviderPlan("parallel-mcp", new ProviderConfig(null,
                StringUtils.defaultIfBlank(config.getParallelMcpUrl(), "https://search.parallel.ai/mcp"), null, null));
    }

    private ProviderPlan resolveFirecrawlPublicPlan(WebSearchProperties config) {
        String endpoint = StringUtils.defaultIfBlank(config.getFirecrawlMcpUrl(),
                "https://mcp.firecrawl.dev/v2/mcp").trim();
        return new ProviderPlan("firecrawl-public", new ProviderConfig(null, endpoint, null, null));
    }

    private ProviderPlan resolveGrokPlan(WebSearchProperties config, AgentContext context) {
        String apiKey = StringUtils.trimToNull(config.getGrokApiKey());
        String baseUrl = StringUtils.trimToNull(config.getGrokBaseUrl());
        String model = StringUtils.trimToNull(config.getGrokModel());
        String interfaceUrl = StringUtils.defaultIfBlank(
                config.getGrokInterfaceUrl(), "/v1/chat/completions");

        LLMSettings llm = resolveAgentLlmSettings(context);
        if (llm != null) {
            // WebSearch 专用配置优先，缺失项才借用当前 Agent LLM 配置，避免搜索设置覆盖对话模型。
            if (apiKey == null) {
                apiKey = StringUtils.trimToNull(llm.getApiKey());
            }
            if (baseUrl == null) {
                baseUrl = StringUtils.trimToNull(llm.getBaseUrl());
            }
            if (model == null) {
                model = StringUtils.trimToNull(llm.getModel());
            }
            if (StringUtils.isBlank(config.getGrokInterfaceUrl())
                    && StringUtils.isNotBlank(llm.getInterfaceUrl())) {
                interfaceUrl = llm.getInterfaceUrl().trim();
            }
        }

        if (StringUtils.isBlank(apiKey) || StringUtils.isBlank(baseUrl) || StringUtils.isBlank(model)) {
            return null;
        }

        // auto 下仅当模型像 grok/xai，或显式配置了 grok_* 时启用
        boolean explicitGrokConfig = StringUtils.isNotBlank(config.getGrokApiKey())
                || StringUtils.isNotBlank(config.getGrokBaseUrl())
                || StringUtils.isNotBlank(config.getGrokModel());
        if (!explicitGrokConfig && !looksLikeGrokModel(model) && !looksLikeXaiEndpoint(baseUrl)) {
            // auto 模式不能把任意 OpenAI 兼容模型误当成 Grok 搜索后端，避免错误发送 search 参数。
            return null;
        }
        return new ProviderPlan("grok", new ProviderConfig(apiKey, baseUrl, interfaceUrl, model));
    }

    private LLMSettings resolveAgentLlmSettings(AgentContext context) {
        if (context == null || context.getRuntimeDependencies() == null) {
            return null;
        }
        try {
            String modelName = null;
            if (context.getRuntimeDependencies().getCuteConfig() != null) {
                modelName = context.getRuntimeDependencies().getCuteConfig().getReactModelName();
            }
            return context.getRuntimeDependencies().resolveLlmSettings(modelName);
        } catch (Exception e) {
            log.debug("{} resolve llm settings for web search skipped: {}", requestId(context), e.getMessage());
            return null;
        }
    }

    private static boolean looksLikeGrokModel(String model) {
        if (StringUtils.isBlank(model)) {
            return false;
        }
        String m = model.toLowerCase(Locale.ROOT);
        return m.contains("grok") || m.contains("xai");
    }

    private static boolean looksLikeXaiEndpoint(String baseUrl) {
        if (StringUtils.isBlank(baseUrl)) {
            return false;
        }
        String u = baseUrl.toLowerCase(Locale.ROOT);
        return u.contains("x.ai") || u.contains("xai");
    }

    private List<String> readStringList(Object value) {
        List<String> result = new ArrayList<>();
        if (!(value instanceof List<?> list)) {
            return result;
        }
        for (Object item : list) {
            if (item == null) {
                continue;
            }
            String text = String.valueOf(item).trim();
            if (StringUtils.isNotBlank(text)) {
                result.add(text);
            }
        }
        return result;
    }

    private ToolResultPayload failure(String message) {
        return ToolResultPayload.failureFrom(message, null);
    }

    private String requestId(AgentContext context) {
        return context == null ? "unknown" : StringUtils.defaultString(context.getRequestId(), "unknown");
    }

    /**
     * WebSearch 配置唯一入口。缺席（老装配未注入）时抛错而不是静默回落 CuteConfig：
     * 那 13 个 getter 已从 CuteConfig 删除，回落只会把问题推到运行时才暴露。
     */
    private WebSearchProperties requireWebSearchProperties(AgentContext context) {
        WebSearchProperties properties = context.requireRuntimeDependencies().getOptionalWebSearchProperties();
        if (properties == null) {
            throw new IllegalStateException("WebSearchTool 缺少 WebSearchProperties（检查 app 侧装配）");
        }
        return properties;
    }

    /**
     * 一个待尝试的 provider：名称 + 运行配置。
     */
    private record ProviderPlan(String name, ProviderConfig config) {
    }
}
