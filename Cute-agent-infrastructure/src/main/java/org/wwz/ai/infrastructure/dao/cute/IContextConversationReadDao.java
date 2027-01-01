package org.wwz.ai.infrastructure.dao.cute;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.wwz.ai.domain.agent.ledger.model.ContextConversationRow;

import java.util.List;

/**
 * 上下文链会话只读 DAO。
 */
@Mapper
public interface IContextConversationReadDao {

    List<ContextConversationRow> queryBySessionIds(
            @Param("sessionIds") List<String> sessionIds);
}
