package org.wwz.ai.domain.agent.runtime.tool.workspace;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.TypeReference;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.state.AgentStatePaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 跨轮轻量 readState 持久化（每个 Agent 一份 JSON，不进 MySQL、不存全文）。
 * 用于别重复读 / 允许直接 edit。
 */
@Slf4j
@Component
public class WorkspaceReadStateStore {

    private static final String STORE_FILE_NAME = "read-state.json";
    private static final int STORE_VERSION = 2;

    public void hydrate(AgentContext agentContext) {
        if (!hasStoreIdentity(agentContext)) {
            return;
        }
        Path storeFile = storeFile(agentContext);
        if (!Files.isRegularFile(storeFile)) {
            return;
        }
        try {
            String json = Files.readString(storeFile, StandardCharsets.UTF_8);
            if (StringUtils.isBlank(json)) {
                return;
            }
            JSONObject root = JSON.parseObject(json);
            if (root == null) {
                return;
            }
            Integer version = root.getInteger("version");
            // v1 只有 startLine/lineCount，无法判断是否 partial view，不能作为可写基线。
            if (version == null || version < STORE_VERSION) {
                return;
            }
            Map<String, PersistedEntry> files = root.getObject("files", new TypeReference<Map<String, PersistedEntry>>() {
            });
            if (files == null || files.isEmpty()) {
                return;
            }
            int loaded = 0;
            // 只恢复 mtime、读取范围和 hash，不把文件正文写入跨轮状态，避免状态文件变成第二份内容存储。
            for (Map.Entry<String, PersistedEntry> entry : files.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) {
                    continue;
                }
                PersistedEntry pe = entry.getValue();
                if (StringUtils.isBlank(pe.absolutePath)) {
                    continue;
                }
                agentContext.markWorkspaceFileRead(WorkspaceFileReadState.builder()
                        .absolutePath(pe.absolutePath)
                        .offset(pe.offset)
                        .limit(pe.limit)
                        .mtimeMs(pe.mtimeMs)
                        .sizeBytes(pe.sizeBytes)
                        .revisionId(pe.revisionId)
                        .fileVersion(pe.fileVersion)
                        .contentHash(pe.contentHash)
                        .partialView(pe.partialView)
                        .truncatedByTokenCap(pe.truncatedByTokenCap)
                        .sourceTool(StringUtils.defaultIfBlank(pe.sourceTool, "Read"))
                        .readAt(pe.readAt > 0 ? pe.readAt : System.currentTimeMillis())
                        .build());
                loaded++;
            }
            log.info("{} hydrated workspace read-state entries={}", agentContext.getRequestId(), loaded);
        } catch (Exception e) {
            log.warn("{} hydrate workspace read-state failed, path={}",
                    agentContext.getRequestId(), storeFile, e);
        }
    }

    /**
     * 压缩成功后清空内存 + 落盘状态（对齐 cc-haha：compact 后 clear readFileState）。
     * 只清当前 Agent 自己那份，不影响同工作区的其他 Agent。
     */
    public void clear(AgentContext agentContext) {
        if (agentContext == null) {
            return;
        }
        agentContext.clearWorkspaceReadState();
        clearPersisted(agentContext.getWorkspaceRoot(), agentContext.getSessionId());
    }

    /** 删除指定 Agent 的 read-state.json（pre-run 压缩时尚无 AgentContext）。 */
    public void clearPersisted(String workspaceRoot, String sessionId) {
        Path storeFile = storeFile(workspaceRoot, sessionId);
        if (storeFile == null) {
            return;
        }
        try {
            if (Files.deleteIfExists(storeFile)) {
                log.info("cleared workspace read-state path={}", storeFile);
            }
        } catch (Exception e) {
            log.warn("clear workspace read-state failed, path={}", storeFile, e);
        }
    }

    public void persist(AgentContext agentContext) {
        if (!hasStoreIdentity(agentContext)) {
            return;
        }
        Map<String, WorkspaceFileReadState> states = agentContext.snapshotWorkspaceReadState();
        if (states == null || states.isEmpty()) {
            // 空快照必须删掉旧 JSON，否则下一轮 hydrate 会把已 clear 的状态读回来。
            clearPersisted(agentContext.getWorkspaceRoot(), agentContext.getSessionId());
            return;
        }
        Path storeFile = storeFile(agentContext);
        try {
            Path parent = storeFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Map<String, PersistedEntry> files = new LinkedHashMap<>();
            // snapshot 是当前 AgentContext 的只读快照，序列化期间不依赖后续工具调用的瞬时变化。
            for (Map.Entry<String, WorkspaceFileReadState> entry : states.entrySet()) {
                WorkspaceFileReadState state = entry.getValue();
                if (state == null || StringUtils.isBlank(entry.getKey())) {
                    continue;
                }
                PersistedEntry persisted = new PersistedEntry();
                persisted.absolutePath = state.getAbsolutePath();
                persisted.offset = state.getOffset();
                persisted.limit = state.getLimit();
                persisted.mtimeMs = state.getMtimeMs();
                persisted.sizeBytes = state.getSizeBytes();
                persisted.revisionId = state.getRevisionId();
                persisted.fileVersion = state.getFileVersion();
                persisted.contentHash = state.getContentHash();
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
            // read-state 落在该 Agent 自己的状态目录，跟随会话目录生命周期，不进入 Execution Ledger 或 MySQL。
            Files.writeString(storeFile, root.toJSONString(), StandardCharsets.UTF_8);
            log.info("{} persisted workspace read-state entries={} path={}",
                    agentContext.getRequestId(), files.size(), storeFile);
        } catch (Exception e) {
            log.warn("{} persist workspace read-state failed, path={}",
                    agentContext.getRequestId(), storeFile, e);
        }
    }

    public static String sha256Hex(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(StringUtils.defaultString(content).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private Path storeFile(AgentContext agentContext) {
        return storeFile(agentContext.getWorkspaceRoot(), agentContext.getSessionId());
    }

    private Path storeFile(String workspaceRoot, String sessionId) {
        Path dir = AgentStatePaths.agentStateDir(workspaceRoot, sessionId);
        return dir == null ? null : dir.resolve(STORE_FILE_NAME);
    }

    private boolean hasStoreIdentity(AgentContext agentContext) {
        return agentContext != null
                && StringUtils.isNotBlank(agentContext.getWorkspaceRoot())
                && StringUtils.isNotBlank(agentContext.getSessionId());
    }

    /**
     * 仅序列化元数据。
     */
    public static class PersistedEntry {
        public String absolutePath;
        public Long offset;
        public Long limit;
        public long mtimeMs;
        public long sizeBytes;
        public String revisionId;
        public Long fileVersion;
        public String contentHash;
        public boolean partialView;
        public boolean truncatedByTokenCap;
        public String sourceTool;
        public long readAt;

        public PersistedEntry() {
        }
    }
}
