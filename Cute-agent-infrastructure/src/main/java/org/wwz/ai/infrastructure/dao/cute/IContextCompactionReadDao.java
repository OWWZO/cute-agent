package org.wwz.ai.infrastructure.dao.cute;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.wwz.ai.domain.agent.memory.ContextCompactionEvent;

import java.util.List;

/** 压缩检查点只读 DAO（账本回查）。 */
@Mapper
public interface IContextCompactionReadDao {

    List<ContextCompactionEvent> queryByTriggerRequestIds(
            @Param("triggerRequestIds") List<String> triggerRequestIds);
}
