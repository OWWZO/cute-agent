package org.wwz.ai.infrastructure.dao.cute;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.wwz.ai.infrastructure.dao.cute.po.EventSubscriptionPO;

import java.util.List;

@Mapper
public interface IEventSubscriptionDao {

    List<EventSubscriptionPO> selectEnabledBySource(@Param("source") String source);
}
