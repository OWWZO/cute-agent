package org.wwz.ai.trigger.http.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.auth.IAuthApplicationService;
import org.wwz.ai.application.auth.JwtTokenService;
import org.wwz.ai.types.agent.user.UserRequestContext;
import org.wwz.ai.types.enums.ResponseCode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Standalone access-token filter. The application bootstrap may register it
 * after the legacy placeholder filter is removed.
 */
public final class AuthenticationFilter extends OncePerRequestFilter {

    public static final String AUTHENTICATION_ATTRIBUTE = AuthenticationFilter.class.getName() + ".principal";

    private final IAuthApplicationService authApplicationService;
    private final ObjectMapper objectMapper;

    public AuthenticationFilter(IAuthApplicationService authApplicationService, ObjectMapper objectMapper) {
        this.authApplicationService = authApplicationService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return "/api/auth/register".equals(path)
                || "/api/auth/login".equals(path)
                || "/api/auth/refresh".equals(path)
                || "/api/auth/logout".equals(path)
                || "/web/health".equals(path)
                || path.startsWith("/actuator/health")
                || "/api/agent/featured-conversations".equals(path)
                || "/api/agent/featured-conversations/".equals(path)
                || path.startsWith("/api/agent/featured-conversations/")
                // Relay handshakes authenticate with the pairing token in the WebSocket interceptor.
                || "/api/agent/browser/relay".equals(path)
                || "/api/agent/browser/relay/".equals(path)
                // bsk 网关的各端点都自带凭证校验，不能走用户登录态：
                // - 扩展侧握手：token 在子协议头 / ?token= 里（BskAuthSubProtocolInterceptor）
                // - 设备授权：凭证在 Authorization 头里（BskAuthorizeController）
                // - CLI 侧：X-Adapter-Secret + user_id（BskCliAuthInterceptor）
                // 端点路径可配置（cute.browser-bsk.path / cute.opencli.bsk-cli-path），
                // 所以按前缀放行，否则改路径后连接会在到达握手拦截器前被 401。
                || path.startsWith("/api/agent/browser/bsk-")
                // 工作区签名预览入口：过滤器放行，控制器内要求 preview 票据
                // 或登录态二选一，无票无登录 401（旧 sessionId 公开 URL 已下线）。
                || (path.startsWith("/api/agent/workspace/") && path.endsWith("/content"))
                // 搜索结果的站点图标由 <img> 直接加载，无法携带 Authorization；
                // 仅按域名拉取公开图标，出站经 OutboundUrlGuard 校验。
                || "/api/agent/favicon".equals(path)
                || path.startsWith("/internal/")
                // 外部 WebHook 由来源适配器各自验签（GitHub / 通用 HMAC），不使用用户登录态。
                || path.startsWith("/external/webhooks/")
                // 热点公开站、RSS、MCP、图片、ingest 均由控制器自行校验或匿名可读；
                // 只有 /api/hotspot/admin/** 继续走登录态与 ADMIN 角色校验。
                || ((path.startsWith("/api/hotspot/") || path.startsWith("/api/feed/"))
                        && !isHotspotAdminPath(path));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        JwtTokenService.AuthenticatedAccount principal = authApplicationService.verifyAccessToken(
                resolveBearerToken(request));
        if (principal == null) {
            writeUnauthorized(response);
            return;
        }
        if (isAdminPath(path) && !"ADMIN".equalsIgnoreCase(principal.role())) {
            writeForbidden(response);
            return;
        }

        String previousUserId = UserRequestContext.currentUserId();
        request.setAttribute(AUTHENTICATION_ATTRIBUTE, principal);
        UserRequestContext.bind(principal.userId());
        try {
            filterChain.doFilter(request, response);
        } finally {
            if (previousUserId == null) {
                UserRequestContext.clear();
            } else {
                UserRequestContext.bind(previousUserId);
            }
        }
    }

    private String resolveBearerToken(HttpServletRequest request) {
        String authorization = request.getHeader("Authorization");
        if (authorization == null || authorization.length() < 7
                || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String token = authorization.substring(7).trim();
        return token.isEmpty() ? null : token;
    }

    private boolean isAdminPath(String path) {
        return path.startsWith("/api/v1/admin/") || isHotspotAdminPath(path);
    }

    private boolean isHotspotAdminPath(String path) {
        return "/api/hotspot/admin".equals(path) || path.startsWith("/api/hotspot/admin/")
                || "/api/feed/admin".equals(path) || path.startsWith("/api/feed/admin/");
    }

    private void writeUnauthorized(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader("WWW-Authenticate", "Bearer");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), Response.builder()
                .code(ResponseCode.LOGIN_FAILED.getCode())
                .info("Authentication is required")
                .build());
    }

    private void writeForbidden(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), Response.builder()
                .code(ResponseCode.UN_ERROR.getCode())
                .info("当前账号无权访问该接口")
                .build());
    }
}
