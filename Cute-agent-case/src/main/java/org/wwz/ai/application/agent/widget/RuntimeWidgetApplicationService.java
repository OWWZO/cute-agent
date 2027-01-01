package org.wwz.ai.application.agent.widget;

import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.widget.IRuntimeWidgetRepository;
import org.wwz.ai.domain.agent.widget.RuntimeWidget;

import java.util.List;

/**
 * widget 状态用例（spec 034 第 5 批）：expectedVersion=0 表示新建，
 * 否则按版本 CAS 更新；版本冲突抛 {@link WidgetVersionConflictException}，
 * 前端据此重新拉取而不是覆盖他人状态。
 */
@Service
public class RuntimeWidgetApplicationService {

    public static class WidgetVersionConflictException extends RuntimeException {
        public WidgetVersionConflictException(String widgetId) {
            super("widget 状态版本冲突，请重新拉取: " + widgetId);
        }
    }

    private final IRuntimeWidgetRepository repository;

    public RuntimeWidgetApplicationService(IRuntimeWidgetRepository repository) {
        this.repository = repository;
    }

    public List<RuntimeWidget> list(String ownerUserId, String sessionId) {
        requireText(ownerUserId, "ownerUserId");
        requireText(sessionId, "sessionId");
        return repository.listBySession(ownerUserId, sessionId);
    }

    public RuntimeWidget upsert(String ownerUserId, String sessionId, String widgetId,
                                String messageId, String kind, String dataJson,
                                String stateJson, int expectedVersion) {
        requireText(ownerUserId, "ownerUserId");
        requireText(sessionId, "sessionId");
        requireText(widgetId, "widgetId");
        if (expectedVersion < 0) {
            throw new IllegalArgumentException("expectedVersion 不能为负");
        }
        if (expectedVersion == 0) {
            RuntimeWidget existing = repository.find(ownerUserId, sessionId, widgetId);
            if (existing != null) {
                throw new WidgetVersionConflictException(widgetId);
            }
            requireText(kind, "kind");
            repository.insert(RuntimeWidget.builder()
                    .widgetId(widgetId)
                    .ownerUserId(ownerUserId)
                    .sessionId(sessionId)
                    .messageId(messageId)
                    .kind(kind)
                    .dataJson(dataJson)
                    .stateJson(stateJson)
                    .stateVersion(1)
                    .build());
        } else {
            int updated = repository.updateStateCas(ownerUserId, sessionId, widgetId,
                    dataJson, stateJson, expectedVersion);
            if (updated <= 0) {
                throw new WidgetVersionConflictException(widgetId);
            }
        }
        return repository.find(ownerUserId, sessionId, widgetId);
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
    }
}
