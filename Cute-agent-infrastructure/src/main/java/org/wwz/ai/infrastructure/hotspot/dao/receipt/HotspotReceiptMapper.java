package org.wwz.ai.infrastructure.hotspot.dao.receipt;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface HotspotReceiptMapper extends BaseMapper<HotspotReceiptPO> {

    @Select("SELECT * FROM hotspot_receipt WHERE status = 'pending' AND updated_at < #{before} "
            + "ORDER BY updated_at ASC, id ASC LIMIT #{limit}")
    @ResultMap("mybatis-plus_HotspotReceiptPO")
    List<HotspotReceiptPO> selectStalePending(@Param("before") LocalDateTime before,
                                              @Param("limit") int limit);

    @Select("SELECT * FROM hotspot_receipt WHERE logical_key = #{logicalKey} FOR UPDATE")
    @ResultMap("mybatis-plus_HotspotReceiptPO")
    HotspotReceiptPO selectByLogicalKeyForUpdate(@Param("logicalKey") String logicalKey);

    @Update("UPDATE hotspot_receipt SET status = 'unknown', error = #{error}, updated_at = NOW(3) "
            + "WHERE id = #{id} AND status = 'pending'")
    int markUnknownIfPending(@Param("id") Long id, @Param("error") String error);

    @Update("UPDATE hotspot_receipt SET status = 'failed', error = #{error}, updated_at = NOW(3) "
            + "WHERE id = #{id} AND status = 'unknown'")
    int failIfUnknown(@Param("id") Long id, @Param("error") String error);
}
