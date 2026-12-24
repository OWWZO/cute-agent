package org.wwz.ai.infrastructure.hotspot.dao.admin;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface HotspotSettingMapper extends BaseMapper<HotspotSettingPO> {

    @Insert("INSERT INTO hotspot_setting (`key`, `value`, updated_by, updated_at) "
            + "VALUES (#{key}, CAST(#{value} AS JSON), #{updatedBy}, NOW(3)) "
            + "ON DUPLICATE KEY UPDATE `value` = VALUES(`value`), updated_by = VALUES(updated_by), updated_at = NOW(3)")
    int upsert(@Param("key") String key, @Param("value") String value, @Param("updatedBy") String updatedBy);

    @Update("UPDATE hotspot_setting SET `value` = CAST(#{value} AS JSON), updated_by = #{updatedBy}, updated_at = NOW(3) "
            + "WHERE `key` = #{key}")
    int updateValue(@Param("key") String key, @Param("value") String value, @Param("updatedBy") String updatedBy);
}
