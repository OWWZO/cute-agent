package org.wwz.ai.domain.agent.runtime.planmode;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.adapter.port.SessionStatePort;

import java.nio.file.Path;
import java.util.Optional;

/**
 * 会话计划（阶段3，5.11）：以 agent_restart_checkpoints kind=plan 为准，不落磁盘
 * {@code .cute/plan.md}。RELATIVE_PLAN_PATH 只保留作模型可见的逻辑
 * 提示路径与 plan mode 唯一可写判定，不再对应真实文件。
 */
@Slf4j
@Component
public class PlanArtifactStore {

    public static final String RELATIVE_PLAN_PATH = ".cute/plan.md";

    /**
     * 模型给的路径是否指向逻辑计划文件。计划正文唯一真相是 DB
     * agent_restart_checkpoints(kind=plan)：workspace_write/read/edit 命中此路径
     * 一律走本 store，不落 Home 文件（删双真相的另一真相）。
     */
    public static boolean isPlanPath(String rawPath) {
        if (rawPath == null) {
            return false;
        }
        String p = rawPath.trim().replace('\\', '/');
        while (p.startsWith("./")) {
            p = p.substring(2);
        }
        return RELATIVE_PLAN_PATH.equals(p)
                || ("workspace/" + RELATIVE_PLAN_PATH).equals(p);
    }

    @Autowired(required = false)
    private SessionStatePort sessionStatePort;

    public PlanArtifactStore() {
    }

    public PlanArtifactStore(SessionStatePort sessionStatePort) {
        this.sessionStatePort = sessionStatePort;
    }

    /** 逻辑计划路径（非磁盘）；未装配状态端口时返回 null 表示不可用。 */
    public Path resolvePlanPath(String sessionId) {
        if (sessionStatePort == null || StringUtils.isBlank(sessionId)) {
            return null;
        }
        return Path.of(RELATIVE_PLAN_PATH);
    }

    public Optional<String> writePlan(String sessionId, String content) {
        if (sessionStatePort == null || StringUtils.isBlank(sessionId)) {
            return Optional.empty();
        }
        try {
            JSONObject root = new JSONObject(true);
            root.put("content", content == null ? "" : content);
            root.put("updatedAt", System.currentTimeMillis());
            sessionStatePort.upsert(sessionId, SessionStatePort.KIND_PLAN,
                    root.toJSONString());
            return Optional.of(RELATIVE_PLAN_PATH);
        } catch (Exception e) {
            log.warn("write plan failed, sessionId={}", sessionId, e);
            return Optional.empty();
        }
    }

    public Optional<String> readPlan(String sessionId) {
        if (sessionStatePort == null || StringUtils.isBlank(sessionId)) {
            return Optional.empty();
        }
        try {
            String json = sessionStatePort.load(sessionId, SessionStatePort.KIND_PLAN);
            if (StringUtils.isBlank(json)) {
                return Optional.empty();
            }
            JSONObject root = JSON.parseObject(json);
            String content = root == null ? null : root.getString("content");
            return content == null ? Optional.empty() : Optional.of(content);
        } catch (Exception e) {
            log.warn("read plan failed, sessionId={}", sessionId, e);
            return Optional.empty();
        }
    }
}
