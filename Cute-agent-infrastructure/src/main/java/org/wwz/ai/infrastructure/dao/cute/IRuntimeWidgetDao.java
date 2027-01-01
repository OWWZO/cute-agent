package org.wwz.ai.infrastructure.dao.cute;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.wwz.ai.domain.agent.widget.RuntimeWidget;

import java.util.List;

/** runtime_widgets DAO（spec 034 第 5 批）。 */
@Mapper
public interface IRuntimeWidgetDao {

    List<RuntimeWidget> listBySession(@Param("ownerUserId") String ownerUserId,
                                      @Param("sessionId") String sessionId);

    RuntimeWidget find(@Param("ownerUserId") String ownerUserId,
                       @Param("sessionId") String sessionId,
                       @Param("widgetId") String widgetId);

    int insert(RuntimeWidget widget);

    int updateStateCas(@Param("ownerUserId") String ownerUserId,
                       @Param("sessionId") String sessionId,
                       @Param("widgetId") String widgetId,
                       @Param("dataJson") String dataJson,
                       @Param("stateJson") String stateJson,
                       @Param("expectedVersion") int expectedVersion);
}
