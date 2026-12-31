package org.wwz.ai.infrastructure.adapter.port;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSink;
import okio.Okio;
import okio.Source;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.adapter.port.HomeClientException;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;

import java.io.IOException;
import java.net.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * {@link HomeFileClient} 的 cute-tool 实现：复用共享 OkHttpClient
 * （HMAC 拦截器按 {@code /v1/home/} 前缀自动签名），基地址复用
 * {@link CuteConfig#getCodeInterpreterUrl()}，与其它 cute-tool 调用同源。
 * 成功信封 {@code {code:200,data}}，错误 {@code {code,message,errorCode}}。
 */
@Component
public class CuteToolHomeFileClient implements HomeFileClient {

    private static final MediaType JSON_MEDIA = MediaType.parse("application/json; charset=utf-8");
    private static final long MAX_RESPONSE_BYTES = 32L * 1024 * 1024;

    private final OkHttpClient sharedClient;
    private final CuteConfig cuteConfig;
    private final String fixedBaseUrl;

    @Autowired
    public CuteToolHomeFileClient(OkHttpClient sharedClient, CuteConfig cuteConfig) {
        this.sharedClient = Objects.requireNonNull(sharedClient, "sharedClient must not be null");
        this.cuteConfig = cuteConfig;
        this.fixedBaseUrl = null;
    }

    /** 测试构造：固定基地址（如本地 HttpServer）。 */
    public CuteToolHomeFileClient(OkHttpClient sharedClient, String baseUrl) {
        this.sharedClient = Objects.requireNonNull(sharedClient, "sharedClient must not be null");
        this.cuteConfig = null;
        this.fixedBaseUrl = baseUrl;
    }

    @Override
    public boolean isAvailable() {
        return StringUtils.isNotBlank(baseUrl());
    }

    @Override
    public HomeStat stat(String ownerId, String path, String cwd) {
        JSONObject data = post("/v1/home/stat", baseBody(ownerId, path, cwd));
        return new HomeStat(
                data.getString("ownerId"), data.getString("path"),
                data.getBooleanValue("exists"), data.getString("type"),
                data.getBooleanValue("isDir"), data.getLong("size"),
                data.getLong("mtimeMs"), data.getString("hash"),
                data.getLong("version"), data.getBooleanValue("readonly"),
                data.getLongValue("homeVersion"));
    }

    @Override
    public HomeList list(String ownerId, String path, String cwd, String cursor, int limit) {
        JSONObject body = baseBody(ownerId, path, cwd);
        if (StringUtils.isNotBlank(cursor)) {
            body.put("cursor", cursor);
        }
        body.put("limit", limit);
        JSONObject data = post("/v1/home/list", body);
        return new HomeList(
                data.getString("ownerId"), data.getString("path"),
                data.getBooleanValue("readonly"), entries(data.getJSONArray("entries")),
                data.getString("nextCursor"), data.getLongValue("homeVersion"));
    }

    @Override
    public HomeTree tree(String ownerId, String path, String cwd,
                         Integer maxDepth, int maxEntries, Long knownVersion) {
        JSONObject body = baseBody(ownerId, path, cwd);
        if (maxDepth != null) {
            body.put("maxDepth", maxDepth);
        }
        body.put("maxEntries", maxEntries);
        if (knownVersion != null) {
            body.put("knownVersion", knownVersion);
        }
        JSONObject data = postOrNullOn304("/v1/home/tree", body);
        if (data == null) {
            return null;
        }
        return new HomeTree(
                data.getString("ownerId"), data.getString("path"),
                data.getBooleanValue("readonly"), entries(data.getJSONArray("entries")),
                data.getBooleanValue("truncated"), data.getLongValue("homeVersion"));
    }

    @Override
    public HomeRead read(String ownerId, String path, String cwd, ReadOptions options) {
        JSONObject body = baseBody(ownerId, path, cwd);
        if (options != null) {
            if (options.offset() != null) {
                body.put("offset", options.offset());
            }
            if (options.limitBytes() != null) {
                body.put("limitBytes", options.limitBytes());
            }
            if (options.offsetLine() != null) {
                body.put("offsetLine", options.offsetLine());
            }
            if (options.limitLines() != null) {
                body.put("limitLines", options.limitLines());
            }
        }
        JSONObject data = post("/v1/home/read", body);
        return parseRead(data);
    }

    /** 真批量读：一次 HTTP 打 Python /v1/home/read-batch，逐项解析。 */
    @Override
    public java.util.List<HomeRead> readBatch(String ownerId, java.util.List<String> paths,
                                              String cwd, long limitBytes) {
        JSONObject body = new JSONObject();
        body.put("ownerId", ownerId);
        body.put("paths", paths);
        putIfPresent(body, "cwd", cwd);
        body.put("limitBytes", limitBytes);
        JSONObject data = post("/v1/home/read-batch", body);
        java.util.List<HomeRead> result = new ArrayList<>();
        JSONArray files = data.getJSONArray("files");
        if (files != null) {
            for (int i = 0; i < files.size(); i++) {
                result.add(parseRead(files.getJSONObject(i)));
            }
        }
        return result;
    }

    private static HomeRead parseRead(JSONObject data) {
        return new HomeRead(
                data.getString("ownerId"), data.getString("path"),
                data.getBooleanValue("exists"), data.getBooleanValue("readonly"),
                data.getLongValue("homeVersion"), data.getLong("size"),
                data.getLong("mtimeMs"), data.getString("hash"), data.getLong("version"),
                data.getString("content"), data.getString("contentBase64"),
                data.getString("encoding"), data.getLong("offset"),
                data.getLong("bytesRead"), data.getBooleanValue("truncated"),
                data.getLong("nextOffset"), data.getInteger("offsetLine"),
                data.getInteger("endLine"), data.getInteger("totalLines"),
                data.getInteger("nextOffsetLine"));
    }


    @Override
    public HomeWrite write(String ownerId, String path, String cwd, WriteOptions options) {
        JSONObject body = baseBody(ownerId, path, cwd);
        body.put("content", options.content());
        putIfPresent(body, "ifMatch", options.ifMatch());
        putIfPresent(body, "idempotencyKey", options.idempotencyKey());
        putIfPresent(body, "sessionId", options.sessionId());
        JSONObject data = post("/v1/home/write", body);
        return new HomeWrite(
                data.getString("type"), data.getString("path"), data.getString("content"),
                data.getString("originalFile"), patch(data.getJSONArray("structuredPatch")),
                data.getBooleanValue("userModified"), data.getLong("version"),
                data.getString("hash"), data.getLongValue("homeVersion"),
                data.getLong("size"), data.getLong("mtimeMs"), data.getString("encoding"),
                data.getString("lineEndings"), data.getBooleanValue("hasBom"),
                data.getBooleanValue("idempotentReplay"));
    }

    @Override
    public HomeEdit edit(String ownerId, String path, String cwd, EditOptions options) {
        JSONObject body = baseBody(ownerId, path, cwd);
        body.put("oldString", options.oldString());
        body.put("newString", options.newString());
        body.put("replaceAll", options.replaceAll());
        putIfPresent(body, "ifMatch", options.ifMatch());
        putIfPresent(body, "idempotencyKey", options.idempotencyKey());
        putIfPresent(body, "sessionId", options.sessionId());
        JSONObject data = post("/v1/home/edit", body);
        return new HomeEdit(
                data.getString("path"), data.getString("oldString"), data.getString("newString"),
                data.getString("originalFile"), patch(data.getJSONArray("structuredPatch")),
                data.getBooleanValue("userModified"), data.getBooleanValue("replaceAll"),
                data.getString("matchStrategy"), data.getInteger("matchCandidateCount"),
                data.getLong("version"), data.getString("hash"),
                data.getLongValue("homeVersion"), data.getLong("size"),
                data.getLong("mtimeMs"), data.getString("encoding"),
                data.getString("lineEndings"), data.getBooleanValue("hasBom"),
                data.getIntValue("attempts"), data.getBooleanValue("casRetried"),
                data.getBooleanValue("idempotentReplay"));
    }

    @Override
    public HomeGlob glob(String ownerId, String pattern, String path, String cwd, int maxResults) {
        JSONObject body = baseBody(ownerId, path, cwd);
        body.put("pattern", pattern);
        body.put("maxResults", maxResults);
        JSONObject data = post("/v1/home/glob", body);
        return new HomeGlob(
                data.getLongValue("durationMs"), data.getIntValue("numFiles"),
                strings(data.getJSONArray("filenames")), data.getBooleanValue("truncated"),
                data.getString("pattern"), data.getString("path"),
                data.getLongValue("homeVersion"));
    }

    @Override
    public HomeGrep grep(String ownerId, String pattern, String path, String cwd,
                         GrepOptions options) {
        JSONObject body = baseBody(ownerId, path, cwd);
        // pattern 原样传（不 trim）：首尾空格是字面搜索内容。
        body.put("pattern", pattern);
        putIfPresent(body, "glob", options.glob());
        body.put("outputMode", options.outputMode());
        putIfPresent(body, "beforeContext", options.beforeContext());
        putIfPresent(body, "afterContext", options.afterContext());
        putIfPresent(body, "context", options.context());
        body.put("showLineNumbers", options.showLineNumbers());
        body.put("onlyMatching", options.onlyMatching());
        body.put("ignoreCase", options.ignoreCase());
        putIfPresent(body, "type", options.type());
        putIfPresent(body, "headLimit", options.headLimit());
        putIfPresent(body, "offset", options.offset());
        body.put("multiline", options.multiline());
        body.put("timeoutMs", options.timeoutMs());
        JSONObject data = post("/v1/home/grep", body);
        List<GrepEntry> entries = new ArrayList<>();
        JSONArray rawEntries = data.getJSONArray("entries");
        if (rawEntries != null) {
            for (int i = 0; i < rawEntries.size(); i++) {
                JSONObject item = rawEntries.getJSONObject(i);
                entries.add(new GrepEntry(item.getString("path"), item.getInteger("lineNumber"),
                        item.getString("text"), item.getString("matched"),
                        item.getInteger("count")));
            }
        }
        return new HomeGrep(
                data.getString("mode"), data.getLongValue("durationMs"),
                data.getIntValue("numFiles"), strings(data.getJSONArray("filenames")),
                entries, data.getString("content"), data.getInteger("numLines"),
                data.getInteger("numMatches"), data.getBooleanValue("truncated"),
                data.getInteger("appliedLimit"), data.getInteger("appliedOffset"),
                data.getString("engine"), data.getLongValue("homeVersion"));
    }

    @Override
    public HomeMkdir mkdir(String ownerId, String path, String cwd) {
        JSONObject data = post("/v1/home/mkdir", baseBody(ownerId, path, cwd));
        return new HomeMkdir(
                data.getString("ownerId"), data.getString("path"),
                data.getBooleanValue("created"),
                data.getLongValue("homeVersion"));
    }

    /**
     * 整包下载：Python 流式打包 zip，Java 逐块转发到浏览器输出流，
     * 不本地 walk、不整包进内存。打包可能耗时，读超时放宽到
     * 10 分钟且不设 call 总超时；错误响应是 JSON 信封，先判
     * 状态码再决定转发字节还是抛 HomeClientException。
     */
    @Override
    public void archive(String ownerId, String path, String cwd,
                        java.io.OutputStream outputStream) throws IOException {
        String base = baseUrl();
        if (StringUtils.isBlank(base)) {
            throw new HomeClientException(0, "HOME_UNAVAILABLE",
                    "cute-tool base url (codeInterpreterUrl) is not configured");
        }
        OkHttpClient client = sharedClient.newBuilder()
                .connectTimeout(10L, TimeUnit.SECONDS)
                .readTimeout(600L, TimeUnit.SECONDS)
                .writeTimeout(30L, TimeUnit.SECONDS)
                .callTimeout(0L, TimeUnit.SECONDS)
                .proxy(Proxy.NO_PROXY)
                .build();
        Request request = new Request.Builder()
                .url(normalizeBaseUrl(base) + "/v1/home/archive")
                .post(RequestBody.create(
                        baseBody(ownerId, path, cwd).toJSONString(), JSON_MEDIA))
                .build();
        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                String text = readTextBody(response.body());
                JSONObject envelope = parseEnvelope(text, "/v1/home/archive",
                        response.code());
                int code = envelope.getIntValue("code");
                throw new HomeClientException(
                        code == 0 ? response.code() : code,
                        StringUtils.defaultIfBlank(
                                envelope.getString("errorCode"), "HOME_INTERNAL"),
                        StringUtils.defaultIfBlank(envelope.getString("message"),
                                "home archive failed"),
                        details(envelope));
            }
            ResponseBody body = response.body();
            if (body == null) {
                throw new HomeClientException(response.code(), "HOME_INTERNAL",
                        "home archive response missing body");
            }
            try (java.io.InputStream input = body.byteStream()) {
                input.transferTo(outputStream);
            }
            outputStream.flush();
        }
        // 浏览器断开/Python 中途断流以 IOException 如实抛给调用方：
        // 已转发部分无法撤回，不伪装成完整包。
    }

    // ---- 阶段3：写路径记账与直连传输 --------------------------------

    @Override
    public HomeArtifact registerArtifact(String ownerId, String homePath, byte[] content,
                                         String captureId, String sessionId, String hash) {
        JSONObject data = postRaw(artifactRoute(ownerId, homePath, captureId, sessionId, hash, null),
                content == null ? new byte[0] : content);
        return parseArtifact(data);
    }

    /**
     * 流式登记：spool 文件逐块发送，不整文件进内存。body 必须 one-shot，
     * 否则 HMAC 拦截器会先把整个 body 缓冲进内存算签名（300MiB 直接爆堆）；
     * one-shot 走既有 unsigned-body 模式，内容完整性由 hash 参数在
     * Python 落位前校验。maxBytes 上送 Python 做 413 上限（上限 300MiB）。
     */
    @Override
    public HomeArtifact registerArtifactStream(String ownerId, String homePath,
                                               java.nio.file.Path file, long size,
                                               String captureId, String sessionId,
                                               String hash, long maxBytes) {
        if (size > maxBytes || maxBytes > MAX_ARTIFACT_BYTES) {
            throw new HomeClientException(413, "HOME_UPLOAD_TOO_LARGE",
                    "artifact size " + size + " exceeds max " + maxBytes);
        }
        RequestBody body = new RequestBody() {
            @Override
            public MediaType contentType() {
                return MediaType.parse("application/octet-stream");
            }

            @Override
            public long contentLength() {
                return size;
            }

            @Override
            public boolean isOneShot() {
                return true;
            }

            @Override
            public void writeTo(BufferedSink sink) throws IOException {
                try (Source source = Okio.source(file.toFile())) {
                    sink.writeAll(source);
                }
            }
        };
        JSONObject data = postRawBody(
                artifactRoute(ownerId, homePath, captureId, sessionId, hash, maxBytes),
                body, true);
        return parseArtifact(data);
    }

    /**
     * 流式登记（第二批）：InputStream 逐块直传，不写临时文件、不整包进内存。
     * body one-shot（理由同 spool 版）；长度未知走 chunked，Java 侧边传边计数，
     * 超 maxBytes 立即断流报错，Python 侧同上限 413 并删 staging 残片双保险。
     * 哈希由 Python 落位前计算并回传，Java 不预读内容算哈希。
     */
    @Override
    public HomeArtifact registerArtifactStream(String ownerId, String homePath,
                                               java.io.InputStream content,
                                               String captureId, String sessionId,
                                               long maxBytes, boolean ifAbsent) {
        if (content == null) {
            throw new HomeClientException(400, "HOME_PATH_INVALID",
                    "artifact content must not be null: " + homePath);
        }
        if (maxBytes <= 0 || maxBytes > MAX_ARTIFACT_BYTES) {
            throw new HomeClientException(413, "HOME_UPLOAD_TOO_LARGE",
                    "maxBytes " + maxBytes + " exceeds max " + MAX_ARTIFACT_BYTES);
        }
        RequestBody body = new RequestBody() {
            @Override
            public MediaType contentType() {
                return MediaType.parse("application/octet-stream");
            }

            @Override
            public boolean isOneShot() {
                return true;
            }

            @Override
            public void writeTo(BufferedSink sink) throws IOException {
                byte[] buffer = new byte[64 * 1024];
                long total = 0;
                int read;
                while ((read = content.read(buffer)) != -1) {
                    total += read;
                    if (total > maxBytes) {
                        throw new ArtifactTooLargeException("artifact exceeds " + maxBytes
                                + " bytes limit: " + homePath);
                    }
                    sink.write(buffer, 0, read);
                }
            }
        };
        JSONObject data = postRawBody(
                artifactRoute(ownerId, homePath, captureId, sessionId, null, maxBytes)
                        + (ifAbsent ? "&ifAbsent=true" : ""),
                body, true);
        return parseArtifact(data);
    }

    private static String artifactRoute(String ownerId, String homePath, String captureId,
                                        String sessionId, String hash, Long maxBytes) {
        return "/v1/home/transfer/artifact?ownerId=" + enc(ownerId)
                + "&homePath=" + enc(homePath) + "&captureId=" + enc(captureId)
                + (StringUtils.isNotBlank(sessionId) ? "&sessionId=" + enc(sessionId) : "")
                + (StringUtils.isNotBlank(hash) ? "&hash=" + enc(hash) : "")
                + (maxBytes != null ? "&maxBytes=" + maxBytes : "");
    }

    private static HomeArtifact parseArtifact(JSONObject data) {
        return new HomeArtifact(data.getString("homePath"), data.getString("name"),
                data.getLong("size"), data.getString("hash"), data.getLong("version"),
                data.getLongValue("homeVersion"), data.getString("mimeType"),
                data.getBooleanValue("idempotentReplay"));
    }

    @Override
    public HomeVerify verify(String ownerId, String homePath, String hash) {
        JSONObject body = new JSONObject();
        body.put("ownerId", ownerId);
        body.put("homePath", homePath);
        putIfPresent(body, "hash", hash);
        JSONObject data = post("/v1/home/transfer/verify", body);
        Object meta = toPlain(data.getJSONObject("meta"));
        @SuppressWarnings("unchecked")
        Map<String, Object> metaMap = meta instanceof Map ? (Map<String, Object>) meta : Map.of();
        return new HomeVerify(data.getBooleanValue("exists"),
                data.getBooleanValue("verified"), data.getString("homePath"),
                data.getLong("size"), data.getString("hash"), data.getLong("version"),
                data.getLongValue("homeVersion"), metaMap);
    }

    @Override
    public Map<String, Object> delete(String ownerId, String homePath, String sessionId) {
        return plainMap(post("/v1/home/delete", moveBody(ownerId, homePath, null, sessionId)));
    }

    @Override
    public Map<String, Object> move(String ownerId, String homePath, String destPath,
                                    String sessionId) {
        return plainMap(post("/v1/home/move", moveBody(ownerId, homePath, destPath, sessionId)));
    }

    @Override
    public Map<String, Object> reconcile(String ownerId, String sessionId) {
        JSONObject body = new JSONObject();
        body.put("ownerId", ownerId);
        putIfPresent(body, "sessionId", sessionId);
        return plainMap(post("/v1/home/reconcile", body));
    }

    @Override
    public List<Map<String, Object>> listSkills(String ownerId) {
        JSONObject body = new JSONObject();
        body.put("ownerId", ownerId);
        JSONObject data = post("/v1/home/skills/list", body);
        List<Map<String, Object>> result = new ArrayList<>();
        JSONArray skills = data.getJSONArray("skills");
        if (skills != null) {
            for (int i = 0; i < skills.size(); i++) {
                result.add(plainMap(skills.getJSONObject(i)));
            }
        }
        return result;
    }

    @Override
    public Map<String, Object> readSkill(String ownerId, String name) {
        JSONObject body = new JSONObject();
        body.put("ownerId", ownerId);
        body.put("name", name);
        return plainMap(post("/v1/home/skills/read", body));
    }

    @Override
    public Map<String, Object> cleanupStaging(String ownerId) {
        JSONObject body = new JSONObject();
        body.put("ownerId", ownerId);
        return plainMap(post("/v1/home/transfer/cleanup-staging", body));
    }

    @Override
    public Map<String, Object> parseCsv(String ownerId, String homePath, String cwd,
                                        String delimiter, int maxRows, int maxColumns) {
        JSONObject body = new JSONObject();
        body.put("ownerId", ownerId);
        body.put("homePath", homePath);
        putIfPresent(body, "cwd", cwd);
        putIfPresent(body, "delimiter", delimiter);
        body.put("maxRows", maxRows);
        body.put("maxColumns", maxColumns);
        return plainMap(post("/v1/home/parse-csv", body));
    }

    @Override
    public Map<String, Object> parseSkillPackage(String ownerId, byte[] content) {
        return plainMap(postRaw("/v1/home/transfer/parse-skill?ownerId=" + enc(ownerId),
                content == null ? new byte[0] : content));
    }

    private JSONObject moveBody(String ownerId, String homePath, String destPath,
                                String sessionId) {
        JSONObject body = new JSONObject();
        body.put("ownerId", ownerId);
        body.put("homePath", homePath);
        putIfPresent(body, "destPath", destPath);
        putIfPresent(body, "sessionId", sessionId);
        return body;
    }

    private static Map<String, Object> plainMap(JSONObject data) {
        Object plain = toPlain(data);
        if (plain instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((k, v) -> result.put(String.valueOf(k), v));
            return result;
        }
        return Map.of();
    }

    private static String enc(String value) {
        return java.net.URLEncoder.encode(StringUtils.defaultString(value),
                java.nio.charset.StandardCharsets.UTF_8);
    }

    /** 原始字节 POST（产物登记/技能解析）：签名拦截器按 /v1/home/ 前缀自动签名。 */
    private JSONObject postRaw(String route, byte[] content) {
        return postRawBody(route, RequestBody.create(content,
                MediaType.parse("application/octet-stream")), false);
    }

    /**
     * 原始 body POST。streaming=true 时给大文件留足时间：读超时放宽到
     * Python 落位哈希，callTimeout 关闭（总时长由 CodeMode 执行预算管），
     * 且不自动重试 one-shot body（幂等键在 captureId+hash，调用方重发安全）。
     */
    private JSONObject postRawBody(String route, RequestBody body, boolean streaming) {
        String base = baseUrl();
        if (StringUtils.isBlank(base)) {
            throw new HomeClientException(0, "HOME_UNAVAILABLE",
                    "cute-tool base url (codeInterpreterUrl) is not configured");
        }
        OkHttpClient client = sharedClient.newBuilder()
                .connectTimeout(10L, TimeUnit.SECONDS)
                .readTimeout(streaming ? 300L : 120L, TimeUnit.SECONDS)
                .writeTimeout(120L, TimeUnit.SECONDS)
                .callTimeout(streaming ? 0L : 180L, TimeUnit.SECONDS)
                .retryOnConnectionFailure(!streaming)
                .proxy(Proxy.NO_PROXY)
                .build();
        Request request = new Request.Builder()
                .url(normalizeBaseUrl(base) + route)
                .post(body)
                .build();
        try (Response response = client.newCall(request).execute()) {
            String text = readTextBody(response.body());
            JSONObject envelope = parseEnvelope(text, route, response.code());
            int code = envelope.getIntValue("code");
            if (!response.isSuccessful() || code != 200) {
                throw new HomeClientException(
                        code == 0 ? response.code() : code,
                        StringUtils.defaultIfBlank(envelope.getString("errorCode"), "HOME_INTERNAL"),
                        StringUtils.defaultIfBlank(envelope.getString("message"),
                                "home request failed: " + route),
                        details(envelope));
            }
            JSONObject data = envelope.getJSONObject("data");
            if (data == null) {
                throw new HomeClientException(response.code(), "HOME_INTERNAL",
                        "home response missing data: " + route);
            }
            return data;
        } catch (ArtifactTooLargeException e) {
            // 本地限长断流：显式 413，不伪装成服务不可用；Python 侧
            // staging 残片随连接断开清理，不留半成品文件。
            throw new HomeClientException(413, "HOME_UPLOAD_TOO_LARGE", e.getMessage(), e);
        } catch (IOException e) {
            throw new HomeClientException(0, "HOME_UNAVAILABLE",
                    "home service unavailable: " + e.getMessage(), e);
        }
    }

    /** 流式登记本地限长标记：与网络 IOException 区分，映射 413。 */
    private static final class ArtifactTooLargeException extends IOException {
        ArtifactTooLargeException(String message) {
            super(message);
        }
    }

    private static void putIfPresent(JSONObject body, String key, Object value) {
        if (value != null && !(value instanceof String text && text.isBlank())) {
            body.put(key, value);
        }
    }

    private static List<String> strings(JSONArray array) {
        List<String> result = new ArrayList<>();
        if (array != null) {
            for (int i = 0; i < array.size(); i++) {
                result.add(array.getString(i));
            }
        }
        return result;
    }

    /** structuredPatch 原样透传为 Map 列表（hunk 结构由 Python 生成，Java 不解释）。 */
    private static List<Map<String, Object>> patch(JSONArray array) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (array != null) {
            for (int i = 0; i < array.size(); i++) {
                Object item = toPlain(array.get(i));
                if (item instanceof Map<?, ?> map) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    map.forEach((k, v) -> row.put(String.valueOf(k), v));
                    result.add(row);
                }
            }
        }
        return result;
    }

    private static Object toPlain(Object value) {
        if (value instanceof JSONObject object) {
            Map<String, Object> map = new LinkedHashMap<>();
            object.forEach((k, v) -> map.put(k, toPlain(v)));
            return map;
        }
        if (value instanceof JSONArray array) {
            List<Object> list = new ArrayList<>();
            for (int i = 0; i < array.size(); i++) {
                list.add(toPlain(array.get(i)));
            }
            return list;
        }
        return value;
    }

    private static Map<String, Object> details(JSONObject envelope) {
        Object plain = toPlain(envelope.getJSONObject("details"));
        if (plain instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((k, v) -> result.put(String.valueOf(k), v));
            return result;
        }
        return Map.of();
    }

    private JSONObject baseBody(String ownerId, String path, String cwd) {
        JSONObject body = new JSONObject();
        // owner 校验与 Python 一致：不合规直接报错，不降级乱拼路径。
        try {
            body.put("ownerId", WorkspaceService.requireValidOwnerId(ownerId));
        } catch (RuntimeException e) {
            throw new HomeClientException(400, "HOME_PATH_INVALID", e.getMessage(), e);
        }
        body.put("path", StringUtils.defaultString(path));
        if (StringUtils.isNotBlank(cwd)) {
            body.put("cwd", cwd);
        }
        return body;
    }

    private List<Entry> entries(JSONArray array) {
        List<Entry> result = new ArrayList<>();
        if (array == null) {
            return result;
        }
        for (int i = 0; i < array.size(); i++) {
            JSONObject item = array.getJSONObject(i);
            result.add(new Entry(
                    item.getString("name"), item.getString("path"), item.getString("type"),
                    item.getBooleanValue("isDir"), item.getLong("size"),
                    item.getLong("mtimeMs"), item.getLong("mtimeNs"),
                    item.getString("hash"), item.getLong("version"),
                    item.getBooleanValue("readonly"), item.getInteger("depth"),
                    item.getBoolean("hasChildren"), item.getInteger("childCount")));
        }
        return result;
    }

    private JSONObject post(String route, JSONObject body) {
        JSONObject data = postOrNullOn304(route, body);
        if (data == null) {
            throw new HomeClientException(304, "HOME_NOT_MODIFIED",
                    "unexpected 304 from " + route);
        }
        return data;
    }

    private JSONObject postOrNullOn304(String route, JSONObject body) {
        String base = baseUrl();
        if (StringUtils.isBlank(base)) {
            throw new HomeClientException(0, "HOME_UNAVAILABLE",
                    "cute-tool base url (codeInterpreterUrl) is not configured");
        }
        OkHttpClient client = sharedClient.newBuilder()
                .connectTimeout(10L, TimeUnit.SECONDS)
                .readTimeout(60L, TimeUnit.SECONDS)
                .writeTimeout(30L, TimeUnit.SECONDS)
                .callTimeout(90L, TimeUnit.SECONDS)
                .proxy(Proxy.NO_PROXY)
                .build();
        Request request = new Request.Builder()
                .url(normalizeBaseUrl(base) + route)
                .post(RequestBody.create(body.toJSONString(), JSON_MEDIA))
                .build();
        try (Response response = client.newCall(request).execute()) {
            if (response.code() == 304) {
                return null;
            }
            String text = readTextBody(response.body());
            JSONObject envelope = parseEnvelope(text, route, response.code());
            int code = envelope.getIntValue("code");
            if (!response.isSuccessful() || code != 200) {
                throw new HomeClientException(
                        code == 0 ? response.code() : code,
                        StringUtils.defaultIfBlank(envelope.getString("errorCode"), "HOME_INTERNAL"),
                        StringUtils.defaultIfBlank(envelope.getString("message"),
                                "home request failed: " + route),
                        details(envelope));
            }
            JSONObject data = envelope.getJSONObject("data");
            if (data == null) {
                throw new HomeClientException(response.code(), "HOME_INTERNAL",
                        "home response missing data: " + route);
            }
            return data;
        } catch (IOException e) {
            throw new HomeClientException(0, "HOME_UNAVAILABLE",
                    "home service unavailable: " + e.getMessage(), e);
        }
    }

    private JSONObject parseEnvelope(String text, String route, int httpCode) {
        try {
            JSONObject parsed = JSON.parseObject(text);
            if (parsed == null) {
                throw new IllegalArgumentException("empty body");
            }
            return parsed;
        } catch (RuntimeException e) {
            throw new HomeClientException(httpCode, "HOME_INTERNAL",
                    "invalid home response from " + route + ": " + StringUtils.abbreviate(text, 200), e);
        }
    }

    private String readTextBody(ResponseBody body) throws IOException {
        if (body == null) {
            return "";
        }
        byte[] bytes = body.bytes();
        if (bytes.length > MAX_RESPONSE_BYTES) {
            throw new IOException("home response too large: " + bytes.length);
        }
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    private String baseUrl() {
        if (StringUtils.isNotBlank(fixedBaseUrl)) {
            return fixedBaseUrl;
        }
        return cuteConfig == null ? null : cuteConfig.getCodeInterpreterUrl();
    }

    private static String normalizeBaseUrl(String baseUrl) {
        String normalized = StringUtils.trimToEmpty(baseUrl);
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }
}
