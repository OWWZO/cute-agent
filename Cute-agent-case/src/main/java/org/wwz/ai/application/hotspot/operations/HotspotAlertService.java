package org.wwz.ai.application.hotspot.operations;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminPort;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository.CollectionHealth;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository.QueueBacklog;
import org.wwz.ai.domain.hotspot.model.Budget;
import org.wwz.ai.domain.hotspot.operations.HotspotAlert;
import org.wwz.ai.domain.hotspot.operations.HotspotAlert.Level;
import org.wwz.ai.domain.hotspot.receipt.port.HotspotReceiptPort;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 运维告警扫描：信源大面积失败、长时间无新内容、心跳异常、队列积压和预算耗尽。
 * 同一告警键在恢复前保留首次发生时间，避免重复提醒。
 */
@Slf4j
@Service
public class HotspotAlertService {

    public static final String STATE_KEY = "alerts.state";
    public static final Duration QUIET_AFTER = Duration.ofMinutes(360);
    public static final Duration QUIET_WHILE_FETCHING_AFTER = Duration.ofMinutes(720);
    public static final Duration HEARTBEAT_STALE_AFTER = Duration.ofMinutes(30);
    public static final Duration QUEUE_WAIT_AFTER = Duration.ofHours(2);
    public static final int FAILING_SOURCES = 50;
    public static final double FAILING_SHARE = 0.15;

    private final HotspotAdminRepository adminRepository;
    private final HotspotAdminPort adminPort;
    private final HotspotReceiptPort receiptPort;

    public HotspotAlertService(HotspotAdminRepository adminRepository,
                               HotspotAdminPort adminPort,
                               HotspotReceiptPort receiptPort) {
        this.adminRepository = adminRepository;
        this.adminPort = adminPort;
        this.receiptPort = receiptPort;
    }

    @Scheduled(fixedDelayString = "${hotspot.alert.interval-ms:600000}")
    public void scheduledScan() {
        List<HotspotAlert> alerts = scan();
        if (!alerts.isEmpty()) {
            log.warn("Hotspot alerts open: {}", alerts.stream().map(HotspotAlert::key).toList());
        }
    }

    public List<HotspotAlert> scan() {
        return scan(Instant.now());
    }

    public List<HotspotAlert> scan(Instant now) {
        Map<String, Map<String, Object>> previous = readState();
        Map<String, Map<String, Object>> next = new LinkedHashMap<>();
        List<HotspotAlert> result = new ArrayList<>();
        for (HotspotAlert alert : collect(now)) {
            Instant since = persistedSince(previous.get(alert.key()), alert.since(), now);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("since", since.toString());
            entry.put("level", alert.level().wire());
            next.put(alert.key(), entry);
            result.add(new HotspotAlert(alert.key(), alert.level(), alert.title(), alert.impact(),
                    alert.heals(), alert.action(), alert.detail(), since));
        }
        adminPort.saveSetting(STATE_KEY, next, "alerts");
        return result;
    }

    public List<HotspotAlert> collect(Instant now) {
        List<HotspotAlert> alerts = new ArrayList<>();
        CollectionHealth health = adminRepository.collectionHealth(now.minus(QUIET_AFTER));
        collectContentStall(alerts, health, now);
        collectSourceFailures(alerts, health);
        collectHeartbeat(alerts, now);
        collectQueueBacklog(alerts, now);
        collectBudgetExhausted(alerts, now);
        return alerts;
    }

    private void collectContentStall(List<HotspotAlert> alerts, CollectionHealth health, Instant now) {
        if (!health.hasEditorialSource()) {
            return;
        }
        Instant last = health.lastDiscoveredAt();
        Duration quietFor = last == null ? Duration.ofDays(2) : Duration.between(last, now);
        if (quietFor.compareTo(QUIET_AFTER) <= 0) {
            return;
        }
        if (quietFor.compareTo(QUIET_WHILE_FETCHING_AFTER) <= 0 && health.fetching()) {
            return;
        }
        alerts.add(new HotspotAlert("content.collect", Level.NOW,
                "网站停止收录新文章",
                last == null ? "读者看不到新文章：一天内没有收录任何文章"
                        : "读者看不到新文章：最后一篇收录于 " + last,
                "没有，需要检查采集、处理与出网线路",
                "检查后台任务、信源排程与抓取错误",
                "editorial 信源超过 " + QUIET_AFTER.toMinutes() + " 分钟没有新文章",
                last == null ? now : last));
    }

