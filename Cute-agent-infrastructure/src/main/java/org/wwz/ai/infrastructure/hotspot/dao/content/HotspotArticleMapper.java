package org.wwz.ai.infrastructure.hotspot.dao.content;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface HotspotArticleMapper extends BaseMapper<HotspotArticlePO> {

    @Select("SELECT * FROM hotspot_article WHERE id = #{articleId} FOR UPDATE")
    HotspotArticlePO selectForUpdate(@Param("articleId") String articleId);
}
