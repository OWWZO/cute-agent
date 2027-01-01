package org.wwz.ai.infrastructure.adapter.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.wwz.ai.domain.agent.widget.IRuntimeWidgetRepository;
import org.wwz.ai.domain.agent.widget.RuntimeWidget;
import org.wwz.ai.infrastructure.dao.cute.IRuntimeWidgetDao;

import java.util.List;

/** {@link IRuntimeWidgetRepository} 的 MyBatis 实现（runtime_widgets 表）。 */
@Repository
@RequiredArgsConstructor
public class RuntimeWidgetRepository implements IRuntimeWidgetRepository {

    private final IRuntimeWidgetDao dao;

    @Override
    public List<RuntimeWidget> listBySession(String ownerUserId, String sessionId) {
        List<RuntimeWidget> rows = dao.listBySession(ownerUserId, sessionId);
        return rows == null ? List.of() : rows;
    }

    @Override
    public RuntimeWidget find(String ownerUserId, String sessionId, String widgetId) {
        return dao.find(ownerUserId, sessionId, widgetId);
    }

    @Override
    public int insert(RuntimeWidget widget) {
        return dao.insert(widget);
    }

    @Override
    public int updateStateCas(String ownerUserId, String sessionId, String widgetId,
                              String dataJson, String stateJson, int expectedVersion) {
        return dao.updateStateCas(ownerUserId, sessionId, widgetId,
                dataJson, stateJson, expectedVersion);
    }
}
