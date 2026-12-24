package org.wwz.ai.infrastructure.hotspot.dao.publication;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface HotspotPublicationMapper extends BaseMapper<HotspotPublicationPO> {

    @Select("SELECT * FROM hotspot_publication WHERE article_id = #{articleId} FOR UPDATE")
    HotspotPublicationPO selectForUpdate(@Param("articleId") String articleId);
}
