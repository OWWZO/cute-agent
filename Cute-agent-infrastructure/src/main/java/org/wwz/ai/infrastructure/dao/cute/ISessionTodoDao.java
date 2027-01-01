package org.wwz.ai.infrastructure.dao.cute;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * spec 034 第 3 批：todo 快照 DAO。整表替换追加新快照，读取取最新一条。
 */
@Mapper
public interface ISessionTodoDao {

    String selectLatestTodoJson(@Param("sessionId") String sessionId);

    int insertSnapshot(@Param("sessionId") String sessionId, @Param("todoJson") String todoJson);
}
