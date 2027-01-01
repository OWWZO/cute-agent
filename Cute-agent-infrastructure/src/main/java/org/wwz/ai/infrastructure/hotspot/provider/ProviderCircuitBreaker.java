package org.wwz.ai.infrastructure.hotspot.provider;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.hotspot.provider.HotspotProviderFailurePolicy;
import org.wwz.ai.domain.hotspot.provider.HotspotProviderHealthPort;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 持久化模型熔断与服务商暂停：状态写入 user_preferences，同进程线程和重启后保持一致。
 */
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class ProviderCircuitBreaker implements HotspotProviderHealthPort {

    private static final String CIRCUIT_PREFIX = "model.circuit.";
    private static final long FAILURE_WINDOW_MS = 5 * 60_000L;
    private static final long OPEN_MS = 5 * 60_000L;
    private static final int FAILURE_LIMIT = 10;
    private static final long PROBE_TIMEOUT_MS = 120_000L;
    private static final long PROVIDER_STOP_SECONDS = 900L;

    private final JdbcTemplate jdbc;

    public ProviderCircuitBreaker(@Qualifier("hotspotDataSource") DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Permit enter(String service) {
        String key = circuitKey(service);
        JSONObject state = loadForUpdate(key, "model.circuit");
        long now = System.currentTimeMillis();
        long openUntil = state.getLongValue("openUntil");
        long probeUntil = state.getLongValue("probeUntil");
        if (openUntil > now || probeUntil > now) {
            throw new HotspotException(HotspotErrorCode.UPSTREAM_UNAVAILABLE,
                    service + " temporarily paused after repeated transport failures");
        }
        boolean dirty = state.getIntValue("failures") > 0 || openUntil > 0;
        if (openUntil > 0) {
            String probe = UUID.randomUUID().toString();
            state.put("probe", probe);
            state.put("probeUntil", now + PROBE_TIMEOUT_MS);
            save(key, state, "model.circuit");
            return new Permit(probe, true);
        }
        return new Permit(null, dirty);
    }

    @Override
    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public void recordHealth(String service, Permit permit, boolean unavailable) {
        String key = circuitKey(service);
        JSONObject state = loadForUpdate(key, "model.circuit");
        long now = System.currentTimeMillis();
        long openUntil = state.getLongValue("openUntil");
        String currentProbe = state.getString("probe");
        String permitProbe = permit == null ? null : permit.probe();
        boolean probe = permitProbe != null && permitProbe.equals(currentProbe);
        if (openUntil > 0 && !probe) {
            return;
        }
        if (openUntil == 0 && permitProbe != null) {
            return;
        }
        if (!unavailable) {
            if (state.getIntValue("failures") > 0 || openUntil > 0) {
                save(key, closedState(), "model.circuit");
            }
            return;
        }
        long firstFailureAt = state.getLongValue("firstFailureAt");
        boolean expired = firstFailureAt == 0 || now - firstFailureAt > FAILURE_WINDOW_MS;
        int failures = (expired ? 0 : state.getIntValue("failures")) + 1;
        long first = expired ? now : firstFailureAt;
        long nextOpenUntil = probe || failures >= FAILURE_LIMIT
                ? now + OPEN_MS : openUntil;
        JSONObject next = new JSONObject();
        next.put("failures", failures);
        next.put("firstFailureAt", first);
        next.put("openUntil", nextOpenUntil);
        next.put("probe", null);
        next.put("probeUntil", 0L);
        save(key, next, "model.circuit");
    }

    @Override
    public void assertNotStopped(String service, String model) {
        String key = stopKey(service, model);
        Object value = findSetting(key);
        if (value == null) {
            return;
        }
        JSONObject state = parseObject(value);
        long until = state == null ? 0L : state.getLongValue("until");
        if (until > System.currentTimeMillis()) {
            throw new HotspotException(HotspotErrorCode.BUDGET_EXHAUSTED,
                    service + " is paused after a provider refusal until " + Instant.ofEpochMilli(until));
        }
    }

    @Override
    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public void stopForRefusal(String service, String model) {
        String key = stopKey(service, model);
        long now = System.currentTimeMillis();
        JSONObject state = new JSONObject();
        state.put("until", now + PROVIDER_STOP_SECONDS * 1000L);
        state.put("refusedAt", now);
        jdbc.update("""
                INSERT INTO user_preferences
                    (preference_id, owner_user_id, preference_key, preference_value_json,
                     preference_scope, `key`, `value`, updated_by, updated_at)
                VALUES (UUID(), NULL, ?, CAST(? AS JSON), 'hotspot_setting',
                        ?, CAST(? AS JSON), 'receipts', UTC_TIMESTAMP(3))
                ON DUPLICATE KEY UPDATE `value` = VALUES(`value`),
                    preference_value_json = VALUES(preference_value_json),
                    updated_by = VALUES(updated_by), updated_at = UTC_TIMESTAMP(3)
                """, key, state.toJSONString(), key, state.toJSONString());
    }

    @Override
    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public void clearStopAfterSuccess(String service, String model, Instant attemptStartedAt) {
        if (attemptStartedAt == null) {
            return;
        }
        String key = stopKey(service, model);
        Object value = findSetting(key);
        JSONObject state = parseObject(value);
        long refusedAt = state == null ? 0L : state.getLongValue("refusedAt");
        if (refusedAt > 0 && refusedAt < attemptStartedAt.toEpochMilli()) {
            jdbc.update("DELETE FROM user_preferences WHERE preference_scope = 'hotspot_setting' AND `key` = ?", key);
        }
    }

    public JSONObject circuitState(String service) {
        JSONObject state = parseObject(findSetting(circuitKey(service)));
        return state == null ? closedState() : state;
    }

    private JSONObject loadForUpdate(String key, String updatedBy) {
        // 与预算行同一条根因：INSERT IGNORE 的重复键分支只拿共享锁，再 FOR UPDATE 升级排他锁时
        // 并发线程会互相等待成环。改成单条 ON DUPLICATE KEY UPDATE，直接拿到排他行锁。
        jdbc.update("INSERT INTO user_preferences "
                + "(preference_id, owner_user_id, preference_key, preference_value_json, "
                + "preference_scope, `key`, `value`, updated_by, updated_at) "
                + "VALUES (UUID(), NULL, ?, JSON_OBJECT(), 'hotspot_setting', ?, JSON_OBJECT(), ?, "
                + "UTC_TIMESTAMP(3)) ON DUPLICATE KEY UPDATE `value` = `value`",
                key, key, updatedBy);
        List<String> rows = jdbc.query("SELECT `value` FROM user_preferences WHERE preference_scope = 'hotspot_setting' AND `key` = ? FOR UPDATE",
                (rs, rowNum) -> rs.getString(1), key);
        if (rows.isEmpty()) {
            return closedState();
        }
        JSONObject state = parseObject(rows.get(0));
        return state == null ? closedState() : state;
    }

    private void save(String key, JSONObject state, String updatedBy) {
        jdbc.update("UPDATE user_preferences SET `value` = CAST(? AS JSON), "
                        + "preference_value_json = CAST(? AS JSON), updated_by = ?, "
                        + "updated_at = UTC_TIMESTAMP(3) "
                        + "WHERE preference_scope = 'hotspot_setting' AND `key` = ?",
                state.toJSONString(), state.toJSONString(), updatedBy, key);
    }

    private Object findSetting(String key) {
        List<String> rows = jdbc.query("SELECT `value` FROM user_preferences WHERE preference_scope = 'hotspot_setting' AND `key` = ?",
                (rs, rowNum) -> rs.getString(1), key);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static JSONObject parseObject(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof JSONObject object) {
            return object;
        }
        try {
            Object parsed = JSON.parse(String.valueOf(value));
            if (parsed instanceof JSONObject object) {
                return object;
            }
            if (parsed instanceof String text) {
                Object nested = JSON.parse(text);
                return nested instanceof JSONObject object ? object : null;
            }
        } catch (RuntimeException ignored) {
            return null;
        }
        return null;
    }

    private static JSONObject closedState() {
        JSONObject state = new JSONObject();
        state.put("failures", 0);
        state.put("firstFailureAt", 0L);
        state.put("openUntil", 0L);
        state.put("probe", null);
        state.put("probeUntil", 0L);
        return state;
    }

    private static String circuitKey(String service) {
        return CIRCUIT_PREFIX + service;
    }

    private static String stopKey(String service, String model) {
        return HotspotProviderFailurePolicy.stopKey(service, model);
    }
}
