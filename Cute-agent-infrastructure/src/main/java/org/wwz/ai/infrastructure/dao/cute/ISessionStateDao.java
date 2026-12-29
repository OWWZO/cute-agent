package org.wwz.ai.infrastructure.dao.cute;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.wwz.ai.infrastructure.dao.cute.po.SessionStatePO;

import java.util.List;

@Mapper
public interface ISessionStateDao {

    List<SessionStatePO> selectBySessionId(@Param("sessionId") String sessionId);

    SessionStatePO selectOne(@Param("sessionId") String sessionId,
                             @Param("kind") String kind);

    int upsert(SessionStatePO row);

    int deleteOne(@Param("sessionId") String sessionId, @Param("kind") String kind);
}
