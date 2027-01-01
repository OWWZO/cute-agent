package org.wwz.ai.infrastructure.hotspot.dao.receipt;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 回执尝试落在 runtime_work_items（work_class=receipt_attempt，work lease/attempt 语义）。 */
@Mapper
public interface HotspotReceiptAttemptMapper extends BaseMapper<HotspotReceiptAttemptPO> {

    @Select("SELECT COUNT(*) FROM runtime_work_items WHERE work_class = 'receipt_attempt' "
            + "AND service = #{service} AND started_at >= #{since}")
    int countSince(@Param("service") String service, @Param("since") LocalDateTime since);

    @Select("SELECT a.*, a.legacy_id AS id FROM runtime_work_items a "
            + "WHERE a.work_class = 'receipt_attempt' AND a.status = 'unknown' "
            + "AND EXISTS (SELECT 1 FROM runtime_llm_calls r WHERE r.legacy_id = a.receipt_id "
            + "AND r.status = 'unknown' AND r.updated_at < #{before}) "
            + "AND NOT EXISTS (SELECT 1 FROM runtime_work_items released "
            + "WHERE released.work_class = 'receipt_attempt' AND released.receipt_id = a.receipt_id "
            + "AND released.auto_released = 1) "
            + "ORDER BY a.legacy_id ASC LIMIT #{limit}")
    List<HotspotReceiptAttemptPO> selectUnknownOlderThan(@Param("before") LocalDateTime before,
                                                         @Param("limit") int limit);

    @Update("UPDATE runtime_work_items SET status = 'unknown', state = 'waiting', "
            + "error = #{error}, finished_at = NOW(3), terminalized_at = NOW(3) "
            + "WHERE work_class = 'receipt_attempt' AND receipt_id = #{receiptId} AND status = 'pending'")
    int markPendingUnknown(@Param("receiptId") Long receiptId, @Param("error") String error);

    @Update("UPDATE runtime_work_items SET auto_released = 1, status = 'failed', state = 'failed', "
            + "error = #{error}, finished_at = NOW(3), terminalized_at = NOW(3) "
            + "WHERE legacy_id = #{id} AND auto_released = 0 AND status = 'unknown'")
    int autoRelease(@Param("id") Long id, @Param("error") String error);
}
