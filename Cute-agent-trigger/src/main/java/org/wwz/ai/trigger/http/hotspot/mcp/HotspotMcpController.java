package org.wwz.ai.trigger.http.hotspot.mcp;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.trigger.http.hotspot.mcp.HotspotMcpProtocolService.McpResponse;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * MCP Streamable HTTP：无状态、匿名只读、无推送；所有响应 no-store。
 */
@RestController
@RequestMapping({"/api/hotspot/mcp", "/api/feed/mcp"})
public class HotspotMcpController {

    public static final int MAX_BODY_BYTES = 256 * 1024;
    private static final String ALLOW = "POST, OPTIONS";
    private static final String CORS_METHODS = "POST, GET, DELETE, OPTIONS";
    private static final String CORS_HEADERS =
            "Content-Type, Authorization, Accept, MCP-Protocol-Version, MCP-Method, MCP-Name";

    private final HotspotMcpProtocolService protocolService;
    private final HotspotProperties properties;

    public HotspotMcpController(HotspotMcpProtocolService protocolService,
                                HotspotProperties properties) {
        this.protocolService = protocolService;
        this.properties = properties;
    }

    @RequestMapping(method = RequestMethod.POST)
    public ResponseEntity<byte[]> post(HttpServletRequest request) throws IOException {
        if (!hostAllowed(request)) {
            return error(421, "misdirected_request");
        }
        if (!originAllowed(request)) {
            return error(403, "origin_not_allowed");
        }
        String contentType = request.getContentType();
        if (contentType == null || !contentType.toLowerCase(Locale.ROOT)
                .startsWith("application/json")) {
            return error(415, "unsupported_media_type");
        }
        long contentLength = request.getContentLengthLong();
        if (contentLength > MAX_BODY_BYTES) {
            return tooLarge();
        }
        byte[] body = readBody(request, MAX_BODY_BYTES);
        if (body == null) {
            return tooLarge();
        }
        McpResponse response = protocolService.handle(
                new String(body, StandardCharsets.UTF_8),
                request.getHeader("MCP-Protocol-Version"),
                request.getHeader("MCP-Method"),
                request.getHeader("MCP-Name"));
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.status())
                .contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("MCP-Protocol-Version", response.protocolVersion());
        if (request.getHeader(HttpHeaders.ORIGIN) != null) {
            builder.header(HttpHeaders.VARY, "Origin");
        }
        return builder.body(response.json().getBytes(StandardCharsets.UTF_8));
    }

    @RequestMapping(method = RequestMethod.OPTIONS)
    public ResponseEntity<byte[]> options(HttpServletRequest request) {
        if (!hostAllowed(request)) {
            return error(421, "misdirected_request");
        }
        if (!originAllowed(request)) {
            return error(403, "origin_not_allowed");
        }
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(204)
                .header(HttpHeaders.CACHE_CONTROL, "no-store");
        String origin = request.getHeader(HttpHeaders.ORIGIN);
        if (origin != null && !origin.isBlank()) {
            builder.header(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin)
                    .header(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, CORS_METHODS)
                    .header(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, CORS_HEADERS)
                    .header(HttpHeaders.ACCESS_CONTROL_MAX_AGE, "600")
                    .header(HttpHeaders.VARY, "Origin");
        }
        return builder.build();
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.DELETE, RequestMethod.PUT,
            RequestMethod.PATCH})
    public ResponseEntity<byte[]> methodNotAllowed(HttpServletRequest request) {
        if (!hostAllowed(request)) {
            return error(421, "misdirected_request");
        }
        if (!originAllowed(request)) {
            return error(403, "origin_not_allowed");
        }
        return ResponseEntity.status(405)
                .header(HttpHeaders.ALLOW, ALLOW)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":\"method_not_allowed\"}".getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] readBody(HttpServletRequest request, int limit) throws IOException {
        try (InputStream input = request.getInputStream()) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > limit) {
                    return null;
                }
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }

    private boolean hostAllowed(HttpServletRequest request) {
        List<String> hosts = Collections.list(request.getHeaders(HttpHeaders.HOST));
        if (hosts.size() > 1) {
            return false;
        }
        List<String> forwarded = Collections.list(request.getHeaders("X-Forwarded-Host"));
        if (forwarded.size() > 1) {
            return false;
        }
        List<String> nonBlankForwarded = new ArrayList<>();
        for (String value : forwarded) {
            if (value != null && !value.isBlank()) {
                nonBlankForwarded.add(value.trim());
            }
        }
        String authority;
        if (!nonBlankForwarded.isEmpty()) {
            if (nonBlankForwarded.size() > 1 || nonBlankForwarded.get(0).contains(",")) {
                return false;
            }
            authority = nonBlankForwarded.get(0);
        } else {
            if (hosts.isEmpty() || hosts.get(0) == null || hosts.get(0).isBlank()) {
                return false;
            }
            authority = hosts.get(0).trim();
        }
        String host = hostOfAuthority(authority);
        return host != null && allowedHosts().contains(host);
    }

    private boolean originAllowed(HttpServletRequest request) {
        List<String> origins = Collections.list(request.getHeaders(HttpHeaders.ORIGIN));
        if (origins.isEmpty()) {
            return true;
        }
        if (origins.size() > 1 || origins.get(0) == null || origins.get(0).isBlank()) {
            return origins.size() == 1 && (origins.get(0) == null || origins.get(0).isBlank());
        }
        try {
            URI uri = URI.create(origins.get(0).trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) {
                return false;
            }
            scheme = scheme.toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return false;
            }
            if ((uri.getRawPath() != null && !uri.getRawPath().isEmpty())
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.getRawUserInfo() != null) {
                return false;
            }
            host = host.toLowerCase(Locale.ROOT);
            if ("localhost".equals(host) || "127.0.0.1".equals(host)) {
                return true;
            }
            URI site = URI.create(properties.getSiteUrl());
            return site.getScheme() != null && site.getHost() != null
                    && scheme.equalsIgnoreCase(site.getScheme())
                    && host.equalsIgnoreCase(site.getHost());
        } catch (RuntimeException e) {
            return false;
        }
    }

    private Set<String> allowedHosts() {
        Set<String> hosts = new LinkedHashSet<>();
        hosts.add("localhost");
        hosts.add("127.0.0.1");
        hosts.add("::1");
        try {
            String siteHost = URI.create(properties.getSiteUrl()).getHost();
            if (siteHost != null && !siteHost.isBlank()) {
                hosts.add(siteHost.toLowerCase(Locale.ROOT));
            }
        } catch (RuntimeException ignored) {
            // invalid site-url is checked elsewhere
        }
        if (properties.getMcpAllowedHosts() != null) {
            for (String host : properties.getMcpAllowedHosts()) {
                if (host == null || host.isBlank()) {
                    continue;
                }
                String normalized = host.trim().toLowerCase(Locale.ROOT);
                if (normalized.startsWith("[") && normalized.endsWith("]")) {
                    normalized = normalized.substring(1, normalized.length() - 1);
                }
                hosts.add(normalized);
            }
        }
        return hosts;
    }

    private static String hostOfAuthority(String authority) {
        if (authority == null || authority.isBlank() || authority.length() > 255) {
            return null;
        }
        if (authority.contains("/") || authority.contains("@") || authority.contains("?")
                || authority.contains("#") || authority.contains(",")
                || authority.chars().anyMatch(Character::isWhitespace)) {
            return null;
        }
        String host;
        String port = null;
        if (authority.startsWith("[")) {
            int close = authority.indexOf(']');
            if (close < 0) {
                return null;
            }
            host = authority.substring(1, close);
            if (!host.matches("[0-9a-fA-F:]+")) {
                return null;
            }
            if (close + 1 < authority.length()) {
                if (authority.charAt(close + 1) != ':') {
                    return null;
                }
                port = authority.substring(close + 2);
            }
        } else {
            int colon = authority.indexOf(':');
            if (colon >= 0) {
                if (authority.indexOf(':', colon + 1) >= 0) {
                    return null;
                }
                host = authority.substring(0, colon);
                port = authority.substring(colon + 1);
            } else {
                host = authority;
            }
            if (!host.matches("[A-Za-z0-9.-]+")) {
                return null;
            }
        }
        if (port != null) {
            if (!port.matches("\\d{1,5}")) {
                return null;
            }
            int parsed = Integer.parseInt(port);
            if (parsed < 1 || parsed > 65535) {
                return null;
            }
        }
        return host.toLowerCase(Locale.ROOT);
    }

    private static ResponseEntity<byte[]> error(int status, String code) {
        return ResponseEntity.status(status)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.APPLICATION_JSON)
                .body(("{\"error\":\"" + code + "\"}").getBytes(StandardCharsets.UTF_8));
    }

    private static ResponseEntity<byte[]> tooLarge() {
        String body = "{\"jsonrpc\":\"2.0\",\"error\":{\"code\":-32000,"
                + "\"message\":\"MCP request body is too large.\"},\"id\":null}";
        return ResponseEntity.status(413)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body.getBytes(StandardCharsets.UTF_8));
    }
}
