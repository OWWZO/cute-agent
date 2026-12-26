package org.wwz.ai.hotspot;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.wwz.ai.application.auth.IAuthApplicationService;
import org.wwz.ai.application.auth.JwtTokenService;
import org.wwz.ai.application.hotspot.content.HotspotArticleUpsertService;
import org.wwz.ai.application.hotspot.feedback.HotspotFeedbackService;
import org.wwz.ai.application.hotspot.ingest.HotspotIngestService;
import org.wwz.ai.domain.hotspot.feedback.port.HotspotFeedbackRepository;
import org.wwz.ai.domain.hotspot.operations.HotspotIngestRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotMediaRepository;
import org.wwz.ai.domain.hotspot.source.port.HotspotSourceRepository;
import org.wwz.ai.infrastructure.hotspot.content.HtmlSanitizer;
import org.wwz.ai.infrastructure.hotspot.media.ImageProxyService;
import org.wwz.ai.infrastructure.hotspot.source.OutboundUrlGuard;
import org.wwz.ai.trigger.http.auth.AuthenticationFilter;
import org.wwz.ai.trigger.http.hotspot.ingest.HotspotIngestController;
import org.wwz.ai.trigger.http.hotspot.mcp.HotspotMcpController;
import org.wwz.ai.trigger.http.hotspot.mcp.HotspotMcpProtocolService;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T156：SSRF、XSS、图片与签名、ingest 令牌、MCP Host/Origin、后台鉴权和上传限制。
 */
public class SecurityHardeningTest {

    @Test
    public void outboundGuardBlocksPrivateNetworksAndDisallowedSchemes() {
        OutboundUrlGuard guard = new OutboundUrlGuard();
        for (String blocked : List.of(
                "http://127.0.0.1/secret",
                "http://10.0.0.1/secret",
                "http://192.168.1.20/secret",
                "http://169.254.169.254/latest/meta-data/",
                "http://[::1]/secret",
                "file:///etc/passwd")) {
            try {
                guard.resolve(blocked, Set.of());
                Assert.fail("should reject " + blocked);
            } catch (IllegalArgumentException expected) {
                // expected
            }
        }
        OutboundUrlGuard.Validated publicTarget = guard.resolve("http://93.184.216.34/feed.xml", Set.of());
        Assert.assertEquals("93.184.216.34", publicTarget.host());
        OutboundUrlGuard.Validated allowlisted = guard.resolve(
                "http://127.0.0.1:8080/feed.xml", Set.of("127.0.0.1"));
        Assert.assertEquals("127.0.0.1", allowlisted.host());
    }

    @Test
    public void htmlSanitizerRemovesScriptsEventHandlersAndJavascriptLinks() {
        String dirty = "<p onclick=\"alert(1)\">正文<script>alert(1)</script></p>"
                + "<img src=\"https://cdn.test/a.png\" onerror=\"alert(2)\">"
                + "<a href=\"javascript:alert(3)\">坏链接</a>"
                + "<a href=\"https://ok.test/doc\">好链接</a>"
                + "<iframe src=\"https://evil.test\"></iframe>";
        String clean = HtmlSanitizer.sanitize(dirty, "https://example.test/");
        Assert.assertTrue(clean.contains("正文"));
        Assert.assertTrue(clean.contains("https://ok.test/doc"));
        Assert.assertFalse(clean.toLowerCase().contains("<script"));
        Assert.assertFalse(clean.toLowerCase().contains("onclick"));
        Assert.assertFalse(clean.toLowerCase().contains("onerror"));
        Assert.assertFalse(clean.toLowerCase().contains("javascript:"));
        Assert.assertFalse(clean.toLowerCase().contains("<iframe"));
        Assert.assertEquals("正文", HtmlSanitizer.text("<p>正文</p>"));
    }

