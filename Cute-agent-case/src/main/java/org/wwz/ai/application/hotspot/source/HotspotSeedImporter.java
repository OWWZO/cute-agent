package org.wwz.ai.application.hotspot.source;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.source.SourceConfigValidator;
import org.wwz.ai.domain.hotspot.source.SourceIdentity;
import org.wwz.ai.domain.hotspot.source.port.HotspotSourceRepository;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.SourceHealth;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

/**
 * 首次启动导入示范信源：配置按六类信源校验，按 ID 与抓取入口判重，已存在的信源不覆盖。
 */
@Slf4j
@Service
public class HotspotSeedImporter {

    private static final String SEED_RESOURCE = "hotspot/sources.json";

    private final HotspotSourceRepository sourceRepository;

    public HotspotSeedImporter(HotspotSourceRepository sourceRepository) {
        this.sourceRepository = sourceRepository;
    }

    public int loadIfAbsent() {
        try (InputStream in = Thread.currentThread().getContextClassLoader()
                .getResourceAsStream(SEED_RESOURCE)) {
            if (in == null) {
                log.info("Hotspot seed sources not found at {}", SEED_RESOURCE);
                return 0;
            }
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            JSONObject root = JSON.parseObject(json);
            JSONArray sources = root == null ? null : root.getJSONArray("sources");
            if (sources == null || sources.isEmpty()) {
                return 0;
            }
            Set<String> knownIds = new HashSet<>();
            Set<String> knownIdentities = new HashSet<>();
            for (Source existing : sourceRepository.listAll()) {
                knownIds.add(existing.getId());
                knownIdentities.add(SourceIdentity.duplicateKey(existing));
            }
            int imported = 0;
            for (Object raw : sources) {
                if (!(raw instanceof JSONObject item)) {
                    continue;
                }
                Source source = toSource(item);
                SourceConfigValidator.assertSupportedConfig(source.getKind(), source.getConfig());
                String identity = SourceIdentity.duplicateKey(source);
                if (knownIds.contains(source.getId()) || knownIdentities.contains(identity)) {
                    continue;
                }
                sourceRepository.insert(source);
                knownIds.add(source.getId());
                knownIdentities.add(identity);
                imported++;
            }
            return imported;
        } catch (Exception e) {
            throw new IllegalStateException("failed to load hotspot seed sources", e);
        }
    }

    private static Source toSource(JSONObject item) {
        String id = item.getString("id");
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("seed source id is required");
        }
        SourceKind kind = parseSourceKind(item.getString("kind"));
        Object config = item.get("config");
        return Source.builder()
                .id(id.trim())
                .name(item.getString("name"))
                .kind(kind)
                .config(config == null ? new JSONObject() : config)
                .tags(item.get("tags"))
                .ownerEntityId(item.getString("owner_entity_id"))
                .tier(parseTier(item.getString("tier")))
                .selectionClass(item.getString("selection_class"))
                .participationMode(parseParticipation(item.getString("participation_mode")))
                .signalGroupId(item.getString("signal_group_id"))
                .uses(item.get("uses"))
                .intervalMinutes(item.getIntValue("interval_minutes") > 0
                        ? item.getIntValue("interval_minutes") : 30)
                .siteFulltext(item.getBooleanValue("site_fulltext"))
                .syndicateFulltext(item.getBooleanValue("syndicate_fulltext"))
                .enabled(!item.containsKey("enabled") || item.getBooleanValue("enabled"))
                .health(SourceHealth.UNKNOWN)
                .failCount(0)
                .build();
    }

    private static SourceKind parseSourceKind(String value) {
        for (SourceKind kind : SourceKind.values()) {
            if (kind.value().equals(value)) {
                return kind;
            }
        }
        throw new IllegalArgumentException("unknown source kind: " + value);
    }

    private static Tier parseTier(String value) {
        if (value == null) {
            return Tier.T2;
        }
        for (Tier tier : Tier.values()) {
            if (tier.value().equals(value)) {
                return tier;
            }
        }
        throw new IllegalArgumentException("unknown source tier: " + value);
    }

    private static ParticipationMode parseParticipation(String value) {
        if (value == null) {
            return ParticipationMode.EDITORIAL;
        }
        for (ParticipationMode mode : ParticipationMode.values()) {
            if (mode.value().equals(value)) {
                return mode;
            }
        }
        throw new IllegalArgumentException("unknown participation mode: " + value);
    }
}
