package org.wwz.ai.trigger.http.hotspot.media;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.domain.hotspot.publication.HotspotImageProxyPort;
import org.wwz.ai.domain.hotspot.publication.HotspotImageProxyPort.ProxyRequest;
import org.wwz.ai.domain.hotspot.publication.HotspotImageProxyPort.ProxyResponse;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

/**
 * 签名图片代理：先验签、再撤回、再缓存/回源，任何失败都不绕过签名。
 */
@RestController
@RequestMapping({"/api/hotspot", "/api/feed"})
public class HotspotImageProxyController {

    private static final String ALLOW = "GET, HEAD, OPTIONS";
    private static final String CSP =
            "default-src 'none'; style-src 'unsafe-inline'; sandbox";

    private final HotspotImageProxyPort proxyPort;
    private final HotspotPublicResponder responder;

    public HotspotImageProxyController(HotspotImageProxyPort proxyPort,
                                       HotspotPublicResponder responder) {
        this.proxyPort = proxyPort;
        this.responder = responder;
    }

    @RequestMapping(value = "/img-proxy", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> proxy(HttpServletRequest request) {
        if (hasDuplicate(request, "u") || hasDuplicate(request, "mode")
                || hasDuplicate(request, "exp") || hasDuplicate(request, "sig")) {
            return plain(400, "invalid", "no-store", "invalid query\n");
        }
        ProxyRequest proxyRequest = new ProxyRequest(
                request.getParameter("u"),
                request.getParameter("mode"),
                request.getParameter("exp"),
                request.getParameter("sig"),
                request.getHeader(HttpHeaders.RANGE),
                "HEAD".equalsIgnoreCase(request.getMethod()),
                Instant.now());
        ProxyResponse response = proxyPort.proxy(proxyRequest);
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.status())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", CSP);
        if (response.sigHeader() != null) {
            builder.header("X-Img-Proxy-Sig", response.sigHeader());
        }
        if (response.contentType() != null) {
            builder.contentType(MediaType.parseMediaType(response.contentType()));
        }
        applyCacheHeaders(builder, response.cacheControl());
        if (response.etag() != null) {
            builder.header(HttpHeaders.ETAG, response.etag());
        }
        if (response.contentRange() != null) {
            builder.header(HttpHeaders.CONTENT_RANGE, response.contentRange());
        }
        if (response.acceptRanges() != null) {
            builder.header(HttpHeaders.ACCEPT_RANGES, response.acceptRanges());
        }
        if (response.etag() != null
                && HotspotPublicResponder.etagMatches(
                request.getHeader(HttpHeaders.IF_NONE_MATCH), response.etag())
                && response.status() == 200) {
            return builder.build();
        }
        byte[] body = response.body();
        if (response.errorText() != null) {
            body = response.errorText().getBytes(StandardCharsets.UTF_8);
        }
        if (proxyRequest.head()) {
            if (body != null) {
                builder.header(HttpHeaders.CONTENT_LENGTH, String.valueOf(body.length));
            }
            return builder.build();
        }
        if (body == null) {
            return builder.build();
        }
        builder.header(HttpHeaders.CONTENT_LENGTH, String.valueOf(body.length));
        return builder.body(body);
    }

    @RequestMapping(value = "/img-proxy",
            method = {RequestMethod.POST, RequestMethod.PUT, RequestMethod.PATCH,
                    RequestMethod.DELETE})
    public ResponseEntity<byte[]> methodNotAllowed(HttpServletRequest request) {
        return responder.methodNotAllowed(request, ALLOW);
    }

    @RequestMapping(value = "/img-proxy", method = RequestMethod.OPTIONS)
    public ResponseEntity<Void> options() {
        return responder.options(ALLOW, false, "no-store");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<byte[]> onFailure() {
        return ResponseEntity.status(503)
                .header(HttpHeaders.RETRY_AFTER, "60")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Img-Proxy-Sig", "valid")
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .body("Image proxy is busy; try again later".getBytes(StandardCharsets.UTF_8));
    }

    private static void applyCacheHeaders(ResponseEntity.BodyBuilder builder,
                                          String cacheControl) {
        if (cacheControl == null || cacheControl.isBlank()) {
            return;
        }
        String[] parts = cacheControl.split(";\\s*");
        builder.header(HttpHeaders.CACHE_CONTROL, parts[0].trim());
        for (int i = 1; i < parts.length; i++) {
            String part = parts[i].trim();
            int colon = part.indexOf(':');
            if (colon > 0) {
                builder.header(part.substring(0, colon).trim(), part.substring(colon + 1).trim());
            }
        }
    }

    private static boolean hasDuplicate(HttpServletRequest request, String name) {
        String[] values = request.getParameterValues(name);
        return values != null && values.length > 1;
    }

    private static ResponseEntity<byte[]> plain(int status, String sig, String cacheControl,
                                                String text) {
        return ResponseEntity.status(status)
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .header(HttpHeaders.CACHE_CONTROL, cacheControl)
                .header("X-Img-Proxy-Sig", sig)
                .body(text.getBytes(StandardCharsets.UTF_8));
    }
}
