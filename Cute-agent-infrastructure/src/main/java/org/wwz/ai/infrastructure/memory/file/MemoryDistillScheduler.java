package org.wwz.ai.infrastructure.memory.file;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.memory.file.MemoryIndexPort;
import org.wwz.ai.domain.agent.memory.file.MemoryPaths;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 记忆蒸馏调度（spec 034 第 4 批 T046）：每日凌晨 + 空闲触发，
 * 压缩前 flush 保留（MemoryFlushService 不变）。
 * <p>水位防漏防重：agent_session_memory_capture_deadlines 按
 * (session, distill) 唯一，watermark_event_seq 记录已蒸馏到的
 * runtime_messages.event_seq；到期（空闲 30 分钟或凌晨兜底）后只处理
 * 水位之后的用户输入/最终回复，产出写每日笔记并触发投影，
 * 同时登记 runtime_summaries 与 memory_capture work item。</p>
 * <p>蒸馏为抽取式（用户原话要点 + 最终回复结论截断），不冒充 LLM
 * 提炼；耐久结论的 LLM 策展仍走 background review fork 写记忆文件。</p>
 */
@Slf4j
@Component
public class MemoryDistillScheduler {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final JdbcTemplate jdbc;
    private final ObjectProvider<HomeFileClient> homeFileClientProvider;
    private final ObjectProvider<MemoryIndexPort> memoryIndexPortProvider;

    public MemoryDistillScheduler(JdbcTemplate jdbc,
                                  ObjectProvider<HomeFileClient> homeFileClientProvider,
                                  ObjectProvider<MemoryIndexPort> memoryIndexPortProvider) {
        this.jdbc = jdbc;
        this.homeFileClientProvider = homeFileClientProvider;
        this.memoryIndexPortProvider = memoryIndexPortProvider;
    }

    /** 每日凌晨兜底蒸馏 + 手动改文件对账。 */
    @Scheduled(cron = "0 30 3 * * *", zone = "Asia/Shanghai")
    public void nightly() {
        distillDue(true);
        reconcileAllOwners();
    }

    /** 空闲触发：每 10 分钟扫到期捕获截止。 */
    @Scheduled(fixedDelay = 600_000L, initialDelay = 120_000L)
    public void idle() {
        distillDue(false);
    }

    /** 手动改文件对账：每 30 分钟按内容哈希 diff 重建变化段。 */
    @Scheduled(fixedDelay = 1_800_000L, initialDelay = 300_000L)
    public void reconcileAllOwners() {
        MemoryIndexPort port = memoryIndexPortProvider.getIfAvailable();
        if (port == null) {
            return;
        }
        try {
            List<String> owners = jdbc.queryForList(
                    "SELECT DISTINCT owner_user_id FROM memory_entries", String.class);
            for (String owner : owners) {
                try {
                    port.reconcile(owner);
                } catch (RuntimeException e) {
                    log.debug("memory reconcile failed owner={}: {}", owner, e.toString());
                }
            }
        } catch (RuntimeException e) {
            log.debug("memory reconcile scan failed: {}", e.toString());
        }
    }

    void distillDue(boolean forceAll) {
        List<Map<String, Object>> due;
        try {
            due = jdbc.queryForList(
                    "SELECT deadline_id, owner_user_id, session_id, agent_id, "
                            + "watermark_event_seq FROM agent_session_memory_capture_deadlines "
                            + "WHERE capture_kind = 'distill' AND state = 'pending' "
                            + (forceAll ? "" : "AND deadline_at <= NOW(3) ")
                            + "ORDER BY deadline_at ASC LIMIT 50");
        } catch (RuntimeException e) {
            log.debug("memory distill scan failed: {}", e.toString());
            return;
        }
        for (Map<String, Object> row : due) {
            try {
                distillOne(row);
            } catch (RuntimeException e) {
                log.warn("memory distill failed session={}: {}",
                        row.get("session_id"), e.toString());
            }
        }
    }

