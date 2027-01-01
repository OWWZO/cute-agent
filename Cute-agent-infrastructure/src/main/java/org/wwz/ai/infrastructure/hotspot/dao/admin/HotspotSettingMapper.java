package org.wwz.ai.infrastructure.hotspot.dao.admin;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** 热点设置落在 user_preferences（preference_scope=hotspot_setting，owner 为空为系统）。 */
@Mapper
public interface HotspotSettingMapper extends BaseMapper<HotspotSettingPO> {

    @Insert("INSERT INTO user_preferences (preference_id, owner_user_id, preference_key, "
            + "preference_value_json, preference_scope, `key`, `value`, updated_by, updated_at) "
            + "VALUES (UUID(), NULL, #{key}, CAST(#{value} AS JSON), 'hotspot_setting', "
            + "#{key}, CAST(#{value} AS JSON), #{updatedBy}, NOW(3)) "
            + "ON DUPLICATE KEY UPDATE `value` = VALUES(`value`), "
            + "preference_value_json = VALUES(preference_value_json), "
            + "updated_by = VALUES(updated_by), updated_at = NOW(3)")
    int upsert(@Param("key") String key, @Param("value") String value, @Param("updatedBy") String updatedBy);

    @Update("UPDATE user_preferences SET `value` = CAST(#{value} AS JSON), "
            + "preference_value_json = CAST(#{value} AS JSON), updated_by = #{updatedBy}, updated_at = NOW(3) "
            + "WHERE preference_scope = 'hotspot_setting' AND `key` = #{key}")
    int updateValue(@Param("key") String key, @Param("value") String value, @Param("updatedBy") String updatedBy);
}
