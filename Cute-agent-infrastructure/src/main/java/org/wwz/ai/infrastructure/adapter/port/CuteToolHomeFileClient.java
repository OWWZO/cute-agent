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
import java.util.List;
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
                    item.getBooleanValue("readonly"), item.getInteger("depth")));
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
                                "home request failed: " + route));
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
