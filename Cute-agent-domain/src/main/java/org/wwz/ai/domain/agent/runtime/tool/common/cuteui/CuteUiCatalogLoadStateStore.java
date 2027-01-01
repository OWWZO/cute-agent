package org.wwz.ai.domain.agent.runtime.tool.common.cuteui;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.adapter.port.SessionStatePort;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadStateStore;

/** cute-ui 目录跨轮已加载标记（阶段3）：agent_restart_checkpoints kind=cuteui_catalog，只记 hash。 */
@Slf4j
@Component
public class CuteUiCatalogLoadStateStore {

    @Autowired(required = false)
    private SessionStatePort sessionStatePort;

    public CuteUiCatalogLoadStateStore() {
    }

    public CuteUiCatalogLoadStateStore(SessionStatePort sessionStatePort) {
        this.sessionStatePort = sessionStatePort;
    }

    private SessionStatePort port(AgentContext ctx) {
        return sessionStatePort != null ? sessionStatePort
                : (ctx == null ? null : ctx.sessionStatePort());
    }

    public void hydrate(AgentContext agentContext) {
        if (agentContext == null
                || StringUtils.isNotBlank(agentContext.getLoadedCuteUiCatalogVersion())) {
            return;
        }
        SessionStatePort port = port(agentContext);
        if (port == null || StringUtils.isBlank(agentContext.getSessionId())) {
            return;
        }
        hydrate(agentContext, port.load(agentContext.getSessionId(),
                SessionStatePort.KIND_CUTEUI_CATALOG));
    }

    public void hydrate(AgentContext agentContext, String json) {
        if (agentContext == null || StringUtils.isBlank(json)
                || StringUtils.isNotBlank(agentContext.getLoadedCuteUiCatalogVersion())) {
            return;
        }
        try {
            JSONObject root = JSON.parseObject(json);
            String version = root == null ? null : root.getString("version");
            if (StringUtils.isNotBlank(version)) {
                agentContext.setLoadedCuteUiCatalogVersion(version);
            }
        } catch (Exception e) {
            log.warn("{} hydrate cute-ui catalog load-state failed",
                    agentContext.getRequestId(), e);
        }
    }

    public void persist(AgentContext agentContext, String version) {
        SessionStatePort port = port(agentContext);
        if (port == null || agentContext == null
                || StringUtils.isBlank(agentContext.getSessionId())) {
            return;
        }
        if (StringUtils.isBlank(version)) {
            port.delete(agentContext.getSessionId(), SessionStatePort.KIND_CUTEUI_CATALOG);
            return;
        }
        JSONObject root = new JSONObject(true);
        root.put("version", version);
        root.put("loadedAt", System.currentTimeMillis());
        port.upsert(agentContext.getSessionId(), SessionStatePort.KIND_CUTEUI_CATALOG,
                root.toJSONString());
    }

    public void clear(AgentContext agentContext) {
        if (agentContext == null) {
            return;
        }
        agentContext.setLoadedCuteUiCatalogVersion(null);
        SessionStatePort port = port(agentContext);
        if (port != null && StringUtils.isNotBlank(agentContext.getSessionId())) {
            port.delete(agentContext.getSessionId(), SessionStatePort.KIND_CUTEUI_CATALOG);
        }
    }

    public void clearPersisted(String workspaceRoot, String sessionId) {
        if (sessionStatePort != null && StringUtils.isNotBlank(sessionId)) {
            sessionStatePort.delete(sessionId, SessionStatePort.KIND_CUTEUI_CATALOG);
        }
    }

    public static String versionOf(String catalog) {
        return WorkspaceReadStateStore.sha256Hex(catalog);
    }
}
