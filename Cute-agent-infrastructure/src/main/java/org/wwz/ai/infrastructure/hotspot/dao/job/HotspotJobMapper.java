package org.wwz.ai.infrastructure.hotspot.dao.job;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 热点队列落在统一工作项 runtime_work_items（work_class=scheduled，owner 为空为系统）；
 * status/attempts/lease_expires_at 为扩展列，state/attempt_count/lease_until 为 canonical 投影，同步维护。
 */
@Mapper
public interface HotspotJobMapper extends BaseMapper<HotspotJobPO> {

    @Select("SELECT *, legacy_id AS id FROM runtime_work_items WHERE queue = #{queue} AND status = 'pending' "
            + "AND available_at <= NOW(3) ORDER BY priority DESC, available_at ASC, legacy_id ASC "
            + "LIMIT 1 FOR UPDATE SKIP LOCKED")
    HotspotJobPO selectNextPendingForUpdate(@Param("queue") String queue);

    @Update("UPDATE runtime_work_items SET status = 'running', state = 'running', "
            + "attempt_count = attempts + 1, attempts = attempts + 1, locked_at = NOW(3), "
            + "locked_by = #{worker}, lease_owner = #{worker}, lease_expires_at = #{leaseExpiresAt}, "
            + "lease_until = #{leaseExpiresAt}, heartbeat_at = NOW(3), updated_at = NOW(3) "
            + "WHERE legacy_id = #{id} AND status = 'pending'")
    int markRunning(@Param("id") Long id, @Param("worker") String worker,
                    @Param("leaseExpiresAt") LocalDateTime leaseExpiresAt);

    @Update("UPDATE runtime_work_items SET lease_expires_at = #{leaseExpiresAt}, "
            + "lease_until = #{leaseExpiresAt}, heartbeat_at = NOW(3), updated_at = NOW(3) "
            + "WHERE legacy_id = #{id} AND status = 'running' AND locked_by = #{worker} AND attempts = #{attempts}")
    int renewLease(@Param("id") Long id, @Param("worker") String worker,
                   @Param("attempts") int attempts,
                   @Param("leaseExpiresAt") LocalDateTime leaseExpiresAt);

    @Update("UPDATE runtime_work_items SET status = 'succeeded', state = 'completed', "
            + "locked_at = NULL, locked_by = NULL, lease_owner = NULL, "
            + "lease_expires_at = NULL, lease_until = NULL, finished_at = NOW(3), "
            + "terminalized_at = NOW(3), updated_at = NOW(3), last_error = NULL "
            + "WHERE legacy_id = #{id} AND status = 'running' AND locked_by = #{worker} AND attempts = #{attempts}")
    int markSucceeded(@Param("id") Long id, @Param("worker") String worker,
                      @Param("attempts") int attempts);

    @Update("UPDATE runtime_work_items SET status = #{nextStatus}, "
            + "state = CASE WHEN #{nextStatus} = 'dead' THEN 'failed' ELSE 'queued' END, "
            + "attempts = #{attempts}, attempt_count = #{attempts}, "
            + "available_at = #{availableAt}, next_attempt_at = #{availableAt}, "
            + "locked_at = NULL, locked_by = NULL, lease_owner = NULL, "
            + "lease_expires_at = NULL, lease_until = NULL, "
            + "last_error = #{error}, terminal_detail = #{error}, "
            + "finished_at = CASE WHEN #{nextStatus} = 'dead' THEN NOW(3) ELSE finished_at END, "
            + "terminalized_at = CASE WHEN #{nextStatus} = 'dead' THEN NOW(3) ELSE terminalized_at END, "
            + "updated_at = NOW(3) WHERE legacy_id = #{id} AND status = 'running' "
            + "AND locked_by = #{worker} AND attempts = #{attempts}")
    int markFailedOrRetry(@Param("id") Long id, @Param("worker") String worker,
                          @Param("nextStatus") String nextStatus,
                          @Param("attempts") int attempts, @Param("availableAt") LocalDateTime availableAt,
                          @Param("error") String error);

