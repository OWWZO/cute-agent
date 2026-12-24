package org.wwz.ai.infrastructure.hotspot.dao.receipt;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface HotspotReceiptAttemptMapper extends BaseMapper<HotspotReceiptAttemptPO> {

    @Select("SELECT COUNT(*) FROM hotspot_receipt_attempt WHERE service = #{service} AND started_at >= #{since}")
    int countSince(@Param("service") String service, @Param("since") LocalDateTime since);

    @Select("SELECT * FROM hotspot_receipt_attempt a WHERE a.status = 'unknown' "
            + "AND EXISTS (SELECT 1 FROM hotspot_receipt r WHERE r.id = a.receipt_id "
            + "AND r.status = 'unknown' AND r.updated_at < #{before}) "
            + "AND NOT EXISTS (SELECT 1 FROM hotspot_receipt_attempt released "
            + "WHERE released.receipt_id = a.receipt_id AND released.auto_released = 1) "
            + "ORDER BY a.id ASC LIMIT #{limit}")
    List<HotspotReceiptAttemptPO> selectUnknownOlderThan(@Param("before") LocalDateTime before,
                                                         @Param("limit") int limit);

    @Update("UPDATE hotspot_receipt_attempt SET status = 'unknown', error = #{error}, finished_at = NOW(3) "
            + "WHERE receipt_id = #{receiptId} AND status = 'pending'")
    int markPendingUnknown(@Param("receiptId") Long receiptId, @Param("error") String error);

    @Update("UPDATE hotspot_receipt_attempt SET auto_released = 1, status = 'failed', "
            + "error = #{error}, finished_at = NOW(3) "
            + "WHERE id = #{id} AND auto_released = 0 AND status = 'unknown'")
    int autoRelease(@Param("id") Long id, @Param("error") String error);
}
