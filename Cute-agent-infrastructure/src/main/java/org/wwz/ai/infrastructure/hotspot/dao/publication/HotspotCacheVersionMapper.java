package org.wwz.ai.infrastructure.hotspot.dao.publication;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface HotspotCacheVersionMapper extends BaseMapper<HotspotCacheVersionPO> {

    @Select("SELECT scope, version, updated_at FROM hotspot_cache_version")
    List<HotspotCacheVersionPO> selectAllVersions();

    @Insert("INSERT INTO hotspot_cache_version (scope, version, updated_at) VALUES (#{scope}, 1, NOW(3)) "
            + "ON DUPLICATE KEY UPDATE version = version + 1, updated_at = NOW(3)")
    int increment(@Param("scope") String scope);

    @Update("UPDATE hotspot_cache_version SET version = version + 1, updated_at = NOW(3) WHERE scope = #{scope}")
    int incrementExisting(@Param("scope") String scope);
}
