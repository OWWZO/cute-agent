package org.wwz.ai.infrastructure.hotspot.source;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.alibaba.fastjson.JSON;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.source.port.HotspotSourceRepository;
import org.wwz.ai.infrastructure.hotspot.dao.source.HotspotFetchRunMapper;
import org.wwz.ai.infrastructure.hotspot.dao.source.HotspotFetchRunPO;
import org.wwz.ai.infrastructure.hotspot.dao.source.HotspotSourceMapper;
import org.wwz.ai.infrastructure.hotspot.dao.source.HotspotSourcePO;
import org.wwz.ai.types.hotspot.enums.FetchRunStatus;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.SourceHealth;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotSourceRepositoryAdapter implements HotspotSourceRepository {

    private final HotspotSourceMapper mapper;
    private final HotspotFetchRunMapper fetchRunMapper;

    public HotspotSourceRepositoryAdapter(HotspotSourceMapper mapper,
                                          HotspotFetchRunMapper fetchRunMapper) {
        this.mapper = mapper;
        this.fetchRunMapper = fetchRunMapper;
    }

    @Override
    public boolean existsById(String id) {
        return mapper.selectById(id) != null;
    }

    @Override
    public void insert(Source source) {
        mapper.insert(toPO(source));
    }

    @Override
    public Optional<Source> findById(String id) {
        return Optional.ofNullable(mapper.selectById(id)).map(this::toSource);
    }

    @Override
    public List<Source> listEnabled() {
        return mapper.selectList(new QueryWrapper<HotspotSourcePO>()
                .eq("enabled", true)
                .orderByAsc("id")).stream().map(this::toSource).toList();
    }

    @Override
    public List<Source> listAll() {
        return mapper.selectList(new QueryWrapper<HotspotSourcePO>().orderByAsc("id"))
                .stream().map(this::toSource).toList();
    }

    @Override
    public List<Source> listDue(Instant now) {
        return mapper.selectList(new QueryWrapper<HotspotSourcePO>()
                .eq("enabled", true)
                .and(w -> w.isNull("next_fetch_at").or().le("next_fetch_at", utc(now)))
                .orderByAsc("next_fetch_at")
                .orderByAsc("id")).stream().map(this::toSource).toList();
    }

    @Override
    public void update(Source source) {
        HotspotSourcePO po = toPO(source);
        po.setCreatedAt(null);
        mapper.updateById(po);
    }

    @Override
    public List<AdaptiveRow> listAdaptiveRows(Instant now) {
        List<Map<String, Object>> rows = mapper.selectAdaptiveCadence(
                utc(now.minusSeconds(7 * 86400L)),
                utc(now.minusSeconds(14 * 86400L)),
                utc(now.minusSeconds(30 * 86400L)));
        List<AdaptiveRow> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Source source = Source.builder()
                    .id(string(row, "id"))
                    .kind(parse(SourceKind.class, string(row, "kind")))
                    .tier(parse(Tier.class, string(row, "tier")))
                    .participationMode(parse(ParticipationMode.class, string(row, "participation_mode")))
                    .config(parseJson(row.get("config")))
                    .uses(parseJson(row.get("uses")))
                    .intervalMinutes(number(row, "interval_minutes", 30))
                    .enabled(true)
                    .createdAt(toInstant(localDateTime(row.get("created_at"))))
                    .build();
            out.add(new AdaptiveRow(source, number(row, "recent7", 0) / 7.0,
                    number(row, "dormant14", 0) > 0, number(row, "dormant30", 0) > 0));
        }
        return out;
    }

    @Override
    public int updateInterval(String sourceId, int intervalMinutes, Instant now) {
        return mapper.updateInterval(sourceId, intervalMinutes,
                utc(now.plusSeconds(intervalMinutes * 60L)));
    }

    @Override
    public Long insertFetchRun(String sourceId, Instant startedAt) {
        HotspotFetchRunPO po = new HotspotFetchRunPO();
        po.setSourceId(sourceId);
        po.setStartedAt(utc(startedAt));
        po.setStatus(FetchRunStatus.RUNNING.value());
        po.setFoundCount(0);
        po.setNewCount(0);
        fetchRunMapper.insert(po);
        return po.getId();
    }

    @Override
    public void finishFetchRun(Long runId, FetchRunStatus status, int foundCount, int newCount,
                               String error, Object detail) {
        if (runId == null) {
            return;
        }
        HotspotFetchRunPO po = fetchRunMapper.selectById(runId);
        if (po == null) {
            return;
        }
        po.setFinishedAt(utc(Instant.now()));
        po.setStatus(status == null ? FetchRunStatus.FAILED.value() : status.value());
        po.setFoundCount(foundCount);
        po.setNewCount(newCount);
        po.setError(error);
        po.setDetail(detail);
        fetchRunMapper.updateById(po);
    }

    private HotspotSourcePO toPO(Source source) {
        HotspotSourcePO po = new HotspotSourcePO();
        po.setId(source.getId());
        po.setName(source.getName());
        po.setKind(source.getKind() == null ? null : source.getKind().value());
        po.setConfig(source.getConfig() == null ? java.util.Map.of() : source.getConfig());
        po.setTags(source.getTags() == null ? java.util.List.of() : source.getTags());
        po.setOwnerEntityId(source.getOwnerEntityId());
        po.setTier(source.getTier() == null ? null : source.getTier().value());
        po.setSelectionClass(source.getSelectionClass());
        po.setParticipationMode(source.getParticipationMode() == null ? null : source.getParticipationMode().value());
        po.setSignalGroupId(source.getSignalGroupId());
        po.setUses(source.getUses());
        po.setIntervalMinutes(source.getIntervalMinutes());
        po.setSiteFulltext(source.isSiteFulltext());
        po.setSyndicateFulltext(source.isSyndicateFulltext());
        po.setEnabled(source.isEnabled());
        po.setHealth(source.getHealth() == null ? SourceHealth.UNKNOWN.value() : source.getHealth().value());
        po.setFailCount(source.getFailCount());
        po.setLastFetchAt(utc(source.getLastFetchAt()));
        po.setLastOkAt(utc(source.getLastOkAt()));
        po.setLastError(source.getLastError());
        po.setCursor(source.getCursor());
        po.setNextFetchAt(utc(source.getNextFetchAt()));
        po.setIconUrl(source.getIconUrl());
        po.setIconCheckedAt(utc(source.getIconCheckedAt()));
        po.setCreatedAt(utc(source.getCreatedAt() == null ? Instant.now() : source.getCreatedAt()));
        po.setUpdatedAt(utc(source.getUpdatedAt() == null ? Instant.now() : source.getUpdatedAt()));
        return po;
    }

    private Source toSource(HotspotSourcePO po) {
        return Source.builder()
                .id(po.getId())
                .name(po.getName())
                .kind(parse(SourceKind.class, po.getKind()))
                .config(po.getConfig())
                .tags(po.getTags())
                .ownerEntityId(po.getOwnerEntityId())
                .tier(parse(Tier.class, po.getTier()))
                .selectionClass(po.getSelectionClass())
                .participationMode(parse(ParticipationMode.class, po.getParticipationMode()))
                .signalGroupId(po.getSignalGroupId())
                .uses(po.getUses())
                .intervalMinutes(po.getIntervalMinutes() == null ? 30 : po.getIntervalMinutes())
                .siteFulltext(Boolean.TRUE.equals(po.getSiteFulltext()))
                .syndicateFulltext(Boolean.TRUE.equals(po.getSyndicateFulltext()))
                .enabled(Boolean.TRUE.equals(po.getEnabled()))
                .health(parse(SourceHealth.class, po.getHealth()))
                .failCount(po.getFailCount() == null ? 0 : po.getFailCount())
                .lastFetchAt(toInstant(po.getLastFetchAt()))
                .lastOkAt(toInstant(po.getLastOkAt()))
                .lastError(po.getLastError())
                .cursor(po.getCursor())
                .nextFetchAt(toInstant(po.getNextFetchAt()))
                .iconUrl(po.getIconUrl())
                .iconCheckedAt(toInstant(po.getIconCheckedAt()))
                .createdAt(toInstant(po.getCreatedAt()))
                .updatedAt(toInstant(po.getUpdatedAt()))
                .build();
    }

    private static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant toInstant(LocalDateTime time) {
        return time == null ? null : time.toInstant(ZoneOffset.UTC);
    }

    private static String string(Map<String, Object> row, String key) {
        Object value = row.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static int number(Map<String, Object> row, String key, int fallback) {
        Object value = row.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        return value == null ? fallback : Integer.parseInt(String.valueOf(value));
    }

    private static LocalDateTime localDateTime(Object value) {
        if (value instanceof LocalDateTime time) {
            return time;
        }
        if (value instanceof java.sql.Timestamp time) {
            return time.toLocalDateTime();
        }
        if (value instanceof java.util.Date date) {
            return LocalDateTime.ofInstant(date.toInstant(), ZoneOffset.UTC);
        }
        return value == null ? null : LocalDateTime.parse(String.valueOf(value).replace(' ', 'T'));
    }

    private static Object parseJson(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map<?, ?> || value instanceof List<?>) {
            return value;
        }
        String text = value instanceof byte[] bytes
                ? new String(bytes, java.nio.charset.StandardCharsets.UTF_8)
                : String.valueOf(value);
        if (text.isBlank()) {
            return null;
        }
        Object parsed = JSON.parse(text);
        return parsed instanceof Map<?, ?> map ? new LinkedHashMap<>(map) : parsed;
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value) {
        if (value == null) {
            return null;
        }
        for (E constant : type.getEnumConstants()) {
            try {
                Object wire = constant.getClass().getMethod("value").invoke(constant);
                if (value.equals(wire)) {
                    return constant;
                }
            } catch (ReflectiveOperationException ignored) {
                // fall through
            }
            if (constant.name().equalsIgnoreCase(value)) {
                return constant;
            }
        }
        return null;
    }
}