    @Test
    public void signedImageProxyRejectsTamperedExpiredAndEmptySignatures() {
        HotspotProperties properties = new HotspotProperties();
        properties.getMedia().setSignSecret("security-sign-secret");
        properties.getMedia().setCacheDir("target/security-image-cache");
        HotspotMediaRepository repository = (hash, at) -> false;
        ImageProxyService service = new ImageProxyService(properties, repository,
                url -> new ImageProxyService.FetchedMedia(new byte[0], "image/png"));
        String url = "https://img.test/a.png";
        long now = Instant.now().getEpochSecond();
        String exp = String.valueOf(now + 3600);
        String signature = ImageProxyService.sign("security-sign-secret", url, "thumb", exp)
                .substring(0, 16);

        ImageProxyService.Verification ok = service.verify(url, "thumb", exp, signature, now);
        Assert.assertTrue(ok.ok());
        Assert.assertEquals("valid", ok.sigHeader());

        ImageProxyService.Verification tampered = service.verify(url, "thumb", exp,
                "0000000000000000", now);
        Assert.assertFalse(tampered.ok());
        Assert.assertEquals(403, tampered.status());

        ImageProxyService.Verification expired = service.verify(url, "thumb",
                String.valueOf(now - 10), signature, now);
        Assert.assertFalse(expired.ok());
        Assert.assertEquals("expired", expired.sigHeader());

        ImageProxyService.Verification missing = service.verify(url, "thumb", exp, "", now);
        Assert.assertFalse(missing.ok());
        Assert.assertEquals(400, missing.status());

        ImageProxyService.Verification badMode = service.verify(url, "huge", exp, signature, now);
        Assert.assertFalse(badMode.ok());
        Assert.assertEquals(403, badMode.status());
    }

    @Test
    public void feedbackScreenshotRequiresKnownMagicBytesFullDecodeAndSizeLimit() {
        HotspotFeedbackRepository repository = Mockito.mock(HotspotFeedbackRepository.class);
        HotspotProperties properties = new HotspotProperties();
        properties.setFeedbackHashSecret("feedback-security-secret");
        HotspotFeedbackService service = new HotspotFeedbackService(repository, properties, null);

        HotspotFeedbackService.SubmitResult notImage = service.submit(input(
                "not an image".getBytes(StandardCharsets.UTF_8)));
        Assert.assertTrue(notImage.isRejected());
        Assert.assertEquals(400, notImage.rejection().status());
        Assert.assertTrue(notImage.rejection().message().contains("PNG"));

        byte[] fakePng = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};
        HotspotFeedbackService.SubmitResult corrupt = service.submit(input(fakePng));
        Assert.assertTrue(corrupt.isRejected());
        Assert.assertEquals(400, corrupt.rejection().status());
        Assert.assertTrue(corrupt.rejection().message().contains("无法识别"));

        byte[] oversized = new byte[8 * 1024 * 1024 + 1];
        HotspotFeedbackService.SubmitResult tooLarge = service.submit(input(oversized));
        Assert.assertTrue(tooLarge.isRejected());
        Assert.assertEquals(400, tooLarge.rejection().status());
        Assert.assertTrue(tooLarge.rejection().message().contains("8MB"));

