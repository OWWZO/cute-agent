package org.wwz.ai.infrastructure.hotspot.dao.job;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface HotspotJobMapper extends BaseMapper<HotspotJobPO> {

    @Select("SELECT * FROM hotspot_job WHERE queue = #{queue} AND status = 'pending' "
            + "AND available_at <= NOW(3) ORDER BY priority DESC, available_at ASC, id ASC "
            + "LIMIT 1 FOR UPDATE SKIP LOCKED")
    HotspotJobPO selectNextPendingForUpdate(@Param("queue") String queue);

    @Update("UPDATE hotspot_job SET status = 'running', attempts = attempts + 1, locked_at = NOW(3), "
            + "locked_by = #{worker}, lease_expires_at = #{leaseExpiresAt}, updated_at = NOW(3) "
            + "WHERE id = #{id} AND status = 'pending'")
    int markRunning(@Param("id") Long id, @Param("worker") String worker,
                    @Param("leaseExpiresAt") LocalDateTime leaseExpiresAt);

    @Update("UPDATE hotspot_job SET lease_expires_at = #{leaseExpiresAt}, updated_at = NOW(3) "
            + "WHERE id = #{id} AND status = 'running' AND locked_by = #{worker} AND attempts = #{attempts}")
    int renewLease(@Param("id") Long id, @Param("worker") String worker,
                   @Param("attempts") int attempts,
                   @Param("leaseExpiresAt") LocalDateTime leaseExpiresAt);

    @Update("UPDATE hotspot_job SET status = 'succeeded', locked_at = NULL, locked_by = NULL, "
            + "lease_expires_at = NULL, finished_at = NOW(3), updated_at = NOW(3), last_error = NULL "
            + "WHERE id = #{id} AND status = 'running' AND locked_by = #{worker} AND attempts = #{attempts}")
    int markSucceeded(@Param("id") Long id, @Param("worker") String worker,
                      @Param("attempts") int attempts);

    @Update("UPDATE hotspot_job SET status = #{nextStatus}, attempts = #{attempts}, "
            + "available_at = #{availableAt}, locked_at = NULL, locked_by = NULL, lease_expires_at = NULL, "
            + "last_error = #{error}, finished_at = CASE WHEN #{nextStatus} = 'dead' THEN NOW(3) ELSE finished_at END, "
            + "updated_at = NOW(3) WHERE id = #{id} AND status = 'running' "
            + "AND locked_by = #{worker} AND attempts = #{attempts}")
    int markFailedOrRetry(@Param("id") Long id, @Param("worker") String worker,
                          @Param("nextStatus") String nextStatus,
                          @Param("attempts") int attempts, @Param("availableAt") LocalDateTime availableAt,
                          @Param("error") String error);

    @Update("UPDATE hotspot_job SET status = 'pending', "
            + "locked_at = NULL, locked_by = NULL, lease_expires_at = NULL, "
            + "available_at = TIMESTAMPADD(SECOND, LEAST(3600, POW(2, LEAST(attempts, 10)) * 5), NOW(3)), "
            + "last_error = 'lease expired', updated_at = NOW(3) "
            + "WHERE status = 'running' AND lease_expires_at IS NOT NULL AND lease_expires_at < NOW(3) "
            + "AND attempts < max_attempts")
    int recoverExpiredLeases();

    @Update("UPDATE hotspot_job SET status = 'dead', locked_at = NULL, locked_by = NULL, lease_expires_at = NULL, "
            + "finished_at = NOW(3), last_error = 'lease expired after max attempts', updated_at = NOW(3) "
            + "WHERE status = 'running' AND lease_expires_at IS NOT NULL AND lease_expires_at < NOW(3) "
            + "AND attempts >= max_attempts")
    int deadLetterExpiredLeases();

    @Insert("INSERT INTO hotspot_job (queue, dedupe_key, payload, priority, status, attempts, max_attempts, "
            + "available_at, created_at, updated_at) VALUES (#{queue}, #{dedupeKey}, CAST(#{payload} AS JSON), "
            + "#{priority}, 'pending', 0, #{maxAttempts}, #{availableAt}, NOW(3), NOW(3)) "
            + "ON DUPLICATE KEY UPDATE "
            + "payload = IF(status IN ('pending', 'running'), payload, VALUES(payload)), "
            + "priority = IF(status IN ('pending', 'running'), priority, VALUES(priority)), "
            + "attempts = IF(status IN ('pending', 'running'), attempts, 0), "
            + "max_attempts = IF(status IN ('pending', 'running'), max_attempts, VALUES(max_attempts)), "
            + "available_at = IF(status IN ('pending', 'running'), available_at, VALUES(available_at)), "
            + "locked_at = IF(status IN ('pending', 'running'), locked_at, NULL), "
            + "locked_by = IF(status IN ('pending', 'running'), locked_by, NULL), "
            + "lease_expires_at = IF(status IN ('pending', 'running'), lease_expires_at, NULL), "
            + "last_error = IF(status IN ('pending', 'running'), last_error, NULL), "
            + "finished_at = IF(status IN ('pending', 'running'), finished_at, NULL), "
            + "status = IF(status IN ('pending', 'running'), status, 'pending'), "
            + "updated_at = NOW(3)")
    int enqueue(@Param("queue") String queue, @Param("dedupeKey") String dedupeKey,
                @Param("payload") String payload, @Param("priority") int priority,
                @Param("maxAttempts") int maxAttempts, @Param("availableAt") LocalDateTime availableAt);
}
