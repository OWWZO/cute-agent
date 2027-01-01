package org.wwz.ai.infrastructure.adapter.repository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Repository;
import org.wwz.ai.domain.agent.adapter.port.SessionStatePort;
import org.wwz.ai.infrastructure.dao.cute.ISessionStateDao;
import org.wwz.ai.infrastructure.dao.cute.po.SessionStatePO;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@link SessionStatePort} 的 MyBatis 实现（agent_restart_checkpoints 表）。
 * 迁移未执行时容错回退空状态（状态丢了只是多读一次文件），
 * 不拖垮会话装配；写失败只记日志。
 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class SessionStateRepository implements SessionStatePort {

    private final ISessionStateDao dao;

    @Override
    public Map<String, String> loadAll(String sessionId) {
        Map<String, String> result = new LinkedHashMap<>();
        if (StringUtils.isBlank(sessionId)) {
            return result;
        }
        try {
            for (SessionStatePO row : dao.selectBySessionId(sessionId)) {
                result.put(row.getKind(), row.getPayloadJson());
            }
        } catch (RuntimeException e) {
            log.warn("load agent_restart_checkpoints failed, sessionId={}", sessionId, e);
        }
        return result;
    }

    @Override
    public String load(String sessionId, String kind) {
        return loadAll(sessionId).get(kind);
    }

    @Override
    public void upsert(String sessionId, String kind, String payloadJson) {
        if (StringUtils.isAnyBlank(sessionId, kind) || payloadJson == null) {
            return;
        }
        try {
            SessionStatePO row = new SessionStatePO();
            row.setSessionId(sessionId);
            row.setKind(kind);
            row.setPayloadJson(payloadJson);
            dao.upsert(row);
        } catch (RuntimeException e) {
            log.warn("upsert agent_restart_checkpoints failed, sessionId={}, kind={}", sessionId, kind, e);
        }
    }

    @Override
    public void delete(String sessionId, String kind) {
        if (StringUtils.isAnyBlank(sessionId, kind)) {
            return;
        }
        try {
            dao.deleteOne(sessionId, kind);
        } catch (RuntimeException e) {
            log.warn("delete agent_restart_checkpoints failed, sessionId={}, kind={}", sessionId, kind, e);
        }
    }
}
