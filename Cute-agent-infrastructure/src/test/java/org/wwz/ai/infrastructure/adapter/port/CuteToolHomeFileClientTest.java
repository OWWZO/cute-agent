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
    private final AtomicReference<String> lastQuery = new AtomicReference<>();
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicLong lastBodyBytes =
            new java.util.concurrent.atomic.AtomicLong();

    @Before
    public void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/home/", exchange -> {
            lastPath.set(exchange.getRequestURI().getPath());
            lastQuery.set(exchange.getRequestURI().getRawQuery());
            byte[] requestBytes = exchange.getRequestBody().readAllBytes();
            lastBodyBytes.set(requestBytes.length);
            lastBody.set(new String(requestBytes, StandardCharsets.UTF_8));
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
            } else if (path.endsWith("/write")) {
                if (lastBody.get().contains("\"ifMatch\":1")) {
                    status = 409;
                    body = "{\"code\":409,\"message\":\"File version conflict\","
                            + "\"errorCode\":\"HOME_VERSION_CONFLICT\",\"details\":{\"path\":\"workspace/note.txt\","
                            + "\"ifMatch\":1,\"currentVersion\":4,\"currentHash\":\"def\"}}";
                } else {
                    body = "{\"code\":200,\"data\":{\"type\":\"update\",\"path\":\"workspace/note.txt\","
                            + "\"content\":\"hello2\\n\",\"originalFile\":\"hello\\n\","
                            + "\"structuredPatch\":[{\"oldStart\":1,\"oldLines\":1,\"newStart\":1,\"newLines\":1,"
                            + "\"lines\":[\"-hello\",\"+hello2\"]}],\"userModified\":false,\"version\":4,"
                            + "\"hash\":\"def\",\"homeVersion\":10,\"size\":7,\"mtimeMs\":2000,"
                            + "\"encoding\":\"utf-8\",\"lineEndings\":\"lf\",\"hasBom\":false}}";
                }
            } else if (path.endsWith("/edit")) {
                body = "{\"code\":200,\"data\":{\"path\":\"workspace/note.txt\",\"oldString\":\"hello\","
                        + "\"newString\":\"HELLO\",\"originalFile\":\"hello\\n\",\"structuredPatch\":[],"
                        + "\"userModified\":false,\"replaceAll\":false,\"matchStrategy\":\"exact\","
                        + "\"matchCandidateCount\":1,\"version\":5,\"hash\":\"ghi\",\"homeVersion\":11,"
                        + "\"size\":6,\"mtimeMs\":3000,\"encoding\":\"utf-8\",\"lineEndings\":\"lf\","
                        + "\"hasBom\":false,\"attempts\":2,\"casRetried\":true}}";
            } else if (path.endsWith("/glob")) {
                body = "{\"code\":200,\"data\":{\"durationMs\":3,\"numFiles\":1,"
                        + "\"filenames\":[\"workspace/note.txt\"],\"truncated\":false,"
                        + "\"pattern\":\"*.txt\",\"path\":\"workspace\",\"homeVersion\":11}}";
            } else if (path.endsWith("/grep")) {
                body = "{\"code\":200,\"data\":{\"mode\":\"content\",\"durationMs\":4,\"numFiles\":1,"
                        + "\"filenames\":[],\"entries\":[{\"path\":\"workspace/note.txt\",\"lineNumber\":1,"
                        + "\"text\":\"HELLO\",\"matched\":null,\"count\":null}],"
                        + "\"content\":\"workspace/note.txt:1:HELLO\",\"numLines\":1,\"numMatches\":1,"
                        + "\"truncated\":false,\"engine\":\"ripgrep\",\"homeVersion\":11}}";
            } else if (path.endsWith("/mkdir")) {
                body = "{\"code\":200,\"data\":{\"ownerId\":\"user-1\","
                        + "\"path\":\"workspace\",\"created\":true,\"homeVersion\":9}}";
            } else if (path.endsWith("/archive")) {
                if (lastBody.get().contains("denied")) {
                    status = 400;
                    body = "{\"code\":400,\"message\":\"path denied\","
                            + "\"errorCode\":\"HOME_PATH_DENIED\"}";
                } else {
                    body = "PK-zip-bytes";
                }
            } else if (path.endsWith("/transfer/artifact")) {
                body = "{\"code\":200,\"data\":{\"homePath\":\"workspace/outputs/big.bin\","
                        + "\"name\":\"big.bin\",\"size\":" + lastBodyBytes.get()
                        + ",\"hash\":\"abc\",\"version\":7,\"homeVersion\":11,"
                        + "\"mimeType\":\"application/octet-stream\",\"idempotentReplay\":false}}";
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
    public void writeEditGlobGrepParseAndSendCasFields() {
        HomeFileClient.HomeWrite write = client.write("user-1", "note.txt", "workspace",
                new HomeFileClient.WriteOptions("hello2\n", 3L, "idem-1", "session-1"));
        Assert.assertEquals("/v1/home/write", lastPath.get());
        Assert.assertTrue(lastBody.get().contains("\"ifMatch\":3"));
        Assert.assertTrue(lastBody.get().contains("\"idempotencyKey\":\"idem-1\""));
        Assert.assertEquals("update", write.type());
        Assert.assertEquals(Long.valueOf(4), write.version());
        Assert.assertEquals(1, write.structuredPatch().size());
        Assert.assertEquals(List.of("-hello", "+hello2"),
                write.structuredPatch().get(0).get("lines"));

        HomeFileClient.HomeEdit edit = client.edit("user-1", "note.txt", "workspace",
                new HomeFileClient.EditOptions("hello", "HELLO", false, 4L, "idem-2", "session-1"));
        Assert.assertTrue(edit.casRetried());
        Assert.assertEquals(2, edit.attempts());
        Assert.assertEquals("exact", edit.matchStrategy());

        HomeFileClient.HomeGlob glob = client.glob("user-1", "*.txt", "", "workspace", 100);
        Assert.assertEquals(List.of("workspace/note.txt"), glob.filenames());

        HomeFileClient.HomeGrep grep = client.grep("user-1", " HELLO ", "", "workspace",
                new HomeFileClient.GrepOptions(null, "content", null, null, null,
                        true, false, false, null, null, null, false, 30_000));
        // pattern 不 trim、原样上送
        Assert.assertTrue(lastBody.get().contains("\"pattern\":\" HELLO \""));
        Assert.assertEquals(1, grep.entries().size());
        Assert.assertEquals("workspace/note.txt", grep.entries().get(0).path());
    }

    @Test
    public void versionConflictCarriesDetails() {
        try {
            client.write("user-1", "note.txt", "workspace",
                    new HomeFileClient.WriteOptions("x", 1L, null, null));
            Assert.fail("应抛版本冲突");
        } catch (HomeClientException e) {
            Assert.assertEquals(409, e.getStatus());
            Assert.assertTrue(e.isVersionConflict());
            Assert.assertEquals(4, ((Number) e.getDetails().get("currentVersion")).intValue());
        }
    }

    @Test
    public void registerArtifactStreamSendsFileWithMaxBytes() throws Exception {
        java.nio.file.Path spool = java.nio.file.Files.createTempFile("spool-", ".tmp");
        byte[] chunk = new byte[1024 * 1024];
        java.util.Arrays.fill(chunk, (byte) 'x');
        try (java.io.OutputStream out = java.nio.file.Files.newOutputStream(spool)) {
            out.write(chunk);
            out.write(chunk);
            out.write(chunk);
        }
        HomeFileClient.HomeArtifact artifact = client.registerArtifactStream(
                "user-1", "workspace/outputs/big.bin", spool, 3L * 1024 * 1024,
                "capture-1", "session-1", "abc", HomeFileClient.MAX_ARTIFACT_BYTES);
        Assert.assertEquals("/v1/home/transfer/artifact", lastPath.get());
        Assert.assertTrue(lastQuery.get().contains("maxBytes=314572800"));
        Assert.assertEquals(3L * 1024 * 1024, lastBodyBytes.get());
        Assert.assertEquals(Long.valueOf(3L * 1024 * 1024), artifact.size());
        java.nio.file.Files.deleteIfExists(spool);

        // 超上限在客户端先拒，不发请求
        lastPath.set(null);
        try {
            client.registerArtifactStream("user-1", "workspace/outputs/big.bin", spool,
                    HomeFileClient.MAX_ARTIFACT_BYTES + 1, "capture-2", null, "abc",
                    HomeFileClient.MAX_ARTIFACT_BYTES);
            Assert.fail("expected 413");
        } catch (HomeClientException e) {
            Assert.assertEquals(413, e.getStatus());
        }
        Assert.assertNull(lastPath.get());
    }

    @Test
    public void registerArtifactInputStreamSendsChunkedWithIfAbsent() {
        byte[] payload = "streamed-csv-content".getBytes(StandardCharsets.UTF_8);
        HomeFileClient.HomeArtifact artifact = client.registerArtifactStream(
                "user-1", "workspace/data/result.csv",
                new java.io.ByteArrayInputStream(payload),
                "capture-stream", "session-1", 1024L, true);
        Assert.assertEquals("/v1/home/transfer/artifact", lastPath.get());
        Assert.assertTrue(lastQuery.get().contains("homePath=workspace%2Fdata%2Fresult.csv"));
        Assert.assertTrue(lastQuery.get().contains("maxBytes=1024"));
        Assert.assertTrue(lastQuery.get().contains("ifAbsent=true"));
        Assert.assertEquals(payload.length, lastBodyBytes.get());
        Assert.assertEquals("streamed-csv-content", lastBody.get());
        Assert.assertEquals(Long.valueOf(payload.length), artifact.size());
    }

    @Test
    public void registerArtifactInputStreamOversizeFailsExplicitly() {
        try {
            client.registerArtifactStream(
                    "user-1", "workspace/data/big.csv",
                    new java.io.ByteArrayInputStream(new byte[2048]),
                    "capture-big", null, 1024L, false);
            Assert.fail("expected 413");
        } catch (HomeClientException e) {
            Assert.assertEquals(413, e.getStatus());
            Assert.assertEquals("HOME_UPLOAD_TOO_LARGE", e.getErrorCode());
            Assert.assertTrue(e.getMessage().contains("exceeds 1024 bytes limit"));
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

    @Test
    public void mkdirParsesEnvelope() {
        HomeFileClient.HomeMkdir result = client.mkdir("user-1", "workspace", "");
        Assert.assertEquals("/v1/home/mkdir", lastPath.get());
        Assert.assertTrue(lastBody.get().contains("\"path\":\"workspace\""));
        Assert.assertEquals("workspace", result.path());
        Assert.assertTrue(result.created());
        Assert.assertEquals(9L, result.homeVersion());
    }

    @Test
    public void archiveStreamsZipBytesAndMapsErrors() throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        client.archive("user-1", "", "", out);
        Assert.assertEquals("/v1/home/archive", lastPath.get());
        Assert.assertEquals("PK-zip-bytes",
                out.toString(StandardCharsets.UTF_8));
        try {
            client.archive("user-1", "denied", "",
                    new java.io.ByteArrayOutputStream());
            Assert.fail("expected HomeClientException");
        } catch (HomeClientException e) {
            Assert.assertEquals(400, e.getStatus());
            Assert.assertEquals("HOME_PATH_DENIED", e.getErrorCode());
        }
    }
}
