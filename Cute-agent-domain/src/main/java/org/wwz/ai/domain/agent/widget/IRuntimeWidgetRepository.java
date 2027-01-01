package org.wwz.ai.domain.agent.widget;

import java.util.List;

/** widget 仓储端口：owner 条件写死在实现 SQL，跨 owner 不可见。 */
public interface IRuntimeWidgetRepository {

    List<RuntimeWidget> listBySession(String ownerUserId, String sessionId);

    RuntimeWidget find(String ownerUserId, String sessionId, String widgetId);

    int insert(RuntimeWidget widget);

    /** state CAS 更新：仅当当前版本等于 expectedVersion 时写入并 +1。 */
    int updateStateCas(String ownerUserId, String sessionId, String widgetId,
                       String dataJson, String stateJson, int expectedVersion);
}
