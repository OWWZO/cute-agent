package org.wwz.ai.infrastructure.hotspot.dao.receipt;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 付费回执落在 runtime_llm_calls（logical_key 非空为热点回执，owner 为空为系统）。 */
@Mapper
public interface HotspotReceiptMapper extends BaseMapper<HotspotReceiptPO> {

    @Select("SELECT *, legacy_id AS id, model_name AS model FROM runtime_llm_calls "
            + "WHERE logical_key IS NOT NULL AND status = 'pending' AND updated_at < #{before} "
            + "ORDER BY updated_at ASC, legacy_id ASC LIMIT #{limit}")
    @ResultMap("mybatis-plus_HotspotReceiptPO")
    List<HotspotReceiptPO> selectStalePending(@Param("before") LocalDateTime before,
                                              @Param("limit") int limit);

    @Select("SELECT *, legacy_id AS id, model_name AS model FROM runtime_llm_calls "
            + "WHERE logical_key = #{logicalKey} FOR UPDATE")
    @ResultMap("mybatis-plus_HotspotReceiptPO")
    HotspotReceiptPO selectByLogicalKeyForUpdate(@Param("logicalKey") String logicalKey);

    @Update("UPDATE runtime_llm_calls SET status = 'unknown', error = #{error}, "
            + "error_text = #{error}, updated_at = NOW(3) "
            + "WHERE legacy_id = #{id} AND status = 'pending'")
    int markUnknownIfPending(@Param("id") Long id, @Param("error") String error);

    @Update("UPDATE runtime_llm_calls SET status = 'failed', status_code = 2, finished_at = COALESCE(finished_at, NOW(3)), error = #{error}, "
            + "error_text = #{error}, updated_at = NOW(3) "
            + "WHERE legacy_id = #{id} AND status = 'unknown'")
    int failIfUnknown(@Param("id") Long id, @Param("error") String error);
}