    private void collectSourceFailures(List<HotspotAlert> alerts, CollectionHealth health) {
        long enabled = health.enabledSources();
        long failing = health.failingSources();
        if (enabled < FAILING_SOURCES || failing < FAILING_SOURCES
                || failing < enabled * FAILING_SHARE) {
            return;
        }
        alerts.add(new HotspotAlert("content.fetch", Level.NOW,
                "大量信源抓取失败，这些信源的新文章进不来",
                "启用的 " + enabled + " 个信源里，有 " + failing + " 个处于失败状态",
                "出网线路或信源恢复后会按排程重新抓取，这段时间的新文章会晚到",
                "检查出网代理与信源抓取错误",
                "失败信源占 " + Math.round(failing * 100.0 / enabled) + "%",
                null));
    }

    private void collectHeartbeat(List<HotspotAlert> alerts, Instant now) {
        List<String> stale = new ArrayList<>();
        Instant earliest = null;
        for (String role : HotspotHeartbeatService.ROLES) {
            Optional<Object> raw = adminPort.findSetting("heartbeat." + role);
            if (raw.isEmpty()) {
                continue;
            }
            Instant at = parseInstant(raw.get());
            if (at == null || !at.isBefore(now.minus(HEARTBEAT_STALE_AFTER))) {
                continue;
            }
            stale.add(role);
            if (earliest == null || at.isBefore(earliest)) {
                earliest = at;
            }
        }
        if (stale.isEmpty()) {
            return;
        }
        alerts.add(new HotspotAlert("heartbeat", Level.NOW,
                "后台处理服务心跳异常",
                "新内容的采集、处理、推送和日报可能已暂停",
                "进程恢复并重新写入心跳后会自动恢复",
                "检查应用进程与调度线程状态",
                "超过 " + HEARTBEAT_STALE_AFTER.toMinutes() + " 分钟未更新心跳："
                        + String.join("、", stale),
                earliest));
    }

    private void collectQueueBacklog(List<HotspotAlert> alerts, Instant now) {
        Instant threshold = now.minus(QUEUE_WAIT_AFTER);
        for (QueueBacklog row : adminRepository.queueBacklog()) {
            if (!"pending".equals(row.status()) || row.oldestAvailableAt() == null
                    || !row.oldestAvailableAt().isBefore(threshold)) {
                continue;
            }
            alerts.add(new HotspotAlert("queue." + row.queue(), Level.LATER,
                    "后台任务排队超过 " + QUEUE_WAIT_AFTER.toHours() + " 小时：" + row.queue(),
                    row.count() + " 个任务等待处理",
                    "worker 恢复消费后会逐步清空",
                    "检查 worker 是否卡住或预算是否耗尽",
                    "最早任务等待自 " + row.oldestAvailableAt(),
                    row.oldestAvailableAt()));
        }
    }

    private void collectBudgetExhausted(List<HotspotAlert> alerts, Instant now) {
        Instant since = now.minus(Duration.ofDays(1));
        for (Budget budget : adminRepository.listBudgets()) {
            if (budget.getPerDay() <= 0) {
                continue;
            }
            int used = receiptPort.countAttemptsSince(budget.getService(), since);
            if (used < budget.getPerDay()) {
                continue;
            }
            alerts.add(new HotspotAlert("budget.day." + budget.getService(), Level.LATER,
                    budget.getService() + " 过去 24 小时的调用额度用完了",
                    "依赖该服务的处理步骤会暂时停止",
                    "会，额度按 24 小时滚动恢复",
                    "如果经常出现，再决定是否调高额度",
                    "24 小时内 " + used + " 次，上限 " + budget.getPerDay(),
                    null));
        }
    }

    private Map<String, Map<String, Object>> readState() {
        Optional<Object> raw = adminPort.findSetting(STATE_KEY);
        if (raw.isEmpty()) {
            return Map.of();
        }
        Object value = raw.get();
        JSONObject json = null;
        if (value instanceof Map<?, ?> map) {
            json = new JSONObject();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null) {
                    json.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
        } else if (value instanceof String text && !text.isBlank()) {
            try {
                json = JSON.parseObject(text);
            } catch (RuntimeException ignored) {
                json = null;
            }
        }
        if (json == null) {
            return Map.of();
        }
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (String key : json.keySet()) {
            Object entry = json.get(key);
            if (entry instanceof Map<?, ?> map) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    if (e.getKey() != null) {
                        row.put(String.valueOf(e.getKey()), e.getValue());
                    }
                }
                out.put(key, row);
            }
        }
        return out;
    }

    private static Instant persistedSince(Map<String, Object> prior, Instant fallback, Instant now) {
        if (prior != null) {
            Instant parsed = parseInstant(prior.get("since"));
            if (parsed != null) {
                return parsed;
            }
        }
        return fallback == null ? now : fallback;
    }

    private static Instant parseInstant(Object value) {
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof java.util.Date date) {
            return date.toInstant();
        }
        if (value instanceof Number number) {
            return Instant.ofEpochMilli(number.longValue());
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Instant.parse(text.trim());
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }
}
