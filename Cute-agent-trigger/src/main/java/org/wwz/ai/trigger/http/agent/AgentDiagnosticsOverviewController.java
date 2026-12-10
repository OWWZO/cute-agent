package org.wwz.ai.trigger.http.agent;

import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.agent.conversation.SessionProjectionService;
import org.wwz.ai.application.auth.JwtTokenService;
import org.wwz.ai.trigger.http.auth.AuthenticationFilter;
import org.wwz.ai.trigger.http.cute.support.AgentSessionStreamHub;
import org.wwz.ai.types.enums.ResponseCode;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 实时链路连接预算诊断：只返回计数，不返回任何正文。
 *
 * <p>浏览器同源 HTTP/1.1 连接上限是 6 条，排查“请求排队 10 秒”时
 * 必须先能直接看到服务端还有多少条长连接，而不是靠猜。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/agent/diagnostics")
public class AgentDiagnosticsOverviewController {

    @Resource
    private AgentSessionStreamHub agentSessionStreamHub;

    @Resource
    private SessionProjectionService sessionProjectionService;

    @Resource
    private Environment environment;

    @GetMapping("/overview")
    public Response<Map<String, Object>> overview(HttpServletRequest request) {
        if (!isDiagnosticsAllowed(request)) {
            return Response.<Map<String, Object>>builder()
                    .code(ResponseCode.FORBIDDEN.getCode())
                    .info("仅管理员或开发环境可查看连接诊断")
                    .build();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("controlStreamConnections", agentSessionStreamHub.connectionCount());
        data.put("liveProjectionSessions", sessionProjectionService.liveSessionCount());
        return Response.<Map<String, Object>>builder()
                .code(ResponseCode.SUCCESS.getCode())
                .info(ResponseCode.SUCCESS.getInfo())
                .data(data)
                .build();
    }

    private boolean isDiagnosticsAllowed(HttpServletRequest request) {
        if (environment.matchesProfiles("dev", "local", "test")) {
            return true;
        }
        Object principal = request.getAttribute(AuthenticationFilter.AUTHENTICATION_ATTRIBUTE);
        return principal instanceof JwtTokenService.AuthenticatedAccount account
                && "ADMIN".equalsIgnoreCase(account.role());
    }
}
