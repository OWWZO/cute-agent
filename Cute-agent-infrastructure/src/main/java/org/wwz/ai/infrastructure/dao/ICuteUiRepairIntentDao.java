package org.wwz.ai.infrastructure.dao;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.wwz.ai.infrastructure.dao.po.CuteUiRepairIntentPO;

import java.util.List;

@Mapper
public interface ICuteUiRepairIntentDao {

    int deleteByProgram(@Param("sessionId") String sessionId,
                        @Param("messageId") String messageId,
                        @Param("programHash") String programHash);

    int insert(CuteUiRepairIntentPO intent);

    int insertBatch(@Param("list") List<CuteUiRepairIntentPO> intents);

    List<CuteUiRepairIntentPO> listByProgram(@Param("sessionId") String sessionId,
                                             @Param("messageId") String messageId,
                                             @Param("programHash") String programHash);
}
