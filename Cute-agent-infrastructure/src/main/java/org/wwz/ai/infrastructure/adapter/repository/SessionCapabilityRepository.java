package org.wwz.ai.infrastructure.adapter.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.wwz.ai.domain.agent.adapter.repository.ISessionCapabilityRepository;
import org.wwz.ai.infrastructure.dao.IAiAgentSessionCapabilityDao;
import org.wwz.ai.infrastructure.dao.po.AiAgentSessionCapability;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Repository
@RequiredArgsConstructor
public class SessionCapabilityRepository implements ISessionCapabilityRepository {

    private static final int ENABLED = 1;

    private final IAiAgentSessionCapabilityDao dao;

    @Override
    public Map<String, Map<String, Boolean>> findOverrides(String sessionId) {
        Map<String, Map<String, Boolean>> root = new HashMap<>();
        if (sessionId == null || sessionId.isBlank()) {
            return root;
        }
        List<AiAgentSessionCapability> rows = dao.listBySessionId(sessionId);
        if (rows == null) {
            return root;
        }
        for (AiAgentSessionCapability row : rows) {
            if (row == null || row.getKind() == null || row.getRefId() == null) {
                continue;
            }
            root.computeIfAbsent(row.getKind(), k -> new HashMap<>())
                    .put(row.getRefId(), isEnabled(row.getEnabled()));
        }
        return root;
    }

    @Override
    public void upsert(String sessionId, String kind, String refId, boolean enabled) {
        dao.upsert(AiAgentSessionCapability.builder()
                .sessionId(sessionId)
                .kind(kind)
                .refId(refId)
                .enabled(enabled ? 1 : 0)
                .build());
        // 覆盖面快照钉进 volatile pins：装配与诊断读最近一次覆盖全貌，
        // 权威仍在 agent_capabilities，pin 过期不影响判定。
        dao.upsertPin(sessionId, "capability_overrides", overridesJson(sessionId));
    }

    private String overridesJson(String sessionId) {
        Map<String, Map<String, Boolean>> overrides = findOverrides(sessionId);
        StringBuilder json = new StringBuilder("{");
        boolean firstKind = true;
        for (Map.Entry<String, Map<String, Boolean>> kind : overrides.entrySet()) {
            if (!firstKind) {
                json.append(',');
            }
            firstKind = false;
            json.append('"').append(escape(kind.getKey())).append("\":{");
            boolean firstRef = true;
            for (Map.Entry<String, Boolean> ref : kind.getValue().entrySet()) {
                if (!firstRef) {
                    json.append(',');
                }
                firstRef = false;
                json.append('"').append(escape(ref.getKey())).append("\":")
                        .append(Boolean.TRUE.equals(ref.getValue()));
            }
            json.append('}');
        }
        return json.append('}').toString();
    }

    private static String escape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    @Override
    public List<SessionCapabilityRow> listBySession(String sessionId) {
        List<AiAgentSessionCapability> rows = dao.listBySessionId(sessionId);
        if (rows == null) {
            return List.of();
        }
        return rows.stream()
                .map(r -> new SessionCapabilityRow(
                        r.getKind(),
                        r.getRefId(),
                        isEnabled(r.getEnabled())))
                .toList();
    }

    private static boolean isEnabled(Integer enabled) {
        return enabled != null && enabled == ENABLED;
    }
}
