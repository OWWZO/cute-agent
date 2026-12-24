package org.wwz.ai.trigger.http.hotspot.admin;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.auth.JwtTokenService;
import org.wwz.ai.trigger.http.auth.AuthenticationFilter;
import org.wwz.ai.trigger.http.hotspot.support.HotspotAdminResponse;

import java.util.UUID;

final class HotspotAdminSupport {

    private HotspotAdminSupport() {
    }

    static String actor(HttpServletRequest request) {
        Object principal = request.getAttribute(AuthenticationFilter.AUTHENTICATION_ATTRIBUTE);
        if (principal instanceof JwtTokenService.AuthenticatedAccount account) {
            return account.userId();
        }
        return "system";
    }

    static String requestId(HttpServletRequest request) {
        String header = request.getHeader("X-Request-Id");
        if (header != null && !header.isBlank() && header.length() <= 128) {
            return header.trim();
        }
        return "admin-" + UUID.randomUUID().toString().substring(0, 12);
    }

    static <T> ResponseEntity<Response<T>> ok(T data) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(HotspotAdminResponse.ok(data));
    }
}
