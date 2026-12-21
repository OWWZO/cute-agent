package org.wwz.ai.domain.agent.conversation.favicon;

import org.junit.Assert;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class FaviconResolverTest {

    private static final byte[] ICO_BYTES = new byte[]{0, 0, 1, 0, 1, 0, 16, 16};
    private static final byte[] PNG_BYTES = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};
    private static final byte[] SVG_BYTES =
            "<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".getBytes(StandardCharsets.UTF_8);

    @Test
    public void resolvesIconDeclaredInHomepageWhenRootFaviconMissing() {
        FakeFetchPort port = new FakeFetchPort();
        port.status("https://daimonia.ai/favicon.ico", 404, "text/html", new byte[0]);
        port.ok("https://daimonia.ai/", "text/html; charset=utf-8", """
                <html><head>
                <link href='/brand/symbol.svg' rel='icon' type='image/svg+xml'>
                </head></html>
                """.getBytes(StandardCharsets.UTF_8));
        port.ok("https://daimonia.ai/brand/symbol.svg", "image/svg+xml", SVG_BYTES);

        Optional<FaviconResource> resolved = new FaviconResolver(port).resolve("daimonia.ai");

        Assert.assertTrue(resolved.isPresent());
        Assert.assertEquals("image/svg+xml", resolved.get().contentType());
        Assert.assertArrayEquals(SVG_BYTES, resolved.get().bytes());
        Assert.assertEquals(
                List.of("https://daimonia.ai/favicon.ico", "https://daimonia.ai/",
                        "https://daimonia.ai/brand/symbol.svg"),
                port.requested);
    }

    @Test
    public void fallsBackToWwwWhenApexTlsFails() {
        FakeFetchPort port = new FakeFetchPort();
        port.fail("https://yicai.com/favicon.ico");
        port.fail("https://yicai.com/");
        port.ok("https://www.yicai.com/favicon.ico", "image/x-icon", ICO_BYTES);

        Optional<FaviconResource> resolved = new FaviconResolver(port).resolve("yicai.com");

        Assert.assertTrue(resolved.isPresent());
        Assert.assertEquals("image/x-icon", resolved.get().contentType());
        Assert.assertTrue(port.requested.contains("https://www.yicai.com/favicon.ico"));
    }

    @Test
    public void rejectsHtmlReturnedForFaviconAndUsesDeclaredPng() {
        FakeFetchPort port = new FakeFetchPort();
        port.ok("https://reducer.xgoose.org/favicon.ico", "text/html; charset=utf-8",
                "<!doctype html><html><body>app shell</body></html>".getBytes(StandardCharsets.UTF_8));
        port.ok("https://reducer.xgoose.org/", "text/html", """
                <html><head>
                <link rel="icon" type="image/png" sizes="32x32" href="/favicon-32.png" />
                <link rel="apple-touch-icon" href="/apple-touch-icon.png" />
                </head></html>
                """.getBytes(StandardCharsets.UTF_8));
        port.ok("https://reducer.xgoose.org/favicon-32.png", "image/png", PNG_BYTES);

        Optional<FaviconResource> resolved =
                new FaviconResolver(port).resolve("reducer.xgoose.org");

        Assert.assertTrue(resolved.isPresent());
        Assert.assertEquals("image/png", resolved.get().contentType());
        Assert.assertArrayEquals(PNG_BYTES, resolved.get().bytes());
        Assert.assertFalse(port.requested.contains("https://reducer.xgoose.org/apple-touch-icon.png"));
    }

    @Test
    public void rejectsTruncatedIcon() {
        FakeFetchPort port = new FakeFetchPort();
        port.result("https://example.com/favicon.ico",
                new FaviconFetchPort.Result(200, "image/png", "https://example.com/favicon.ico",
                        PNG_BYTES, true));
        port.status("https://example.com/", 404, "text/html", new byte[0]);
        port.status("https://example.com/favicon.svg", 404, "text/html", new byte[0]);
        port.status("https://example.com/favicon-32.png", 404, "text/html", new byte[0]);
        port.status("https://example.com/apple-touch-icon.png", 404, "text/html", new byte[0]);
        port.status("https://www.example.com/favicon.ico", 404, "text/html", new byte[0]);
        port.status("https://www.example.com/", 404, "text/html", new byte[0]);

        Assert.assertTrue(new FaviconResolver(port).resolve("example.com").isEmpty());
    }

    @Test
    public void rejectsPrivateAndMalformedDomainsWithoutFetching() {
        FakeFetchPort port = new FakeFetchPort();
        FaviconResolver resolver = new FaviconResolver(port);
        String[] invalid = {
                "", "localhost", "127.0.0.1", "192.168.1.10", "foo.internal",
                "example.com/path", "example.com:8080", "user@example.com", "foo bar"
        };
        for (String domain : invalid) {
            Assert.assertTrue("should reject " + domain, resolver.resolve(domain).isEmpty());
        }
        Assert.assertTrue(port.requested.isEmpty());
    }

    @Test
    public void returnsEmptyWhenAllCandidatesFail() {
        FakeFetchPort port = new FakeFetchPort();
        port.status("https://example.com/favicon.ico", 404, "text/html", new byte[0]);
        port.status("https://example.com/", 404, "text/html", new byte[0]);
        port.status("https://example.com/favicon.svg", 404, "text/html", new byte[0]);
        port.status("https://example.com/favicon-32.png", 404, "text/html", new byte[0]);
        port.status("https://example.com/apple-touch-icon.png", 404, "text/html", new byte[0]);
        port.status("https://www.example.com/favicon.ico", 404, "text/html", new byte[0]);
        port.status("https://www.example.com/", 404, "text/html", new byte[0]);

        Assert.assertTrue(new FaviconResolver(port).resolve("example.com").isEmpty());
    }

    private static final class FakeFetchPort implements FaviconFetchPort {
        private final Map<String, Object> responses = new HashMap<>();
        private final List<String> requested = new ArrayList<>();

        void ok(String url, String contentType, byte[] body) {
            result(url, new FaviconFetchPort.Result(200, contentType, url, body, false));
        }

        void status(String url, int status, String contentType, byte[] body) {
            result(url, new FaviconFetchPort.Result(status, contentType, url, body, false));
        }

        void result(String url, FaviconFetchPort.Result result) {
            responses.put(url, result);
        }

        void fail(String url) {
            responses.put(url, new IOException("connect failed"));
        }

        @Override
        public Result fetch(String url, int maxRedirects, int maxBytes) throws IOException {
            requested.add(url);
            Object response = responses.get(url);
            if (response == null) {
                return new Result(404, "text/html", url, new byte[0], false);
            }
            if (response instanceof IOException exception) {
                throw exception;
            }
            return (Result) response;
        }
    }
}
