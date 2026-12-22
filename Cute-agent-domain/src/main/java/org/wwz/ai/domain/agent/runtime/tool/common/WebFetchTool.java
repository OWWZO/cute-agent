package org.wwz.ai.domain.agent.runtime.tool.common;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpRequest;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpResponse;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.llm.LLM;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolArgs;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolCancellationPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemas;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolTimeoutPolicy;
import org.wwz.ai.domain.agent.runtime.tool.access.ToolAccessPolicy;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.types.agent.config.WebFetchProperties;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * WebFetch：调用 Python 抓取正文；智能提炼开启时再用 prompt 经小模型处理。
 * 网页抓取和正文提取委托给 cute-tool /v1/tool/web_fetch。
 */
@Slf4j
public class WebFetchTool implements BaseTool {

    public static final String TOOL_NAME = "web_fetch";

    private static final int MAX_URL_LENGTH = 2000;
    private static final int MAX_MARKDOWN_LENGTH = 100_000;
    private static final long WEB_FETCH_SERVICE_TIMEOUT_SECONDS = 120L;
    private static final int EXTRACT_TIMEOUT_SECONDS = 90;

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.readOnly(ToolSideEffectScope.NETWORK, true, true).toBuilder()
                .timeout(ToolTimeoutPolicy.timed(120_000L, 120_000L, false))
                .cancellation(ToolCancellationPolicy.supported(
                        ToolCancellationPolicy.Cleanup.BEST_EFFORT, "网页抓取已取消"))
                .outputSchema(ToolOutputSchemas.webFetch())
                .build();
    }

    @Override
    public String getDescription() {
        return isSmartExtractEnabled(null) ? smartExtractDescription() : rawFetchDescription();
    }

    @Override
    public String getDescription(AgentContext context) {
        return isSmartExtractEnabled(context) ? smartExtractDescription() : rawFetchDescription();
    }

    private static String smartExtractDescription() {
        return """
                IMPORTANT: web_fetch WILL FAIL for authenticated or private URLs. Prefer specialized MCP tools for GitHub/Confluence/etc.

                Fetches and extracts content from a URL through the cute-tool Python service, then processes it with a prompt using a secondary model.
                - Inputs: url (required), prompt (required — what to extract/analyze)
                - Python handles redirects, HTML body extraction, JSON-as-text, and a Firecrawl/Jina Reader fallback when an HTML page has no extractable body
                - A 200 response may still be a JS app shell, login page, cookie wall, or navigation-only content; if the result is empty, suspiciously short, or unrelated to the requested page, do not trust it as the full content
                - In that case, use exec_command in the sandbox to open a browser (or use browser/agent_browser) and read the rendered page; do not repeat the same web_fetch URL
                - The extracted page content is analyzed only against the provided prompt
                - Read-only; does not write files
                """;
    }

    private static String rawFetchDescription() {
        return """
                IMPORTANT: web_fetch WILL FAIL for authenticated or private URLs. Prefer specialized MCP tools for GitHub/Confluence/etc.

                Fetches and returns the extracted page content from a URL through the cute-tool Python service.
                - Inputs: url (required)
                - Python handles redirects, HTML body extraction, JSON-as-text, and a Firecrawl/Jina Reader fallback when an HTML page has no extractable body
                - A 200 response may still be a JS app shell, login page, cookie wall, or navigation-only content; if the result is empty, suspiciously short, or unrelated to the requested page, do not trust it as the full content
                - In that case, use exec_command in the sandbox to open a browser (or use browser/agent_browser) and read the rendered page; do not repeat the same web_fetch URL
                - The page content is returned as fetched; no secondary model is called
                - Read-only; does not write files
                """;
    }

    @Override
    public Map<String, Object> toParams() {
        return buildParams(WebFetchProperties.builder().build().isSmartExtract());
    }

    @Override
    public Map<String, Object> toParams(AgentContext context) {
        return buildParams(isSmartExtractEnabled(context));
    }

    private static Map<String, Object> buildParams(boolean includePrompt) {
        Map<String, Object> url = new LinkedHashMap<>();
        url.put("type", "string");
        url.put("description", "The URL to fetch content from (http/https)");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("url", url);

        List<String> required = new java.util.ArrayList<>();
        required.add("url");
        if (includePrompt) {
            Map<String, Object> prompt = new LinkedHashMap<>();
            prompt.put("type", "string");
            prompt.put("description", "The prompt to run on the fetched content (what to extract or analyze)");
            properties.put("prompt", prompt);
            required.add("prompt");
        }

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", required);
        return parameters;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Object execute(Object input, AgentContext context) {
        long start = System.currentTimeMillis();
        String rawUrl = "";
        String prompt = "";
        try {
            boolean smartExtract = isSmartExtractEnabled(context);
            Map<String, Object> params = ToolArgs.mapStrict(input);
            rawUrl = StringUtils.trimToEmpty(valueAsString(params.get("url")));
            prompt = StringUtils.trimToEmpty(valueAsString(params.get("prompt")));
            if (StringUtils.isBlank(rawUrl)) {
                return failure("web_fetch 失败：url 不能为空", rawUrl, prompt);
            }
            if (smartExtract && StringUtils.isBlank(prompt)) {
                return failure("web_fetch 失败：prompt 不能为空（需说明要从页面提取/分析什么）", rawUrl, prompt);
            }

            validateUrl(rawUrl);
            ToolAccessPolicy accessPolicy = context == null
                    ? null
                    : context.getToolAccessPolicy();
            PageLoadResult loadResult = loadPage(rawUrl, prompt, context, accessPolicy);
            FetchedPage fetch = loadResult.page();
            String markdown = truncateContent(fetch.content());
            ExtractOutcome extracted = smartExtract
                    ? applyPromptToContent(prompt, markdown, context)
                    : ExtractOutcome.raw(markdown);
            long durationMs = System.currentTimeMillis() - start;

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("tool", "web_fetch");
            data.put("ok", Boolean.TRUE);
            data.put("url", fetch.finalUrl());
            data.put("status", fetch.statusCode());
            if (StringUtils.isNotBlank(fetch.statusText())) {
                data.put("statusText", fetch.statusText());
            }
            data.put("bytes", fetch.content().getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
            data.put("durationMs", durationMs);
            if (smartExtract) {
                data.put("prompt", prompt);
            }
            data.put("fromCache", loadResult.fromCache());
            data.put("contentFormat", fetch.contentFormat());
            data.put("contentSource", fetch.contentSource());
            data.put("wordCount", fetch.wordCount());
            if (fetch.metadata() != null && !fetch.metadata().isEmpty()) {
                data.put("metadata", fetch.metadata());
            }
            data.put("content", extracted.content());
            data.put("degraded", extracted.degraded());
            if (extracted.degraded()) {
                data.put("extractError", extracted.errorSummary());
                data.put("hint", "Page fetch succeeded; model extract failed, returned truncated page text.");
            }
            return ToolResultPayload.fromData(data);
        } catch (Exception e) {
            log.error("{} WebFetch execute error, url={}", requestId(context), rawUrl, e);
            Map<String, Object> detail = e instanceof WebFetchPageFetchException fetchException
                    ? fetchException.detail()
                    : failureDetails(rawUrl, prompt);
            return ToolResultPayload.failureFrom(
                    failureMessage(e),
                    detail
            );
        }
    }

    private PageLoadResult loadPage(String url,
                                    String prompt,
                                    AgentContext context,
                                    ToolAccessPolicy accessPolicy) throws Exception {
        try {
            boolean[] cacheHit = {false};
            WebFetchPageCache.FetchedPageSnapshot snapshot = WebFetchPageCache.getOrFetch(url, () -> {
                String origin = ToolAccessPolicy.originOf(url);
                if (accessPolicy != null) {
                    ToolAccessPolicy.WebFetchDecision access = accessPolicy.beforeWebFetch(url);
                    if (!access.allowed()) {
                        Map<String, Object> detail = failureDetails(url, prompt);
                        detail.put("failureClass", access.reason());
                        detail.put("retryable", access.retryable());
                        addCircuitDetail(detail, origin, access.circuitState(), access.retryAfterMs());
                        detail.put("hint", access.hint());
                        log.warn("{} WebFetch origin circuit blocked url={}, origin={}, reason={}, state={}",
                                requestId(context), url, origin, access.reason(), access.circuitState());
                        throw new WebFetchPageFetchException("web_fetch 失败：" + access.hint(), detail);
                    }
                }
                Object fetchedValue = fetchPage(url, prompt, context);
                if (fetchedValue instanceof ToolResultPayload failedPayload) {
                    throw new WebFetchPageFetchException(
                            "web_fetch 失败：页面抓取失败",
                            asFailureDetail(failedPayload));
                }
                if (!(fetchedValue instanceof FetchedPage page)) {
                    throw new WebFetchPageFetchException(
                            "web_fetch 失败：抓取结果不可用",
                            failureDetails(url, prompt));
                }
                WebFetchPageCache.FetchedPageSnapshot fetched = toSnapshot(page);
                if (fetched.statusCode() >= 200 && fetched.statusCode() < 300
                        && StringUtils.isNotBlank(fetched.content())) {
                    WebFetchPageCache.putSnapshot(url, fetched);
                }
                if (accessPolicy != null) {
                    accessPolicy.recordWebFetchSuccess(url);
                }
                return fetched;
            }, cacheHit);
            if (cacheHit[0]) {
                log.debug("{} WebFetch cache hit url={}", requestId(context), url);
                return new PageLoadResult(toFetchedPage(snapshot), true);
            }
            return new PageLoadResult(toFetchedPage(snapshot), false);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception exception) {
                throw exception;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw e;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asFailureDetail(ToolResultPayload payload) {
        Object data = payload.getLlmData();
        if (data instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return new LinkedHashMap<>();
    }

    private static WebFetchPageCache.FetchedPageSnapshot toSnapshot(FetchedPage page) {
        return new WebFetchPageCache.FetchedPageSnapshot(
                page.finalUrl(),
                page.statusCode(),
                page.statusText(),
                page.content(),
                page.contentFormat(),
                page.contentSource(),
                page.wordCount(),
                page.metadata(),
                System.currentTimeMillis()
        );
    }

    private static FetchedPage toFetchedPage(WebFetchPageCache.FetchedPageSnapshot snapshot) {
        return new FetchedPage(
                snapshot.finalUrl(),
                snapshot.statusCode(),
                snapshot.statusText(),
                snapshot.content(),
                snapshot.contentFormat(),
                snapshot.contentSource(),
                snapshot.wordCount(),
                snapshot.metadata()
        );
    }

    private static void recordAccessFailure(AgentContext context,
                                            String url,
                                            FetchFailureKind failureKind) {
        if (context != null
                && context.getToolAccessPolicy() != null
                && failureKind != null
                && !failureKind.failureClass().startsWith("document_provider_")) {
            context.getToolAccessPolicy().recordWebFetchFailure(
                    url,
                    failureKind.networkInfrastructure()
            );
        }
    }

    private Object fetchPage(String url, String prompt, AgentContext context) {
        try {
            return fetchFromPython(url, context);
        } catch (FetchHttpException e) {
            log.warn("{} WebFetch remote response failed, url={}, status={}", requestId(context), url, e.statusCode);
            FetchFailureKind failureKind = classifyFailure(e.statusCode, e.responseBody);
            recordAccessFailure(context, url, failureKind);
            Map<String, Object> detail = failureDetails(url, prompt);
            detail.put("status", e.statusCode);
            detail.put("statusText", StringUtils.defaultString(e.statusText));
            detail.put("responseBody", e.responseBody);
            if (StringUtils.isNotBlank(e.errorCode)) {
                detail.put("errorCode", e.errorCode);
            }
            if (StringUtils.isNotBlank(e.stage)) {
                detail.put("stage", e.stage);
            }
            if (e.details != null) {
                e.details.forEach(detail::putIfAbsent);
            }
            addFailurePolicy(detail, failureKind);
            addFailureCircuitDetail(detail, context, url);
            throw new WebFetchPageFetchException(
                    "web_fetch 失败：" + e.getMessage(),
                    detail
            );
        } catch (Exception e) {
            log.error("{} WebFetch execute error, url={}", requestId(context), url, e);
            FetchFailureKind failureKind = classifyFailure(e);
            recordAccessFailure(context, url, failureKind);
            Map<String, Object> detail = failureDetails(url, prompt);
            addFailurePolicy(detail, failureKind);
            addFailureCircuitDetail(detail, context, url);
            throw new WebFetchPageFetchException(
                    "web_fetch 失败：" + StringUtils.defaultIfBlank(e.getMessage(), e.getClass().getSimpleName()),
                    detail
            );
        }
    }

    private static void addFailurePolicy(Map<String, Object> detail, FetchFailureKind failureKind) {
        FetchFailureKind kind = failureKind == null ? FetchFailureKind.other() : failureKind;
        detail.put("failureClass", kind.failureClass());
        detail.put("retryable", kind.retryable());
        detail.put("hint", kind.hint());
    }

    private static void addFailureCircuitDetail(Map<String, Object> detail,
                                                AgentContext context,
                                                String url) {
        ToolAccessPolicy policy = context == null ? null : context.getToolAccessPolicy();
        if (policy == null) {
            return;
        }
        ToolAccessPolicy.CircuitSnapshot snapshot = policy.snapshot(url);
        addCircuitDetail(
                detail,
                snapshot.origin(),
                snapshot.circuitState(),
                snapshot.retryAfterMs()
        );
    }

    private static void addCircuitDetail(Map<String, Object> detail,
                                         String origin,
                                         ToolAccessPolicy.CircuitState circuitState,
                                         long retryAfterMs) {
        if (StringUtils.isNotBlank(origin)) {
            detail.put("origin", origin);
        }
        if (circuitState != null) {
            detail.put("circuitState", circuitState.name());
        }
        detail.put("retryAfterMs", retryAfterMs);
    }

    private static FetchFailureKind classifyFailure(int statusCode, String responseBody) {
        String errorCode = parseErrorCode(responseBody);
        String normalizedErrorCode = errorCode == null
                ? ""
                : errorCode.toUpperCase(Locale.ROOT);
        if ("CONTENT_EXTRACTION_FAILED".equals(normalizedErrorCode)
                || "CONTENT_EMPTY".equals(normalizedErrorCode)) {
            return FetchFailureKind.contentExtractionFailed();
        }
        if ("CONTENT_TYPE_UNSUPPORTED".equals(normalizedErrorCode)) {
            return FetchFailureKind.contentTypeUnsupported(parseDetectedType(responseBody));
        }
        if ("DOCUMENT_PROVIDER_NOT_CONFIGURED".equals(normalizedErrorCode)
                || "DOCUMENT_PROVIDER_FAILED".equals(normalizedErrorCode)) {
            return FetchFailureKind.documentFallback(parseDetectedType(responseBody));
        }
        if ("RESPONSE_TOO_LARGE".equals(normalizedErrorCode)) {
            return FetchFailureKind.responseTooLarge();
        }
        if ("WEB_FETCH_INTERNAL_ERROR".equals(normalizedErrorCode)) {
            return FetchFailureKind.serviceError();
        }
        if (Set.of(
                "DNS_FAILED",
                "PROXY_CONNECT_FAILED",
                "TLS_FAILED",
                "CONNECTION_FAILED",
                "DOWNLOAD_TIMEOUT",
                "DOWNLOAD_FAILED"
        ).contains(normalizedErrorCode)) {
            return FetchFailureKind.networkTransport(normalizedErrorCode);
        }
        if ("REMOTE_5XX".equals(normalizedErrorCode)) {
            return FetchFailureKind.upstream();
        }
        if (statusCode == 401 || statusCode == 402 || statusCode == 403 || statusCode == 429) {
            return FetchFailureKind.accessBlocked();
        }
        if (statusCode == 404) {
            return FetchFailureKind.sourceMissing();
        }
        if (statusCode == 408 || statusCode == 504) {
            return FetchFailureKind.timeout();
        }
        if (statusCode >= 500) {
            return FetchFailureKind.upstream();
        }
        if (statusCode > 0) {
            return FetchFailureKind.other();
        }
        String body = StringUtils.defaultString(responseBody).toLowerCase(Locale.ROOT);
        if (body.contains("cannot connect to host")
                || body.contains("connect call failed")
                || body.contains("connection refused")
                || body.contains("proxy")) {
            return FetchFailureKind.proxy();
        }
        if (body.contains("timeout")
                || body.contains("timed out")) {
            return FetchFailureKind.timeout();
        }
        return FetchFailureKind.other();
    }

    private static String parseErrorCode(String responseBody) {
        try {
            JSONObject error = JSON.parseObject(
                    StringUtils.defaultString(responseBody));
            return error == null ? null : error.getString("errorCode");
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String parseDetectedType(String responseBody) {
        try {
            JSONObject error = JSON.parseObject(
                    StringUtils.defaultString(responseBody));
            JSONObject details = error == null ? null : error.getJSONObject("details");
            return details == null
                    ? ""
                    : StringUtils.defaultString(details.getString("detectedType"));
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String failureMessage(Throwable error) {
        String message = StringUtils.defaultIfBlank(
                error.getMessage(),
                error.getClass().getSimpleName()
        );
        return message.startsWith("web_fetch 失败：")
                ? message
                : "web_fetch 失败：" + message;
    }

    private static FetchFailureKind classifyFailure(Throwable error) {
        boolean timeout = false;
        boolean network = false;
        Throwable cursor = error;
        while (cursor != null) {
            if (cursor instanceof SocketTimeoutException) {
                timeout = true;
            } else if (cursor instanceof UnknownHostException
                    || cursor instanceof ConnectException
                    || cursor instanceof SocketException
                    || cursor instanceof SSLException) {
                network = true;
            } else if (cursor instanceof IOException) {
                network = true;
            }
            if (cursor.getCause() == null || cursor.getCause() == cursor) {
                break;
            }
            cursor = cursor.getCause();
        }
        if (timeout) {
            return FetchFailureKind.timeout();
        }
        if (network) {
            return FetchFailureKind.proxy();
        }
        return classifyFailure(0, rootCauseSummary(error));
    }

    private FetchedPage fetchFromPython(String url, AgentContext context) throws Exception {
        CuteConfig config = context.requireRuntimeDependencies().requireCuteConfig();
        String endpoint = buildWebFetchEndpoint(config.getWebFetchUrl());
        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("requestId", StringUtils.defaultIfBlank(requestId(context), "web-fetch"));
        requestBody.put("url", url);
        requestBody.put("timeoutSeconds", WEB_FETCH_SERVICE_TIMEOUT_SECONDS);

        RemoteHttpResponse response = context.requireRuntimeDependencies().requireRemoteHttpPort().executeDetailed(RemoteHttpRequest.builder()
                .method("POST")
                .url(endpoint)
                .headers(Map.of("Accept", "application/json", "Content-Type", "application/json"))
                .body(JSON.toJSONString(requestBody))
                .connectTimeoutSeconds(30L)
                .readTimeoutSeconds(WEB_FETCH_SERVICE_TIMEOUT_SECONDS)
                .writeTimeoutSeconds(30L)
                .callTimeoutSeconds(WEB_FETCH_SERVICE_TIMEOUT_SECONDS)
                .build());

        int statusCode = response.getStatusCode();
        String responseBody = StringUtils.defaultString(response.getBody());
        if (statusCode < 200 || statusCode >= 300) {
            throw new FetchHttpException(
                    statusCode,
                    url,
                    response.getStatusText(),
                    StringUtils.abbreviate(responseBody, 2000)
            );
        }

        JSONObject root;
        try {
            root = JSON.parseObject(responseBody);
        } catch (Exception e) {
            throw new IllegalStateException("Invalid web_fetch response from cute-tool", e);
        }
        if (root == null) {
            throw new IllegalStateException("Empty web_fetch response from cute-tool");
        }
        Integer resultCode = root.getInteger("code");
        if (resultCode != null && resultCode != 200) {
            throw new FetchHttpException(
                    resultCode,
                    url,
                    root.getString("message"),
                    StringUtils.abbreviate(responseBody, 2000)
            );
        }

        JSONObject data = root.getJSONObject("data");
        if (data == null) {
            throw new IllegalStateException("web_fetch response does not contain data");
        }
        String content = StringUtils.trimToEmpty(data.getString("content"));
        if (content.isBlank()) {
            throw new IllegalStateException("web_fetch response content is empty");
        }
        Integer fetchedStatusCode = data.getInteger("statusCode");
        Integer wordCount = data.getInteger("wordCount");
        return new FetchedPage(
                StringUtils.defaultIfBlank(data.getString("finalUrl"), url),
                fetchedStatusCode == null ? 200 : fetchedStatusCode,
                StringUtils.defaultString(data.getString("statusText")),
                content,
                StringUtils.defaultString(data.getString("contentFormat")),
                StringUtils.defaultString(data.getString("contentSource")),
                wordCount == null ? 0 : wordCount,
                data.getJSONObject("metadata")
        );
    }

    private static String buildWebFetchEndpoint(String configuredUrl) {
        String base = StringUtils.removeEnd(StringUtils.trimToEmpty(configuredUrl), "/");
        if (base.isBlank()) {
            throw new IllegalStateException("autobots.autoagent.web_fetch_url is not configured");
        }
        if (base.endsWith("/v1/tool/web_fetch")) {
            return base;
        }
        return base + "/v1/tool/web_fetch";
    }

    private ExtractOutcome applyPromptToContent(String prompt, String markdownContent, AgentContext context) {
        String modelPrompt = """
                Web page content:
                ---
                %s
                ---

                %s

                Provide a concise response based only on the content above.
                - Prefer short quotes; do not dump the entire page
                - Use quotation marks for exact language from the source
                """.formatted(markdownContent, prompt);

        try {
            CuteConfig config = context.requireRuntimeDependencies().requireCuteConfig();
            String modelName = StringUtils.defaultIfBlank(config.getSummaryModelName(), config.getReactModelName());
            LLM llm = new LLM(modelName, "", context.getRuntimeDependencies());
            // Prefer stream aggregation: some OpenAI-compatible gateways return empty/truncated
            // non-stream JSON bodies that Spring AI cannot deserialize as ChatCompletion.
            String answer = llm.ask(
                    context,
                    Collections.singletonList(Message.userMessage(modelPrompt, null)),
                    Collections.emptyList(),
                    true,
                    false,
                    0.0,
                    ExecutionLedgerConstants.CALL_KIND_INTERNAL_TOOL_EXTRACT
            ).get(EXTRACT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return ExtractOutcome.success(StringUtils.defaultIfBlank(answer, "No response from model"));
        } catch (Exception e) {
            String root = rootCauseSummary(e);
            log.warn("{} WebFetch model extract failed, degrade to page text, root={}", requestId(context), root, e);
            String degraded = """
                    [WebFetch degraded: model extract failed]
                    error: %s
                    prompt: %s

                    page text:
                    %s
                    """.formatted(root, prompt, markdownContent);
            return ExtractOutcome.degraded(degraded, root);
        }
    }

    private static String rootCauseSummary(Throwable error) {
        Throwable cursor = error;
        while (cursor.getCause() != null && cursor.getCause() != cursor) {
            cursor = cursor.getCause();
        }
        String message = StringUtils.defaultIfBlank(cursor.getMessage(), cursor.getClass().getSimpleName());
        return cursor.getClass().getSimpleName() + ": " + message;
    }

    private record ExtractOutcome(String content, boolean degraded, String errorSummary) {
        private static ExtractOutcome raw(String content) {
            return new ExtractOutcome(content, false, null);
        }

        private static ExtractOutcome success(String content) {
            return new ExtractOutcome(content, false, null);
        }

        private static ExtractOutcome degraded(String content, String errorSummary) {
            return new ExtractOutcome(content, true, errorSummary);
        }
    }

    private static String truncateContent(String content) {
        if (content == null || content.length() <= MAX_MARKDOWN_LENGTH) {
            return content;
        }
        return content.substring(0, MAX_MARKDOWN_LENGTH) + "\n\n[Content truncated due to length...]";
    }

    private static void validateUrl(String url) {
        if (url.length() > MAX_URL_LENGTH) {
            throw new IllegalArgumentException("URL too long (max " + MAX_URL_LENGTH + ")");
        }
        URI uri;
        try {
            uri = URI.create(url);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid URL: " + url);
        }
        String scheme = StringUtils.defaultString(uri.getScheme()).toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException("Only http/https URLs are supported");
        }
        if (StringUtils.isNotBlank(uri.getUserInfo())) {
            throw new IllegalArgumentException("URL must not contain username/password");
        }
        String host = uri.getHost();
        if (StringUtils.isBlank(host)) {
            throw new IllegalArgumentException("URL hostname is required");
        }
        // 允许 localhost / 裸主机名用于内网与测试；公网域名仍应含点
        if (!"localhost".equalsIgnoreCase(host) && !host.contains(".")) {
            throw new IllegalArgumentException("URL hostname is not publicly resolvable style: " + host);
        }
    }

    private ToolResultPayload failure(String message, String url, String prompt) {
        return ToolResultPayload.failureFrom(message, failureDetails(url, prompt));
    }

    private Map<String, Object> failureDetails(String url, String prompt) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("type", "tool_error");
        detail.put("tool", "web_fetch");
        if (StringUtils.isNotBlank(url)) {
            detail.put("url", url);
        }
        if (StringUtils.isNotBlank(prompt)) {
            detail.put("prompt", prompt);
        }
        return detail;
    }


    private String valueAsString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private String requestId(AgentContext context) {
        return context == null ? "unknown" : StringUtils.defaultString(context.getRequestId(), "unknown");
    }

    private boolean isSmartExtractEnabled(AgentContext context) {
        if (context == null
                || context.getRuntimeDependencies() == null
                || context.getRuntimeDependencies().getOptionalWebFetchProperties() == null) {
            return WebFetchProperties.builder().build().isSmartExtract();
        }
        return context.getRuntimeDependencies().getOptionalWebFetchProperties().isSmartExtract();
    }

    private static final class FetchHttpException extends IllegalStateException {
        private final int statusCode;
        private final String url;
        private final String statusText;
        private final String responseBody;
        private final String errorCode;
        private final String stage;
        private final JSONObject details;

        private FetchHttpException(int statusCode,
                                   String url,
                                   String statusText,
                                   String responseBody) {
            super("HTTP " + statusCode + " for " + url + ": " + responseBody);
            this.statusCode = statusCode;
            this.url = url;
            this.statusText = statusText;
            this.responseBody = responseBody;
            JSONObject error = null;
            try {
                error = JSON.parseObject(responseBody);
            } catch (Exception ignored) {
                // 上游可能返回纯文本；保留原始 body，结构化字段仅在 JSON 时可用。
            }
            this.errorCode = error == null ? null : error.getString("errorCode");
            this.stage = error == null ? null : error.getString("stage");
            this.details = error == null ? null : error.getJSONObject("details");
        }
    }

    private record FetchFailureKind(String failureClass,
                                    boolean networkInfrastructure,
                                    boolean retryable,
                                    String hint) {
        private static FetchFailureKind proxy() {
            return new FetchFailureKind(
                    "network_proxy",
                    true,
                    false,
                    "代理或网络链路不可用。不要重试同一地址；请换信息源或基于已有证据输出最终答案。"
            );
        }

        private static FetchFailureKind networkTransport(String errorCode) {
            String hint = switch (errorCode) {
                case "DNS_FAILED" -> "域名解析失败。请换信息源或稍后再试。";
                case "PROXY_CONNECT_FAILED" -> "代理连接失败。请换信息源或基于已有证据收尾。";
                case "TLS_FAILED" -> "TLS 连接失败。请换信息源或稍后再试。";
                case "CONNECTION_FAILED" -> "目标站点连接失败。请换信息源或稍后再试。";
                case "DOWNLOAD_TIMEOUT" -> "抓取超时。请换信息源或稍后再试。";
                case "DOWNLOAD_FAILED" -> "网页下载失败。请换信息源或稍后再试。";
                default -> "网络连接失败。请换信息源或基于已有证据收尾。";
            };
            return new FetchFailureKind(
                    "network_transport",
                    true,
                    false,
                    hint
            );
        }

        private static FetchFailureKind timeout() {
            return new FetchFailureKind(
                    "network_timeout",
                    true,
                    true,
                    "抓取超时。最多再尝试一次，之后必须换信息源或收尾。"
            );
        }

        private static FetchFailureKind upstream() {
            return new FetchFailureKind(
                    "upstream_error",
                    false,
                    true,
                    "上游服务异常。可稍后重试或换信息源。"
            );
        }

        private static FetchFailureKind serviceError() {
            return new FetchFailureKind(
                    "service_error",
                    false,
                    true,
                    "抓取服务异常。可稍后重试或换信息源。"
            );
        }

        private static FetchFailureKind accessBlocked() {
            return new FetchFailureKind(
                    "access_blocked",
                    false,
                    false,
                    "目标站点拒绝访问或限流。不要重试同一地址；请改用浏览器工具、登录态或换公开信息源。"
            );
        }

        private static FetchFailureKind sourceMissing() {
            return new FetchFailureKind(
                    "source_missing",
                    false,
                    false,
                    "目标页面不存在。直接换信息源。"
            );
        }

        private static FetchFailureKind contentExtractionFailed() {
            return new FetchFailureKind(
                    "extraction_failed",
                    false,
                    false,
                    "页面已下载但没有可提取正文，可能是 JavaScript 动态渲染。不要重复 web_fetch 同一地址；"
                            + "请用 exec_command 在沙箱内打开浏览器抓取，或改用 browser/agent_browser 工具；仍失败则换信息源。"
            );
        }

        private static FetchFailureKind contentTypeUnsupported(String detectedType) {
            return new FetchFailureKind(
                    "content_type_unsupported",
                    false,
                    false,
                    documentBashHint(detectedType)
            );
        }

        private static FetchFailureKind documentFallback(String detectedType) {
            return new FetchFailureKind(
                    "document_provider_failed",
                    false,
                    false,
                    documentBashHint(detectedType)
            );
        }

        private static String documentBashHint(String detectedType) {
            String type = StringUtils.defaultString(detectedType)
                    .trim()
                    .toLowerCase(Locale.ROOT);
            return switch (type) {
                case "pdf" -> "PDF 抓取失败：建议用 exec_command 下载到 workspace，再用 code_execution 阅读。";
                case "doc" -> "DOC 抓取失败：建议用 exec_command 下载到 workspace，再用 code_execution 阅读。";
                case "docx" -> "DOCX 抓取失败：建议用 exec_command 下载到 workspace，再用 code_execution 阅读。";
                case "xls" -> "XLS 抓取失败：建议用 exec_command 下载到 workspace，再用 code_execution 阅读。";
                case "xlsx" -> "XLSX 抓取失败：建议用 exec_command 下载到 workspace，再用 code_execution 阅读。";
                case "ppt" -> "PPT 抓取失败：建议用 exec_command 下载到 workspace，再转换为 .pptx 后用现有文档解析工具阅读。";
                case "pptx" -> "PPTX 抓取失败：建议用 exec_command 下载到 workspace，再用现有文档解析工具阅读。";
                case "csv" -> "CSV 抓取失败：建议用 exec_command 下载到 workspace，再用 pandas/csv 读取。";
                case "xml_rss" -> "该地址返回 XML/RSS：请用 exec_command 运行脚本（如 xmllint 或 Python）解析，不要重复 web_fetch。";
                case "image" -> "该地址返回图片，web_fetch 不解析图片：请用 exec_command 下载到 workspace，再用图片查看/识别工具处理。";
                default -> "该地址不是 HTML/文本：建议用 exec_command 下载到 workspace 后阅读。";
            };
        }

        private static FetchFailureKind responseTooLarge() {
            return new FetchFailureKind(
                    "response_too_large",
                    false,
                    false,
                    "目标页面超过抓取大小限制。不要重复抓同一地址，请换更聚焦的信息源。"
            );
        }

        private static FetchFailureKind other() {
            return new FetchFailureKind(
                    "http_error",
                    false,
                    false,
                    "抓取失败。不要重复相同请求，请换信息源或收尾。"
            );
        }
    }

    private record FetchedPage(
            String finalUrl,
            int statusCode,
            String statusText,
            String content,
            String contentFormat,
            String contentSource,
            int wordCount,
            JSONObject metadata
    ) {
    }

    private record PageLoadResult(FetchedPage page, boolean fromCache) {
    }
}