        Mockito.verify(repository, Mockito.never()).ensureState(Mockito.anyString(), Mockito.any());
        Mockito.verify(repository, Mockito.never()).insert(Mockito.any());
    }

    @Test
    public void ingestRejectsMissingTokenAndOversizedPayload() {
        HotspotProperties properties = new HotspotProperties();
        properties.setIngestToken("0123456789abcdef0123456789abcdef");
        HotspotSourceRepository sources = Mockito.mock(HotspotSourceRepository.class);
        HotspotArticleUpsertService articles = Mockito.mock(HotspotArticleUpsertService.class);
        HotspotIngestRepository ingestRepository = Mockito.mock(HotspotIngestRepository.class);
        HotspotIngestService service = new HotspotIngestService(properties, sources, articles, ingestRepository);
        HotspotIngestController controller = new HotspotIngestController(service);

        JSONObject payload = new JSONObject();
        payload.put("sourceId", "source-1");
        JSONArray items = new JSONArray();
        for (int i = 0; i < 51; i++) {
            JSONObject item = new JSONObject();
            item.put("title", "item " + i);
            item.put("url", "https://source.test/item-" + i);
            items.add(item);
        }
        payload.put("items", items);
        Map<String, Object> body = Map.of("sourceId", "source-1", "items", items);

        try {
            service.ingest(null, "127.0.0.1", payload);
            Assert.fail("missing ingest token must be rejected");
        } catch (HotspotException expected) {
            Assert.assertEquals(HotspotErrorCode.UNAUTHORIZED, expected.getErrorCode());
        }

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/hotspot/ingest/items");
        request.setRemoteAddr("127.0.0.2");
        var unauthorized = controller.ingest("Bearer wrong-token-but-long-enough", body, request);
        Assert.assertEquals(401, unauthorized.getStatusCode().value());

        request = new MockHttpServletRequest("POST", "/api/hotspot/ingest/items");
        request.setRemoteAddr("127.0.0.3");
        var tooLarge = controller.ingest("Bearer 0123456789abcdef0123456789abcdef", body, request);
        Assert.assertEquals(413, tooLarge.getStatusCode().value());

        request = new MockHttpServletRequest("POST", "/api/hotspot/ingest/items");
        request.setRemoteAddr("127.0.0.4");
        int lastStatus = 200;
        for (int i = 0; i < 11; i++) {
            var response = controller.ingest("Bearer 0123456789abcdef0123456789abcdef",
                    Map.<String, Object>of("sourceId", "source-1"), request);
            lastStatus = response.getStatusCode().value();
        }
        Assert.assertEquals(429, lastStatus);
        Mockito.verifyNoInteractions(articles);
    }

    @Test
    public void mcpRejectsForeignHostOriginAndOversizedBody() throws Exception {
        HotspotProperties properties = new HotspotProperties();
        properties.setSiteUrl("http://hotspot.test");
        properties.setMcpAllowedHosts(List.of("hotspot.test"));
        HotspotMcpProtocolService protocol = Mockito.mock(HotspotMcpProtocolService.class);
        Mockito.when(protocol.handle(Mockito.anyString(), Mockito.nullable(String.class),
                        Mockito.nullable(String.class), Mockito.nullable(String.class)))
                .thenReturn(new HotspotMcpProtocolService.McpResponse(
                        200, "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}", "2025-06-18"));
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(
                new HotspotMcpController(protocol, properties)).build();

        mockMvc.perform(post("/api/hotspot/mcp")
                        .header(HttpHeaders.HOST, "evil.test")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().is(421));

        mockMvc.perform(post("/api/hotspot/mcp")
                        .header(HttpHeaders.HOST, "hotspot.test")
                        .header(HttpHeaders.ORIGIN, "http://evil.test")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/hotspot/mcp")
                        .header(HttpHeaders.HOST, "hotspot.test")
                        .header(HttpHeaders.ORIGIN, "http://hotspot.test")
                        .header("MCP-Protocol-Version", "2025-06-18")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));

        mockMvc.perform(post("/api/hotspot/mcp")
                        .header(HttpHeaders.HOST, "hotspot.test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(new byte[HotspotMcpController.MAX_BODY_BYTES + 1]))
                .andExpect(status().is(413));

        mockMvc.perform(get("/api/hotspot/mcp")
                        .header(HttpHeaders.HOST, "hotspot.test"))
                .andExpect(status().isMethodNotAllowed());
    }

    @Test
    public void adminPathsRequireAdminWhilePublicPathsStayAnonymous() throws Exception {
        IAuthApplicationService auth = Mockito.mock(IAuthApplicationService.class);
        AuthenticationFilter filter = new AuthenticationFilter(auth, new ObjectMapper());

        MockHttpServletRequest anonymous = new MockHttpServletRequest("GET", "/api/hotspot/admin/sources");
        MockHttpServletResponse anonymousResponse = new MockHttpServletResponse();
        filter.doFilter(anonymous, anonymousResponse, new MockFilterChain());
        Assert.assertEquals(401, anonymousResponse.getStatus());

        Instant now = Instant.now();
        Mockito.when(auth.verifyAccessToken("user-token")).thenReturn(
                new JwtTokenService.AuthenticatedAccount("u1", "s1", "USER", now, now.plusSeconds(60)));
        MockHttpServletRequest user = new MockHttpServletRequest("GET", "/api/hotspot/admin/sources");
        user.addHeader("Authorization", "Bearer user-token");
        MockHttpServletResponse userResponse = new MockHttpServletResponse();
        filter.doFilter(user, userResponse, new MockFilterChain());
        Assert.assertEquals(403, userResponse.getStatus());

        Mockito.when(auth.verifyAccessToken("admin-token")).thenReturn(
                new JwtTokenService.AuthenticatedAccount("a1", "s1", "ADMIN", now, now.plusSeconds(60)));
        MockHttpServletRequest admin = new MockHttpServletRequest("GET", "/api/hotspot/admin/sources");
        admin.addHeader("Authorization", "Bearer admin-token");
        MockHttpServletResponse adminResponse = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(admin, adminResponse, chain);
        Assert.assertEquals(200, adminResponse.getStatus());
        Assert.assertNotNull(chain.getRequest());

        MockHttpServletRequest publicRead = new MockHttpServletRequest("GET", "/api/hotspot/v1/items");
        MockHttpServletResponse publicResponse = new MockHttpServletResponse();
        MockFilterChain publicChain = new MockFilterChain();
        filter.doFilter(publicRead, publicResponse, publicChain);
        Assert.assertEquals(200, publicResponse.getStatus());
        Assert.assertNotNull(publicChain.getRequest());
    }

    private static HotspotFeedbackService.Input input(byte[] screenshot) {
        return new HotspotFeedbackService.Input(
                "页面截图有问题，请修复。", null, "https://hotspot.test/items/a",
                "bug", screenshot, "203.0.113.10", "Mozilla/5.0 Chrome/130");
    }
}
