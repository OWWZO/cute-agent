package org.wwz.ai.infrastructure.adapter.port;

import com.sun.net.httpserver.HttpServer;
import okhttp3.OkHttpClient;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.HomeClientException;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * HomeFileClient 契约：camelCase 请求、{code:200,data} 信封、
 * {code,message,errorCode} 错误、tree 304、owner 校验。
 */
public class CuteToolHomeFileClientTest {

    private HttpServer server;
    private CuteToolHomeFileClient client;
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<String> lastBody = new AtomicReference<>();

    @Before
    public void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/home/", exchange -> {
            lastPath.set(exchange.getRequestURI().getPath());
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String path = exchange.getRequestURI().getPath();
            int status = 200;
            String body;
            if (path.endsWith("/stat")) {
                body = "{\"code\":200,\"data\":{\"ownerId\":\"user-1\",\"path\":\"workspace/note.txt\","
                        + "\"exists\":true,\"type\":\"file\",\"isDir\":false,\"size\":6,\"mtimeMs\":1234,"
                        + "\"hash\":\"abc\",\"version\":3,\"readonly\":false,\"homeVersion\":9}}";
            } else if (path.endsWith("/list")) {
                body = "{\"code\":200,\"data\":{\"ownerId\":\"user-1\",\"path\":\"workspace\","
                        + "\"readonly\":false,\"entries\":[{\"name\":\"note.txt\",\"path\":\"workspace/note.txt\","
                        + "\"type\":\"file\",\"isDir\":false,\"size\":6,\"mtimeMs\":1234,\"mtimeNs\":1234000000,"
                        + "\"hash\":\"abc\",\"version\":3,\"readonly\":false}],"
                        + "\"nextCursor\":null,\"homeVersion\":9}}";
            } else if (path.endsWith("/tree")) {
                if (lastBody.get().contains("\"knownVersion\":9")) {
                    status = 304;
                    body = "";
                } else {
                    body = "{\"code\":200,\"data\":{\"ownerId\":\"user-1\",\"path\":\"workspace\","
                            + "\"readonly\":false,\"entries\":[],\"truncated\":false,\"homeVersion\":9}}";
                }
            } else if (path.endsWith("/read")) {
                if (lastBody.get().contains("missing")) {
                    status = 404;
                    body = "{\"code\":404,\"message\":\"path not found: workspace/missing.txt\","
                            + "\"errorCode\":\"HOME_NOT_FOUND\"}";
                } else {
                    body = "{\"code\":200,\"data\":{\"ownerId\":\"user-1\",\"path\":\"workspace/note.txt\","
                            + "\"exists\":true,\"readonly\":false,\"homeVersion\":9,\"size\":6,\"mtimeMs\":1234,"
                            + "\"hash\":\"abc\",\"version\":3,\"content\":\"hello\\n\",\"contentBase64\":null,"
                            + "\"encoding\":\"utf-8\",\"offset\":0,\"bytesRead\":6,\"truncated\":false,"
                            + "\"nextOffset\":null}}";
                }
            } else {
                status = 404;
                body = "{\"code\":404,\"message\":\"unknown\",\"errorCode\":\"HOME_NOT_FOUND\"}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, status == 304 ? -1 : bytes.length);
            if (status != 304) {
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            }
            exchange.close();
        });
        server.start();
        client = new CuteToolHomeFileClient(new OkHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @After
    public void tearDown() {
        server.stop(0);
    }

    @Test
    public void statParsesEnvelopeAndSendsCamelCase() {
        HomeFileClient.HomeStat stat = client.stat("user-1", "note.txt", "workspace");
        Assert.assertEquals("/v1/home/stat", lastPath.get());
        Assert.assertTrue(lastBody.get().contains("\"ownerId\":\"user-1\""));
        Assert.assertTrue(lastBody.get().contains("\"cwd\":\"workspace\""));
        Assert.assertTrue(stat.exists());
        Assert.assertEquals("workspace/note.txt", stat.path());
        Assert.assertEquals(Long.valueOf(6), stat.size());
        Assert.assertEquals(9L, stat.homeVersion());
    }

    @Test
    public void listAndReadParseEntriesAndContent() {
        HomeFileClient.HomeList list = client.list("user-1", "", "workspace", null, 200);
        Assert.assertEquals(1, list.entries().size());
        Assert.assertEquals("note.txt", list.entries().get(0).name());
        Assert.assertEquals(Long.valueOf(3), list.entries().get(0).version());

        HomeFileClient.HomeRead read = client.read("user-1", "note.txt", "workspace",
                HomeFileClient.ReadOptions.bytes(0, 1024));
        Assert.assertEquals("hello\n", read.content());
        Assert.assertTrue(lastBody.get().contains("\"limitBytes\":1024"));
    }

    @Test
    public void treeReturnsNullOn304() {
        Assert.assertNotNull(client.tree("user-1", "", "workspace", 2, 100, null));
        Assert.assertNull(client.tree("user-1", "", "workspace", 2, 100, 9L));
    }

    @Test
    public void errorEnvelopeMapsToHomeClientException() {
        try {
            client.read("user-1", "missing.txt", "workspace",
                    HomeFileClient.ReadOptions.bytes(0, 1024));
            Assert.fail("应抛 HomeClientException");
        } catch (HomeClientException e) {
            Assert.assertEquals(404, e.getStatus());
            Assert.assertEquals("HOME_NOT_FOUND", e.getErrorCode());
            Assert.assertTrue(e.isNotFound());
        }
    }

    @Test
    public void invalidOwnerRejectedBeforeRequest() {
        try {
            client.stat("user@example.com", "note.txt", "workspace");
            Assert.fail("不合规 owner 必须报错");
        } catch (HomeClientException e) {
            Assert.assertEquals("HOME_PATH_INVALID", e.getErrorCode());
        }
        Assert.assertNull(lastPath.get());
        Assert.assertTrue(client.isAvailable());
        Assert.assertFalse(new CuteToolHomeFileClient(new OkHttpClient(), " ").isAvailable());
        Assert.assertEquals(List.of(), List.of());
    }
}
