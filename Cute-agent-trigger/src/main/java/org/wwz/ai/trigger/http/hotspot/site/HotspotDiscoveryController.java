package org.wwz.ai.trigger.http.hotspot.site;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.application.hotspot.publication.HotspotPublicException;
import org.wwz.ai.application.hotspot.site.HotspotDiscoveryService;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder.CacheSpec;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 发现文件与静态入口：sitemap、llms.txt、robots.txt、OpenAPI 与 manifest。
 */
@RestController
@RequestMapping({"/api/hotspot", "/api/feed"})
public class HotspotDiscoveryController {

    private static final String ALLOW = "GET, HEAD, OPTIONS";
    private static final String TEXT = "text/plain; charset=utf-8";
    private static final String XML = "application/xml; charset=utf-8";

    private final HotspotDiscoveryService discoveryService;
    private final HotspotPublicResponder responder;
    private final ObjectMapper objectMapper;

    public HotspotDiscoveryController(HotspotDiscoveryService discoveryService,
                                      HotspotPublicResponder responder,
                                      ObjectMapper objectMapper) {
        this.discoveryService = discoveryService;
        this.responder = responder;
        this.objectMapper = objectMapper;
    }

    @RequestMapping(value = "/sitemap.xml", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> sitemapIndex(HttpServletRequest request) {
        return sitemap(request, "sitemap.xml");
    }

    @RequestMapping(value = "/sitemaps/{file}", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> sitemapFile(@PathVariable String file,
                                              HttpServletRequest request) {
        return sitemap(request, file);
    }

    @RequestMapping(value = "/llms.txt", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> llms(HttpServletRequest request) {
        return responder.text(request,
                CacheSpec.cached("discovery:llms", "all", 300, 300, 0, true),
                TEXT, "llms", discoveryService::llmsTxt, false, true);
    }

    @RequestMapping(value = "/robots.txt", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> robots(HttpServletRequest request) {
        return responder.text(request,
                CacheSpec.cached("discovery:robots", "all", 3600, 3600, 0, false),
                TEXT, "robots", discoveryService::robotsTxt, false, true);
    }

    @RequestMapping(value = "/openapi-v1.json",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> openapi(HttpServletRequest request) {
        return responder.json(request,
                CacheSpec.cached("discovery:openapi", "all", 300, 300, 0, true),
                "openapi", discoveryService::openApi, true);
    }

    @RequestMapping(value = "/manifest.webmanifest",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> manifest(HttpServletRequest request) throws Exception {
        byte[] body = objectMapper.writeValueAsBytes(discoveryService.manifest());
        String etag = HotspotPublicResponder.weakEtag("manifest", body);
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/manifest+json"))
                .header(HttpHeaders.CACHE_CONTROL,
                        "public, max-age=2592000, stale-while-revalidate=604800")
                .header(HttpHeaders.ETAG, etag)
                .header(HttpHeaders.VARY, "Accept-Encoding");
        if (HotspotPublicResponder.etagMatches(
                request.getHeader(HttpHeaders.IF_NONE_MATCH), etag)) {
            return builder.build();
        }
        if ("HEAD".equalsIgnoreCase(request.getMethod())) {
            builder.header(HttpHeaders.CONTENT_LENGTH, String.valueOf(body.length));
            return builder.build();
        }
        return builder.body(body);
    }

    @RequestMapping(value = {"/sitemap.xml", "/sitemaps/**", "/llms.txt", "/robots.txt",
            "/openapi-v1.json", "/manifest.webmanifest"},
            method = {RequestMethod.POST, RequestMethod.PUT, RequestMethod.PATCH,
                    RequestMethod.DELETE})
    public ResponseEntity<byte[]> methodNotAllowed(HttpServletRequest request) {
        return responder.methodNotAllowed(request, ALLOW);
    }

    @RequestMapping(value = {"/sitemap.xml", "/sitemaps/**", "/llms.txt", "/robots.txt",
            "/openapi-v1.json", "/manifest.webmanifest"}, method = RequestMethod.OPTIONS)
    public ResponseEntity<Void> options() {
        return responder.options(ALLOW, false, null);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<byte[]> onSitemapFailure(HttpServletRequest request) {
        return ResponseEntity.status(503)
                .header(HttpHeaders.RETRY_AFTER, "300")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .body("Sitemap temporarily unavailable".getBytes(StandardCharsets.UTF_8));
    }

    @ExceptionHandler(HotspotPublicException.class)
    public ResponseEntity<byte[]> onNotFound(HotspotPublicException exception,
                                             HttpServletRequest request) {
        return ResponseEntity.status(404)
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .body("Not found".getBytes(StandardCharsets.UTF_8));
    }

    private ResponseEntity<byte[]> sitemap(HttpServletRequest request, String file) {
        return responder.text(request,
                CacheSpec.cached("discovery:sitemap:" + file, "all", 300, 0, 300, true),
                XML, "sitemap", () -> {
                    Map<String, String> files = discoveryService.sitemaps();
                    String xml = files.get(file);
                    if (xml == null) {
                        throw new HotspotPublicException(
                                HotspotPublicException.Code.NOT_FOUND,
                                "sitemap file not found: " + file);
                    }
                    return xml;
                }, false, true);
    }
}
