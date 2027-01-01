package org.wwz.ai.infrastructure.hotspot.dao.publication;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/** 缓存版本落在 runtime_derived_versions（scope/version 扩展列与 version_key/value 同步）。 */
@Mapper
public interface HotspotCacheVersionMapper extends BaseMapper<HotspotCacheVersionPO> {

    @Select("SELECT scope, version, updated_at FROM runtime_derived_versions WHERE scope IS NOT NULL")
    List<HotspotCacheVersionPO> selectAllVersions();

    @Insert("INSERT INTO runtime_derived_versions (version_key, version_value, scope, version, updated_at) "
            + "VALUES (#{scope}, '1', #{scope}, 1, NOW(3)) "
            + "ON DUPLICATE KEY UPDATE version = version + 1, "
            + "version_value = CAST(version AS CHAR), updated_at = NOW(3)")
    int increment(@Param("scope") String scope);

    @Update("UPDATE runtime_derived_versions SET version = version + 1, "
            + "version_value = CAST(version AS CHAR), updated_at = NOW(3) WHERE scope = #{scope}")
    int incrementExisting(@Param("scope") String scope);
}
