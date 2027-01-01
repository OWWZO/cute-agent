package org.wwz.ai.domain.agent.runtime.tool.state;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.TypeReference;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.adapter.port.SessionStatePort;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;

import java.util.LinkedHashMap;
import java.util.Map;

/** skill_view 跨轮已加载标记（阶段3）：agent_restart_checkpoints kind=skill_view，只记 hash。 */
@Slf4j
@Component
public class SkillViewLoadStateStore {

    @Autowired(required = false)
    private SessionStatePort sessionStatePort;

    public SkillViewLoadStateStore() {
    }

    public SkillViewLoadStateStore(SessionStatePort sessionStatePort) {
        this.sessionStatePort = sessionStatePort;
    }

    private SessionStatePort port(AgentContext ctx) {
        return sessionStatePort != null ? sessionStatePort
                : (ctx == null ? null : ctx.sessionStatePort());
    }

    public void hydrate(AgentContext agentContext) {
        SessionStatePort port = port(agentContext);
        if (port == null || agentContext == null
                || StringUtils.isBlank(agentContext.getSessionId())) {
            return;
        }
        hydrate(agentContext, port.load(agentContext.getSessionId(),
                SessionStatePort.KIND_SKILL_VIEW));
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
            Map<String, String> skills = root.getObject("skills",
                    new TypeReference<Map<String, String>>() {
                    });
            if (skills == null || skills.isEmpty()) {
                return;
            }
            skills.forEach(agentContext::markLoadedSkillViewHash);
        } catch (Exception e) {
            log.warn("{} hydrate skill-view load-state failed",
                    agentContext.getRequestId(), e);
        }
    }

    public void persist(AgentContext agentContext) {
        SessionStatePort port = port(agentContext);
        if (port == null || agentContext == null
                || StringUtils.isBlank(agentContext.getSessionId())) {
            return;
        }
        Map<String, String> skills = agentContext.snapshotLoadedSkillViewKeys();
        if (skills == null || skills.isEmpty()) {
            port.delete(agentContext.getSessionId(), SessionStatePort.KIND_SKILL_VIEW);
            return;
        }
        JSONObject root = new JSONObject(true);
        root.put("version", 1);
        root.put("sessionId", agentContext.getSessionId());
        root.put("updatedAt", System.currentTimeMillis());
        root.put("skills", new LinkedHashMap<>(skills));
        port.upsert(agentContext.getSessionId(), SessionStatePort.KIND_SKILL_VIEW,
                root.toJSONString());
    }

    public void clear(AgentContext agentContext) {
        if (agentContext == null) {
            return;
        }
        agentContext.clearLoadedSkillViewKeys();
        SessionStatePort port = port(agentContext);
        if (port != null && StringUtils.isNotBlank(agentContext.getSessionId())) {
            port.delete(agentContext.getSessionId(), SessionStatePort.KIND_SKILL_VIEW);
        }
    }

    public void clearPersisted(String workspaceRoot, String sessionId) {
        if (sessionStatePort != null && StringUtils.isNotBlank(sessionId)) {
            sessionStatePort.delete(sessionId, SessionStatePort.KIND_SKILL_VIEW);
        }
    }
}