    @Update("UPDATE runtime_work_items SET status = 'pending', state = 'queued', "
            + "locked_at = NULL, locked_by = NULL, lease_owner = NULL, "
            + "lease_expires_at = NULL, lease_until = NULL, "
            + "available_at = TIMESTAMPADD(SECOND, LEAST(3600, POW(2, LEAST(attempts, 10)) * 5), NOW(3)), "
            + "next_attempt_at = available_at, "
            + "last_error = 'lease expired', updated_at = NOW(3) "
            + "WHERE queue IS NOT NULL AND status = 'running' AND lease_expires_at IS NOT NULL "
            + "AND lease_expires_at < NOW(3) AND attempts < max_attempts")
    int recoverExpiredLeases();

    @Update("UPDATE runtime_work_items SET status = 'dead', state = 'failed', "
            + "locked_at = NULL, locked_by = NULL, lease_owner = NULL, "
            + "lease_expires_at = NULL, lease_until = NULL, "
            + "finished_at = NOW(3), terminalized_at = NOW(3), "
            + "last_error = 'lease expired after max attempts', "
            + "terminal_detail = 'lease expired after max attempts', updated_at = NOW(3) "
            + "WHERE queue IS NOT NULL AND status = 'running' AND lease_expires_at IS NOT NULL "
            + "AND lease_expires_at < NOW(3) AND attempts >= max_attempts")
    int deadLetterExpiredLeases();

    @Insert("INSERT INTO runtime_work_items (work_id, owner_user_id, source, work_class, state, phase, "
            + "queue, dedupe_key, payload, priority, status, attempts, attempt_count, max_attempts, "
            + "available_at, next_attempt_at, created_at, updated_at) "
            + "VALUES (UUID(), NULL, 'scheduler', 'scheduled', 'queued', #{queue}, "
            + "#{queue}, #{dedupeKey}, CAST(#{payload} AS JSON), "
            + "#{priority}, 'pending', 0, 0, #{maxAttempts}, #{availableAt}, #{availableAt}, NOW(3), NOW(3)) "
            + "ON DUPLICATE KEY UPDATE "
            + "payload = IF(status IN ('pending', 'running'), payload, VALUES(payload)), "
            + "priority = IF(status IN ('pending', 'running'), priority, VALUES(priority)), "
            + "attempts = IF(status IN ('pending', 'running'), attempts, 0), "
            + "attempt_count = IF(status IN ('pending', 'running'), attempt_count, 0), "
            + "max_attempts = IF(status IN ('pending', 'running'), max_attempts, VALUES(max_attempts)), "
            + "available_at = IF(status IN ('pending', 'running'), available_at, VALUES(available_at)), "
            + "next_attempt_at = IF(status IN ('pending', 'running'), next_attempt_at, VALUES(next_attempt_at)), "
            + "locked_at = IF(status IN ('pending', 'running'), locked_at, NULL), "
            + "locked_by = IF(status IN ('pending', 'running'), locked_by, NULL), "
            + "lease_owner = IF(status IN ('pending', 'running'), lease_owner, NULL), "
            + "lease_expires_at = IF(status IN ('pending', 'running'), lease_expires_at, NULL), "
            + "lease_until = IF(status IN ('pending', 'running'), lease_until, NULL), "
            + "last_error = IF(status IN ('pending', 'running'), last_error, NULL), "
            + "finished_at = IF(status IN ('pending', 'running'), finished_at, NULL), "
            + "terminalized_at = IF(status IN ('pending', 'running'), terminalized_at, NULL), "
            + "status = IF(status IN ('pending', 'running'), status, 'pending'), "
            + "state = IF(status IN ('pending', 'running'), state, 'queued'), "
            + "updated_at = NOW(3)")
    int enqueue(@Param("queue") String queue, @Param("dedupeKey") String dedupeKey,
                @Param("payload") String payload, @Param("priority") int priority,
                @Param("maxAttempts") int maxAttempts, @Param("availableAt") LocalDateTime availableAt);
}
