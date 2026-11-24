package org.wwz.ai.domain.agent.runtime.tool.state;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.TypeReference;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * skill_view 的跨轮已加载标记：key 是 skill 名或 {@code skill 名#文件路径}，value 是内容 hash。
 *
 * <p>只记 hash，不存技能正文；每个 Agent 各有一份。</p>
 */
@Slf4j
@Component
public class SkillViewLoadStateStore {

    static final String STORE_FILE_NAME = "skill-view-loaded.json";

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
            Map<String, String> skills = root.getObject("skills", new TypeReference<Map<String, String>>() {
            });
            if (skills == null || skills.isEmpty()) {
                return;
            }
            skills.forEach(agentContext::markLoadedSkillViewHash);
            log.info("{} hydrated skill-view load-state entries={}",
                    agentContext.getRequestId(), skills.size());
        } catch (Exception e) {
            log.warn("{} hydrate skill-view load-state failed, path={}",
                    agentContext.getRequestId(), storeFile, e);
        }
    }

    public void persist(AgentContext agentContext) {
        if (!hasStoreIdentity(agentContext)) {
            return;
        }
        Map<String, String> skills = agentContext.snapshotLoadedSkillViewKeys();
        if (skills == null || skills.isEmpty()) {
            // 空快照必须删掉旧 JSON，否则压缩 clear 之后下一轮 hydrate 会把状态读回来。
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
            root.put("version", 1);
            root.put("sessionId", agentContext.getSessionId());
            root.put("updatedAt", System.currentTimeMillis());
            root.put("skills", new LinkedHashMap<>(skills));
            Files.writeString(storeFile, root.toJSONString(), StandardCharsets.UTF_8);
            log.info("{} persisted skill-view load-state entries={} path={}",
                    agentContext.getRequestId(), skills.size(), storeFile);
        } catch (Exception e) {
            log.warn("{} persist skill-view load-state failed, path={}",
                    agentContext.getRequestId(), storeFile, e);
        }
    }

    public void clear(AgentContext agentContext) {
        if (agentContext == null) {
            return;
        }
        agentContext.clearLoadedSkillViewKeys();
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
                log.info("cleared skill-view load-state path={}", storeFile);
            }
        } catch (Exception e) {
            log.warn("clear skill-view load-state failed, path={}", storeFile, e);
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
}
