package org.wwz.ai.application.agent.stream;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.wwz.ai.application.agent.conversation.SessionProjectionService;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 会话内活投影索引。占用（ActiveRun）释放后，后台子 Agent 仍可通过投影发帧；
 * GET observe 按 lastEventSeq 回放全部活投影，不依赖父 run 占用槽。
 */
@Component
public class SessionProjectionRegistry {

    private static final Logger log = LoggerFactory.getLogger(SessionProjectionRegistry.class);

    /**
     * 延迟解析，避免 stream → conversation → eventBus → hub → follow → stream 的构造环。
     * 测试里直接 {@code new SessionProjectionRegistry()} 时该字段为空，属于预期。
     */
    @Autowired(required = false)
    private ObjectProvider<SessionProjectionService> conversationProjection;

    private final ConcurrentHashMap<String, CopyOnWriteArrayList<AgentStreamProjection>> bySession =
            new ConcurrentHashMap<>();

    public void register(String sessionId, AgentStreamProjection stream) {
        if (StringUtils.isBlank(sessionId) || stream == null) {
            return;
        }
        String key = sessionId.trim();
        bySession.compute(key, (ignored, streams) -> {
            CopyOnWriteArrayList<AgentStreamProjection> current =
                    streams == null ? new CopyOnWriteArrayList<>() : streams;
            current.addIfAbsent(stream);
            return current;
        });
        ensureConversationProjection(sessionId);
    }

    /**
     * run 一启动就让会话投影开始跟踪，客户端晚一点连上来也不会丢掉开头几帧。
     */
    private void ensureConversationProjection(String sessionId) {
        ObjectProvider<SessionProjectionService> provider = conversationProjection;
        if (provider == null) {
            return;
        }
        try {
            SessionProjectionService service = provider.getIfAvailable();
            if (service != null) {
                service.ensureLive(sessionId);
            }
        } catch (RuntimeException e) {
            // 投影是展示增强；失败不能影响 run 启动。
            log.warn("启动会话投影失败，run 继续执行: sessionId={}", sessionId, e);
        }
    }

    public void unregister(String sessionId, AgentStreamProjection stream) {
        unregister(sessionId, stream, () -> { });
    }

    public void unregister(String sessionId,
                           AgentStreamProjection stream,
                           Runnable onSessionIdle) {
        if (StringUtils.isBlank(sessionId) || stream == null) {
            return;
        }
        String key = sessionId.trim();
        bySession.compute(key, (ignored, streams) -> {
            if (streams == null) {
                onSessionIdle.run();
                return null;
            }
            streams.remove(stream);
            if (streams.isEmpty()) {
                onSessionIdle.run();
                return null;
            }
            return streams;
        });
    }

    public List<AgentStreamProjection> listLive(String sessionId) {
        if (StringUtils.isBlank(sessionId)) {
            return List.of();
        }
        String key = sessionId.trim();
        CopyOnWriteArrayList<AgentStreamProjection> streams = bySession.computeIfPresent(key, (ignored, current) -> {
            current.removeIf(stream -> stream == null || stream.isClosed());
            return current.isEmpty() ? null : current;
        });
        if (streams == null || streams.isEmpty()) {
            return List.of();
        }
        List<AgentStreamProjection> live = new ArrayList<>();
        for (AgentStreamProjection stream : streams) {
            if (stream != null && !stream.isClosed()) {
                live.add(stream);
            }
        }
        return live;
    }

    public boolean hasLive(String sessionId) {
        return !listLive(sessionId).isEmpty();
    }
}
