package org.wwz.ai.domain.agent.runtime.tool.workspace;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.TypeReference;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.adapter.port.SessionStatePort;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 跨轮已读状态（阶段3，5.11）：进 agent_restart_checkpoints（kind=workspace_read），
 * 不落磁盘 JSON。路径以 Home 相对 homePath 为身份（absolutePath 字段
 * 在 Home 语义下即 homePath）；新鲜度仍比对 fileVersion/contentHash，
 * 文件改过即失效、未变命中。
 */
@Slf4j
@Component
public class WorkspaceReadStateStore {

    private static final int STORE_VERSION = 2;

    @Autowired(required = false)
    private SessionStatePort sessionStatePort;

    public WorkspaceReadStateStore() {
    }

    public WorkspaceReadStateStore(SessionStatePort sessionStatePort) {
        this.sessionStatePort = sessionStatePort;
    }

    private SessionStatePort port(AgentContext ctx) {
        if (sessionStatePort != null) {
            return sessionStatePort;
        }
        return ctx == null ? null : ctx.sessionStatePort();
    }

    public void hydrate(AgentContext agentContext) {
        SessionStatePort port = port(agentContext);
        if (port == null || agentContext == null
                || StringUtils.isBlank(agentContext.getSessionId())) {
            return;
        }
        hydrate(agentContext, port.load(agentContext.getSessionId(),
                SessionStatePort.KIND_WORKSPACE_READ));
    }

    public void hydrate(AgentContext agentContext, String json) {
        if (agentContext == null || StringUtils.isBlank(json)) {
            return;
        }
        try {
            JSONObject root = JSON.parseObject(json);
            if (root == null) {
                return;
            }
            Integer version = root.getInteger("version");
            if (version == null || version < STORE_VERSION) {
                return;
            }
            Map<String, PersistedEntry> files = root.getObject("files",
                    new TypeReference<Map<String, PersistedEntry>>() {
                    });
            if (files == null || files.isEmpty()) {
                return;
            }
            int loaded = 0;
            for (Map.Entry<String, PersistedEntry> entry : files.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) {
                    continue;
                }
                PersistedEntry pe = entry.getValue();
                String homePath = StringUtils.defaultIfBlank(pe.homePath, pe.absolutePath);
                if (StringUtils.isBlank(homePath)) {
                    continue;
                }
                agentContext.markWorkspaceFileRead(WorkspaceFileReadState.builder()
                        .absolutePath(homePath)
                        .offset(pe.offset).limit(pe.limit)
                        .mtimeMs(pe.mtimeMs).sizeBytes(pe.sizeBytes)
                        .revisionId(pe.revisionId).fileVersion(pe.fileVersion)
                        .contentHash(pe.contentHash).fileHash(pe.fileHash)
                        .partialView(pe.partialView)
                        .truncatedByTokenCap(pe.truncatedByTokenCap)
                        .sourceTool(StringUtils.defaultIfBlank(pe.sourceTool, "Read"))
                        .readAt(pe.readAt > 0 ? pe.readAt : System.currentTimeMillis())
                        .build());
                loaded++;
            }
            log.info("{} hydrated workspace read-state entries={}",
                    agentContext.getRequestId(), loaded);
        } catch (Exception e) {
            log.warn("{} hydrate workspace read-state failed",
                    agentContext.getRequestId(), e);
        }
    }

    public void clear(AgentContext agentContext) {
        if (agentContext == null) {
            return;
        }
        agentContext.clearWorkspaceReadState();
        SessionStatePort port = port(agentContext);
        if (port != null && StringUtils.isNotBlank(agentContext.getSessionId())) {
            port.delete(agentContext.getSessionId(), SessionStatePort.KIND_WORKSPACE_READ);
        }
    }

    /** 兼容旧签名：workspaceRoot 已不用，状态只按 sessionId 进库。 */
    public void clearPersisted(String workspaceRoot, String sessionId) {
        if (sessionStatePort != null && StringUtils.isNotBlank(sessionId)) {
            sessionStatePort.delete(sessionId, SessionStatePort.KIND_WORKSPACE_READ);
        }
    }

    public void persist(AgentContext agentContext) {
        SessionStatePort port = port(agentContext);
        if (port == null || agentContext == null
                || StringUtils.isBlank(agentContext.getSessionId())) {
            return;
        }
        Map<String, WorkspaceFileReadState> states = agentContext.snapshotWorkspaceReadState();
        if (states == null || states.isEmpty()) {
            port.delete(agentContext.getSessionId(), SessionStatePort.KIND_WORKSPACE_READ);
            return;
        }
        try {
            Map<String, PersistedEntry> files = new LinkedHashMap<>();
            for (Map.Entry<String, WorkspaceFileReadState> entry : states.entrySet()) {
                WorkspaceFileReadState state = entry.getValue();
                if (state == null || StringUtils.isBlank(entry.getKey())) {
                    continue;
                }
                PersistedEntry persisted = new PersistedEntry();
                persisted.homePath = state.getAbsolutePath();
                persisted.absolutePath = state.getAbsolutePath();
                persisted.offset = state.getOffset();
                persisted.limit = state.getLimit();
                persisted.mtimeMs = state.getMtimeMs();
                persisted.sizeBytes = state.getSizeBytes();
                persisted.revisionId = state.getRevisionId();
                persisted.fileVersion = state.getFileVersion();
                persisted.contentHash = state.getContentHash();
                persisted.fileHash = state.getFileHash();
                persisted.partialView = state.isPartialView();
                persisted.truncatedByTokenCap = state.isTruncatedByTokenCap();
                persisted.sourceTool = state.getSourceTool();
                persisted.readAt = state.getReadAt();
                files.put(state.stateKey(), persisted);
            }
            JSONObject root = new JSONObject(true);
            root.put("version", STORE_VERSION);
            root.put("sessionId", agentContext.getSessionId());
            root.put("updatedAt", System.currentTimeMillis());
            root.put("files", files);
            port.upsert(agentContext.getSessionId(),
                    SessionStatePort.KIND_WORKSPACE_READ, root.toJSONString());
            log.info("{} persisted workspace read-state entries={}",
                    agentContext.getRequestId(), files.size());
        } catch (Exception e) {
            log.warn("{} persist workspace read-state failed",
                    agentContext.getRequestId(), e);
        }
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            java.security.MessageDigest digest =
                    java.security.MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(
                    digest.digest(bytes == null ? new byte[0] : bytes));
        } catch (Exception e) {
            return "";
        }
    }

    public static String sha256Hex(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(StringUtils.defaultString(content)
                    .getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** 仅序列化元数据；homePath 为 Home 相对路径。 */
    public static class PersistedEntry {
        public String homePath;
        public String absolutePath;
        public Long offset;
        public Long limit;
        public long mtimeMs;
        public long sizeBytes;
        public String revisionId;
        public Long fileVersion;
        public String contentHash;
        public String fileHash;
        public boolean partialView;
        public boolean truncatedByTokenCap;
        public String sourceTool;
        public long readAt;

        public PersistedEntry() {
        }
    }
}
