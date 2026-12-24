package org.wwz.ai.infrastructure.hotspot.source;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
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
import java.util.List;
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