    private void distillOne(Map<String, Object> deadline) {
        String owner = String.valueOf(deadline.get("owner_user_id"));
        String sessionId = String.valueOf(deadline.get("session_id"));
        long watermark = deadline.get("watermark_event_seq") instanceof Number n
                ? n.longValue() : 0L;
        List<Map<String, Object>> messages = jdbc.queryForList(
                "SELECT event_seq, role, message_kind, body_text, created_at "
                        + "FROM runtime_messages WHERE owner_user_id = ? AND session_id = ? "
                        + "AND visibility = 'visible' "
                        + "AND ((role = 'user' AND message_kind = 'input') "
                        + "OR (role = 'assistant' AND is_final = 1)) "
                        + "AND (event_seq IS NULL OR event_seq > ?) "
                        + "ORDER BY created_at ASC LIMIT 200",
                owner, sessionId, watermark);
        long maxSeq = watermark;
        StringBuilder note = new StringBuilder();
        for (Map<String, Object> message : messages) {
            if (message.get("event_seq") instanceof Number n) {
                maxSeq = Math.max(maxSeq, n.longValue());
            }
            String body = String.valueOf(message.get("body_text"));
            if (body == null || body.isBlank() || "null".equals(body)) {
                continue;
            }
            String label = "user".equals(message.get("role")) ? "用户" : "结论";
            note.append("- **").append(label).append("**: ")
                    .append(truncate(body.replaceAll("\\s+", " ").trim(), 300))
                    .append("\n");
        }
        String workId = "memory-capture-" + UUID.randomUUID();
        if (!note.isEmpty()) {
            LocalDate today = LocalDate.now(ZONE);
            String path = MemoryPaths.dailyNotePath(today);
            appendDailyNote(owner, path, sessionId, note.toString());
            jdbc.update("INSERT INTO runtime_summaries (summary_id, owner_user_id, "
                            + "summary_kind, source_key, summary_text, status, created_at) "
                            + "VALUES (?, ?, 'memory', ?, ?, 'active', NOW(3)) "
                            + "ON DUPLICATE KEY UPDATE summary_text = VALUES(summary_text), "
                            + "status = 'active'",
                    UUID.randomUUID().toString(), owner,
                    sessionId + ":" + today, truncate(note.toString(), 4000));
        }
        jdbc.update("UPDATE agent_session_memory_capture_deadlines "
                        + "SET watermark_event_seq = ?, state = 'done', last_work_id = ?, "
                        + "updated_at = NOW(3) WHERE deadline_id = ?",
                maxSeq, workId, deadline.get("deadline_id"));
        MemoryIndexPort port = memoryIndexPortProvider.getIfAvailable();
        if (port != null) {
            port.recordForkWork(owner, sessionId, null, "distill", "completed",
                    "{\"messages\":" + messages.size() + ",\"watermark\":" + maxSeq + "}",
                    null);
        }
    }

    private void appendDailyNote(String owner, String path, String sessionId, String note) {
        HomeFileClient client = homeFileClientProvider.getIfAvailable();
        if (client == null || !client.isAvailable()) {
            return;
        }
        String existing = null;
        try {
            HomeFileClient.HomeRead read = client.read(owner, path, "",
                    HomeFileClient.ReadOptions.bytes(0, 1024L * 1024));
            existing = read != null && read.exists() ? read.content() : null;
        } catch (RuntimeException ignored) {
            // 不存在按新建处理
        }
        String header = "# " + LocalDate.now(ZONE) + " 每日笔记\n\n";
        String section = "## 会话 " + sessionId + "（"
                + LocalDateTime.now(ZONE).withNano(0) + " 蒸馏）\n\n" + note + "\n";
        String content = (existing == null || existing.isBlank() ? header : existing + "\n")
                + section;
        client.write(owner, path, "", new HomeFileClient.WriteOptions(
                content, null, UUID.randomUUID().toString(), sessionId));
        MemoryIndexPort port = memoryIndexPortProvider.getIfAvailable();
        if (port != null) {
            port.onMemoryFileWritten(owner, path, sessionId, "distill");
        }
    }

    private static String truncate(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }
}
