package org.wwz.ai.infrastructure.scheduler;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.agent.runtime.scheduler.ScheduledResume;
import org.wwz.ai.domain.agent.runtime.scheduler.SchedulerPort;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Scheduler 域 JdbcTemplate 实现（spec 034 第 9 批）。
 * <p>job_id / agent_id 列为 CHAR(36)：job_id 由 owner+job_name 确定性派生 UUID，
 * 保证 owner 为空的系统任务也幂等（唯一键对 NULL 不去重）；agent_id 非 UUID 时
 * 同样派生，原始 agentId 保存在 payload_json 中。</p>
 */
@Slf4j
@Service
public class JdbcSchedulerPersistence implements SchedulerPort {

    private final JdbcTemplate jdbc;

    public JdbcSchedulerPersistence(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String registerCronJob(String ownerUserId, String jobName, String cronExpr,
                                  String timezone, String payloadJson) {
        String owner = StringUtils.trimToNull(ownerUserId);
        String name = StringUtils.trimToNull(jobName);
        if (name == null) {
            return null;
        }
        String jobId = deterministicUuid("cron:" + (owner == null ? "" : owner) + ":" + name);
        String zone = StringUtils.defaultIfBlank(StringUtils.trimToNull(timezone), "Asia/Shanghai");
        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT cron_expr, timezone, status FROM scheduler_jobs WHERE job_id = ?", jobId);
        if (existing.isEmpty()) {
            jdbc.update("INSERT INTO scheduler_jobs (job_id, owner_user_id, job_name, job_kind,"
                            + " cron_expr, timezone, payload_json, status)"
                            + " VALUES (?, ?, ?, 'cron', ?, ?, CAST(? AS JSON), 'active')",
                    jobId, owner, name, cronExpr, zone, payloadJson);
            insertMutation(jobId, owner, "create", null,
                    mutationJson(name, cronExpr, zone, "active"));
            return jobId;
        }
        Map<String, Object> row = existing.get(0);
        String beforeCron = asString(row.get("cron_expr"));
        String beforeZone = asString(row.get("timezone"));
        String beforeStatus = asString(row.get("status"));
        if (StringUtils.equals(beforeCron, cronExpr)
                && StringUtils.equals(beforeZone, zone)
                && "active".equals(beforeStatus)) {
            return jobId;
        }
        jdbc.update("UPDATE scheduler_jobs SET cron_expr = ?, timezone = ?,"
                        + " payload_json = CAST(? AS JSON), status = 'active', updated_at = NOW(3)"
                        + " WHERE job_id = ?",
                cronExpr, zone, payloadJson, jobId);
        insertMutation(jobId, owner, "update",
                mutationJson(name, beforeCron, beforeZone, beforeStatus),
                mutationJson(name, cronExpr, zone, "active"));
        return jobId;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean disableCronJob(String ownerUserId, String jobName) {
        String owner = StringUtils.trimToNull(ownerUserId);
        String name = StringUtils.trimToNull(jobName);
        if (name == null) {
            return false;
        }
        String jobId = deterministicUuid("cron:" + (owner == null ? "" : owner) + ":" + name);
        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT cron_expr, timezone, status FROM scheduler_jobs WHERE job_id = ?", jobId);
        if (existing.isEmpty() || "disabled".equals(asString(existing.get(0).get("status")))) {
            return false;
        }
        Map<String, Object> row = existing.get(0);
        jdbc.update("UPDATE scheduler_jobs SET status = 'disabled', updated_at = NOW(3)"
                + " WHERE job_id = ?", jobId);
        insertMutation(jobId, owner, "disable",
                mutationJson(name, asString(row.get("cron_expr")),
                        asString(row.get("timezone")), asString(row.get("status"))),
                mutationJson(name, asString(row.get("cron_expr")),
                        asString(row.get("timezone")), "disabled"));
        return true;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String registerScheduledResume(String ownerUserId, String agentId,
                                          LocalDateTime resumeAt, String payloadJson) {
        String owner = StringUtils.trimToNull(ownerUserId);
        if (owner == null || resumeAt == null) {
            return null;
        }
        String registrationId = UUID.randomUUID().toString();
        String agentColumn = isUuid(agentId)
                ? agentId.trim()
                : deterministicUuid("agent:" + StringUtils.defaultString(agentId));
        jdbc.update("INSERT INTO scheduler_scheduled_resume_registrations"
                        + " (registration_id, owner_user_id, agent_id, resume_at, payload_json, status)"
                        + " VALUES (?, ?, ?, ?, CAST(? AS JSON), 'pending')",
                registrationId, owner, agentColumn, Timestamp.valueOf(resumeAt), payloadJson);
        jdbc.update("INSERT INTO scheduler_scheduled_resume_state"
                        + " (registration_id, state, attempt_count) VALUES (?, 'pending', 0)",
                registrationId);
        return registrationId;
    }

    @Override
    public List<ScheduledResume> claimDueResumes(LocalDateTime now, int limit) {
        int bounded = limit <= 0 ? 20 : Math.min(limit, 100);
        List<Map<String, Object>> due;
        try {
            due = jdbc.queryForList(
                    "SELECT r.registration_id, r.owner_user_id, r.agent_id, r.resume_at,"
                            + " CAST(r.payload_json AS CHAR) AS payload_json"
                            + " FROM scheduler_scheduled_resume_registrations r"
                            + " JOIN scheduler_scheduled_resume_state s"
                            + "   ON s.registration_id = r.registration_id"
                            + " WHERE r.status = 'pending' AND s.state = 'pending'"
                            + "   AND r.resume_at <= ?"
                            + " ORDER BY r.resume_at ASC LIMIT ?",
                    Timestamp.valueOf(now == null ? LocalDateTime.now() : now), bounded);
        } catch (RuntimeException e) {
            log.debug("scheduled resume scan failed: {}", e.toString());
            return List.of();
        }
        List<ScheduledResume> claimed = new ArrayList<>();
        for (Map<String, Object> row : due) {
            String registrationId = asString(row.get("registration_id"));
            int updated = jdbc.update(
                    "UPDATE scheduler_scheduled_resume_state"
                            + " SET state = 'claimed', last_attempt_at = NOW(3),"
                            + " attempt_count = attempt_count + 1, updated_at = NOW(3)"
                            + " WHERE registration_id = ? AND state = 'pending'",
                    registrationId);
            if (updated <= 0) {
                continue;
            }
            jdbc.update("UPDATE scheduler_scheduled_resume_registrations"
                    + " SET status = 'claimed' WHERE registration_id = ?", registrationId);
            claimed.add(ScheduledResume.builder()
                    .registrationId(registrationId)
                    .ownerUserId(asString(row.get("owner_user_id")))
                    .agentId(asString(row.get("agent_id")))
                    .resumeAt(toLocalDateTime(row.get("resume_at")))
                    .payloadJson(asString(row.get("payload_json")))
                    .attemptCount(1)
                    .build());
        }
        return claimed;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void completeResume(String registrationId, boolean delivered) {
        if (StringUtils.isBlank(registrationId)) {
            return;
        }
        String state = delivered ? "delivered" : "failed";
        jdbc.update("UPDATE scheduler_scheduled_resume_state SET state = ?, updated_at = NOW(3)"
                + " WHERE registration_id = ?", state, registrationId.trim());
        jdbc.update("UPDATE scheduler_scheduled_resume_registrations SET status = ?"
                + " WHERE registration_id = ?", state, registrationId.trim());
    }

    @Override
    public boolean recordTerminalSignal(String ownerUserId, String workId, String signalKind) {
        if (StringUtils.isBlank(workId) || StringUtils.isBlank(signalKind)) {
            return false;
        }
        int inserted = jdbc.update(
                "INSERT IGNORE INTO scheduler_terminal_signals"
                        + " (signal_id, owner_user_id, work_id, signal_kind)"
                        + " VALUES (?, ?, ?, ?)",
                UUID.randomUUID().toString(), StringUtils.trimToNull(ownerUserId),
                workId.trim(), signalKind.trim());
        return inserted > 0;
    }

    @Override
    public void markTerminalSignalDelivered(String workId, String signalKind) {
        if (StringUtils.isBlank(workId) || StringUtils.isBlank(signalKind)) {
            return;
        }
        jdbc.update("UPDATE scheduler_terminal_signals SET delivered_at = NOW(3)"
                        + " WHERE work_id = ? AND signal_kind = ? AND delivered_at IS NULL",
                workId.trim(), signalKind.trim());
    }

    private void insertMutation(String jobId, String owner, String kind,
                                String beforeJson, String afterJson) {
        jdbc.update("INSERT INTO scheduler_cron_mutations"
                        + " (mutation_id, job_id, owner_user_id, mutation_kind, before_json, after_json)"
                        + " VALUES (?, ?, ?, ?, CAST(? AS JSON), CAST(? AS JSON))",
                UUID.randomUUID().toString(), jobId, owner, kind, beforeJson, afterJson);
    }

    private static String mutationJson(String name, String cronExpr, String zone, String status) {
        return "{\"jobName\":" + jsonString(name)
                + ",\"cronExpr\":" + jsonString(cronExpr)
                + ",\"timezone\":" + jsonString(zone)
                + ",\"status\":" + jsonString(status) + "}";
    }

    private static String jsonString(String value) {
        if (value == null) {
            return "null";
        }
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String deterministicUuid(String seed) {
        return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static boolean isUuid(String value) {
        if (StringUtils.isBlank(value)) {
            return false;
        }
        try {
            UUID.fromString(value.trim());
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static LocalDateTime toLocalDateTime(Object value) {
        if (value instanceof Timestamp ts) {
            return ts.toLocalDateTime();
        }
        if (value instanceof LocalDateTime ldt) {
            return ldt;
        }
        return null;
    }
}
