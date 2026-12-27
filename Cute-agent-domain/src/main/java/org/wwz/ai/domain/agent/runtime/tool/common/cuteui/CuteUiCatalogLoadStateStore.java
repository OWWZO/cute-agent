package org.wwz.ai.domain.agent.runtime.tool.common.cuteui;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.state.AgentStatePaths;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadStateStore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * cute-ui 组件目录的跨轮已加载标记。
 *
 * <p>只保存目录内容 hash 与时间戳，不保存目录正文；每个 Agent 各有一份。</p>
 */
@Slf4j
@Component
public class CuteUiCatalogLoadStateStore {

    public static final String STORE_FILE_NAME = "openui-catalog-loaded.json";

    public void hydrate(AgentContext agentContext) {
        if (agentContext == null || StringUtils.isNotBlank(agentContext.getLoadedCuteUiCatalogVersion())
                || !hasStoreIdentity(agentContext)) {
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
            String version = root.getString("version");
            if (StringUtils.isNotBlank(version)) {
                agentContext.setLoadedCuteUiCatalogVersion(version);
            }
        } catch (Exception e) {
            log.warn("{} hydrate cute-ui catalog load-state failed, path={}",
                    agentContext.getRequestId(), storeFile, e);
        }
    }

    public void persist(AgentContext agentContext, String version) {
        if (agentContext == null || !hasStoreIdentity(agentContext)) {
            return;
        }
        if (StringUtils.isBlank(version)) {
            // 空快照必须删掉旧 JSON，否则下一轮 hydrate 会把上一轮的状态读回来。
            clearPersisted(agentContext.getWorkspaceRoot(), agentContext.getSessionId());
            return;
        }
        Path storeFile = storeFile(agentContext);
        try {
            Path parent = storeFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            JSONObject root = new JSONObject(true);
            root.put("version", version);
            root.put("loadedAt", System.currentTimeMillis());
            Files.writeString(storeFile, root.toJSONString(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("{} persist cute-ui catalog load-state failed, path={}",
                    agentContext.getRequestId(), storeFile, e);
        }
    }

    /**
     * 清当前 context 的内存标记，并删除当前 Agent 自己的 sidecar。
     */
    public void clear(AgentContext agentContext) {
        if (agentContext == null) {
            return;
        }
        agentContext.setLoadedCuteUiCatalogVersion(null);
        clearPersisted(agentContext.getWorkspaceRoot(), agentContext.getSessionId());
    }

    /** 压缩发生在 pre-run、尚无 AgentContext 时，按 (workspaceRoot, sessionId) 删除 sidecar。 */
    public void clearPersisted(String workspaceRoot, String sessionId) {
        Path storeFile = storeFile(workspaceRoot, sessionId);
        if (storeFile == null) {
            return;
        }
        try {
            if (Files.deleteIfExists(storeFile)) {
                log.info("cleared cute-ui catalog load-state path={}", storeFile);
            }
        } catch (Exception e) {
            log.warn("clear cute-ui catalog load-state failed, path={}", storeFile, e);
        }
    }

    public static String versionOf(String catalog) {
        return WorkspaceReadStateStore.sha256Hex(catalog);
    }

    private Path storeFile(AgentContext agentContext) {
        return storeFile(agentContext.getWorkspaceRoot(), agentContext.getSessionId());
    }

    private Path storeFile(String workspaceRoot, String sessionId) {
        Path dir = AgentStatePaths.agentStateDir(workspaceRoot, sessionId);
        return dir == null ? null : dir.resolve(STORE_FILE_NAME);
    }

    private boolean hasStoreIdentity(AgentContext agentContext) {
        return StringUtils.isNotBlank(agentContext.getWorkspaceRoot())
                && StringUtils.isNotBlank(agentContext.getSessionId());
    }
}
