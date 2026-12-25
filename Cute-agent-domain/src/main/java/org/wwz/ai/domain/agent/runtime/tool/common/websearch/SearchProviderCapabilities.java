package org.wwz.ai.domain.agent.runtime.tool.common.websearch;

import java.util.Map;

/**
 * Provider 能力矩阵的单一事实源；Java 与 Python 保持同名同义。
 */
public record SearchProviderCapabilities(String provider,
                                         boolean supportsExactDateRange,
                                         boolean supportsRelativeDateRange,
                                         boolean supportsQueryDateHint,
                                         boolean supportsImages,
                                         boolean supportsFavicon,
                                         boolean supportsAuthor,
                                         boolean supportsPublishedDate) {

    public static final String MODE_PROVIDER = "provider";
    public static final String MODE_QUERY = "query";
    public static final String MODE_UNSUPPORTED = "unsupported";
    public static final String IMAGE_DISABLED = "disabled";

    private static final Map<String, SearchProviderCapabilities> PROVIDERS = Map.ofEntries(
            Map.entry("tavily", provider("tavily", true, true, true, true, true, true)),
            Map.entry("tavily-keyless", provider("tavily-keyless", true, true, true, true, true, true)),
            Map.entry("exa", provider("exa", true, true, true, true, true, true)),
            Map.entry("brave", provider("brave", true, true, true, false, true, false)),
            Map.entry("firecrawl", provider("firecrawl", true, false, true, true, true, true)),
            Map.entry("firecrawl-public", provider("firecrawl-public", false, false, true, false, true, true)),
            Map.entry("langsearch", provider("langsearch", false, true, true, false, true, false)),
            Map.entry("ddgs", provider("ddgs", false, true, true, false, true, false)),
            Map.entry("diffbot", provider("diffbot", false, false, true, false, true, true)),
            Map.entry("keenable", provider("keenable", true, false, false, false, false, true)),
            Map.entry("anysearch", provider("anysearch", false, false, true, false, true, true)),
            Map.entry("grok", provider("grok", false, false, true, false, true, false)),
            Map.entry("gpt", provider("gpt", false, false, true, false, true, false)),
            Map.entry("exa-mcp", provider("exa-mcp", false, false, true, false, false, false)),
            Map.entry("parallel-mcp", provider("parallel-mcp", false, false, true, false, false, false))
    );

    private static SearchProviderCapabilities provider(String name,
                                                       boolean exactDates,
                                                       boolean relativeDates,
                                                       boolean images,
                                                       boolean favicon,
                                                       boolean author,
                                                       boolean publishedDate) {
        return new SearchProviderCapabilities(name, exactDates, relativeDates, true,
                images, favicon, author, publishedDate);
    }

    public static SearchProviderCapabilities of(String providerName) {
        String normalized = providerName == null ? "" : providerName.trim().toLowerCase();
        SearchProviderCapabilities capabilities = PROVIDERS.get(normalized);
        if (capabilities != null) {
            return capabilities;
        }
        return new SearchProviderCapabilities(normalized, false, false, false,
                false, false, false, false);
    }

    public static Map<String, SearchProviderCapabilities> all() {
        return PROVIDERS;
    }

    public String timeFilterMode(SearchDateRange range) {
        if (range == null || range.isEmpty()) {
            return null;
        }
        if (supportsExactDateRange) {
            return MODE_PROVIDER;
        }
        if (supportsRelativeDateRange && SearchDateSupport.relativeWindow(range) != null) {
            return MODE_PROVIDER;
        }
        return supportsQueryDateHint ? MODE_QUERY : MODE_UNSUPPORTED;
    }

    public SearchTimeFilter timeFilter(SearchDateRange range, String reason) {
        if (range == null || range.isEmpty()) {
            return null;
        }
        String mode = timeFilterMode(range);
        boolean applied = !MODE_UNSUPPORTED.equals(mode);
        return new SearchTimeFilter(
                range.startDate() == null ? null : range.startDate().toString(),
                range.endDate() == null ? null : range.endDate().toString(),
                applied,
                mode,
                reason);
    }

    public SearchImageResult imageResult(boolean requested) {
        if (!requested) {
            return new SearchImageResult(false, false, IMAGE_DISABLED, null);
        }
        if (supportsImages) {
            return new SearchImageResult(true, true, MODE_PROVIDER, null);
        }
        return new SearchImageResult(true, false, MODE_UNSUPPORTED,
                "provider does not support image URLs");
    }
}
