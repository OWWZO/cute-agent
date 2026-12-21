package org.wwz.ai.trigger.http.events;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;
import org.wwz.ai.trigger.config.EventGatewayProperties;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 事件入口的请求体大小闸门。
 *
 * <p>内部 ingest 与外部 WebHook 都用 {@code @RequestBody String} 接收原始 body，
 * 验签前整个 body 已经进了内存。这里在 Controller 之前按 Content-Length 拒绝，
 * 并把上限同时暴露给读取方，避免「先读完再拒绝」。</p>
 */
public final class WebhookBodySizeFilter extends OncePerRequestFilter {

    private static final String INTERNAL_PATH = "/internal/events/";
    private static final String WEBHOOK_PATH = "/external/webhooks/";

    private final EventGatewayProperties properties;

    public WebhookBodySizeFilter(EventGatewayProperties properties) {
        this.properties = properties;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !path.startsWith(INTERNAL_PATH) && !path.startsWith(WEBHOOK_PATH);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        int maxBytes = properties == null ? 0 : properties.getMaxBodyBytes();
        if (maxBytes <= 0) {
            chain.doFilter(request, response);
            return;
        }
        long declared = request.getContentLengthLong();
        if (declared > maxBytes) {
            reject(response, maxBytes);
            return;
        }
        if (declared >= 0) {
            chain.doFilter(request, response);
            return;
        }
        // 没有 Content-Length（chunked）时用包装器计数，超限立即中断读取。
        chain.doFilter(new BoundedRequestWrapper(request, maxBytes), response);
    }

    private void reject(HttpServletResponse response, int maxBytes) throws IOException {
        response.setStatus(HttpStatus.PAYLOAD_TOO_LARGE.value());
        response.setContentType("application/json;charset=UTF-8");
        response.getOutputStream().write((
                "{\"code\":\"413\",\"message\":\"request body exceeds " + maxBytes
                        + " bytes\",\"success\":false}").getBytes(StandardCharsets.UTF_8));
    }
}
