package org.wwz.ai.config;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.wwz.ai.application.agent.events.EventIngestApplicationService;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpRequest;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.events.EventIngestResult;
import org.wwz.ai.domain.agent.runtime.events.InboundEvent;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellInternalAuthSigner;
import org.wwz.ai.trigger.config.EventGatewayProperties;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 低频补投扫描：Python 回调是主通道，这里只负责把残留 pending 走同一个 ingest 内核补投。
 * <p>正常路径不会每 2 秒打日志；30 秒扫一次且仅在 DEBUG 级别记录。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ShellCompletionWatcher {

    private static final long POLL_INTERVAL_MS = 30_000L;
    private static final int PENDING_LIMIT = 100;

    private final CuteRuntimeDependencies dependencies;
    private final EventIngestApplicationService eventIngestService;
    private final EventGatewayProperties properties;

    /** cute-tool 全局共享密钥；与 Python 侧同一优先级：shared 优先、internal 回退。 */
    @Value("${cute.tool.shared-secret:}")
    private String cuteToolSharedSecret;

    private volatile boolean running = true;
    private Thread worker;

    @PostConstruct
    public void start() {
        worker = new Thread(this::loop, "shell-completion-sweep");
        worker.setDaemon(true);
        worker.start();
    }

    @PreDestroy
    public void stop() {
        running = false;
        if (worker != null) {
            worker.interrupt();
        }
    }

    private void loop() {
        while (running) {
            try {
                pollOnce();
            } catch (Exception e) {
                log.debug("shell completion sweep failed: {}", e.toString());
            }
            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void pollOnce() throws Exception {
        CuteConfig config = dependencies.getCuteConfig();
        if (config == null || StringUtils.isBlank(config.getCodeInterpreterUrl())
                || dependencies.getRemoteHttpPort() == null) {
            return;
        }
        String secret = StringUtils.isNotBlank(cuteToolSharedSecret)
                ? cuteToolSharedSecret.trim()
                : properties.getInternalSecret();
        if (StringUtils.isBlank(secret)) {
            log.debug("shell completion sweep skipped: internal secret is not configured");
            return;
        }
        String base = StringUtils.removeEnd(config.getCodeInterpreterUrl().trim(), "/");
        String pendingPath = "/v1/shell/completions/pending?limit=" + PENDING_LIMIT;
        String body = dependencies.getRemoteHttpPort().execute(
                RemoteHttpRequest.builder()
                        .method("GET")
                        .url(base + pendingPath)
                        .headers(signedHeaders(secret, "GET", pendingPath, ""))
                        .connectTimeoutSeconds(5L)
                        .readTimeoutSeconds(10L)
                        .callTimeoutSeconds(10L)
                        .build());
        JSONArray items = JSON.parseArray(StringUtils.defaultString(body));
        if (items == null || items.isEmpty()) {
            return;
        }
        log.debug("shell completion sweep found {} pending item(s)", items.size());
        for (int i = 0; i < items.size(); i++) {
            JSONObject item = items.getJSONObject(i);
            if (item == null) {
                continue;
            }
            int seq = item.getIntValue("seq");
            JSONObject envelope = item.getJSONObject("envelope");
            InboundEvent event = InboundEvent.fromJson(envelope);
            if (event == null) {
                continue;
            }
            EventIngestResult result = eventIngestService.ingest(event, InboundEvent.TRUST_INTERNAL);
            if (EventIngestResult.STATUS_ROUTED.equals(result.getStatus())
                    || EventIngestResult.STATUS_DUPLICATE.equals(result.getStatus())
                    || EventIngestResult.STATUS_IGNORED.equals(result.getStatus())) {
                ack(base, seq, secret);
            } else {
                log.debug("shell completion sweep seq={} status={} error={}",
                        seq, result.getStatus(), result.getErrorMessage());
            }
        }
    }

    private void ack(String base, int seq, String secret) {
        try {
            String path = "/v1/shell/completions/" + seq + "/ack";
            dependencies.getRemoteHttpPort().execute(
                    RemoteHttpRequest.builder()
                            .method("POST")
                            .url(base + path)
                            .headers(signedHeaders(secret, "POST", path, "{}"))
                            .body("{}")
                            .connectTimeoutSeconds(5L)
                            .readTimeoutSeconds(10L)
                            .callTimeoutSeconds(10L)
                            .build());
        } catch (Exception e) {
            log.debug("shell completion sweep ack failed seq={} error={}", seq, e.toString());
        }
    }

    private Map<String, String> signedHeaders(String secret, String method,
                                              String pathWithQuery, String body) {
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000L);
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String signature = ShellInternalAuthSigner.sign(
                secret, method, pathWithQuery, timestamp, nonce, body);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("X-Cute-Timestamp", timestamp);
        headers.put("X-Cute-Nonce", nonce);
        headers.put("X-Cute-Signature", signature);
        return headers;
    }
}
