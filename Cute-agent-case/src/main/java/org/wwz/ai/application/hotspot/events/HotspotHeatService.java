package org.wwz.ai.application.hotspot.events;

import org.springframework.stereotype.Service;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.StorySignalRecord;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.SourceClock;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 事件热度：48 小时窗口、24 小时半衰期、同一独立参与者只计一次、按来源时间（而非采集时间）衰减。
 */
@Service
public class HotspotHeatService {

    public static final int HEAT_WINDOW_HOURS = 48;
    public static final int HALF_LIFE_HOURS = 24;
    public static final int TREND_LOOKBACK_HOURS = 6;
    public static final int MIN_PARTICIPANTS = 2;
    public static final int MIN_EDITORIAL_PARTICIPANTS = 1;

    private final HotspotEventRepository events;
    private final HotspotPublicationRepository publications;

    public HotspotHeatService(HotspotEventRepository events,
                              HotspotPublicationRepository publications) {
        this.events = events;
        this.publications = publications;
    }

    public Map<Long, HeatSnapshot> heatForAll(Instant at) {
        Instant since = at.minus(Duration.ofHours(HEAT_WINDOW_HOURS + TREND_LOOKBACK_HOURS));
        Set<String> behind = behindSources(events.listSourceClocks(), at);
        List<StorySignalRecord> signals = events.listStorySignalsSince(since);
        Map<String, Source> sources = new HashMap<>();
        Map<Long, Map<String, List<Observation>>> byStory = new LinkedHashMap<>();
        for (StorySignalRecord signal : signals) {
            if (signal.observedAt() == null || !signal.observedAt().isAfter(since)
                    || signal.observedAt().isAfter(at)) {
                continue;
            }
            Source source = sources.computeIfAbsent(signal.sourceId(),
                    id -> publications.findSource(id).orElse(null));
            if (source == null || source.getParticipationMode() == ParticipationMode.ISOLATED) {
                continue;
            }
            String kind = source.getParticipationMode() == ParticipationMode.EDITORIAL
                    ? "editorial" : "signal";
            Instant sourceSince = signal.sourceSince() != null
                    ? signal.sourceSince() : source.getCreatedAt();
            byStory.computeIfAbsent(signal.storyId(), ignored -> new LinkedHashMap<>())
                    .computeIfAbsent(signal.participantKey(), ignored -> new ArrayList<>())
                    .add(new Observation(signal.observedAt(), kind, signal.sourceId(),
                            source.getName(), source.getTier() == null ? null : source.getTier().value(),
                            sourceSince));
        }
        Map<Long, HeatSnapshot> out = new LinkedHashMap<>();
        for (Map.Entry<Long, Map<String, List<Observation>>> entry : byStory.entrySet()) {
            HeatSnapshot snapshot = snapshot(entry.getKey(), entry.getValue(), at, behind);
            if (snapshot.participants() > 0) {
                out.put(entry.getKey(), snapshot);
            }
        }
        return out;
    }

    public HeatSnapshot heatForStory(long storyId, Instant at) {
        return heatForAll(at).getOrDefault(storyId, new HeatSnapshot(
                storyId, 0d, 0d, 0d, 0d, 0, 0, 0, 0, 0, 0, List.of()));
    }

    public int snapshotHourly(Instant at) {
        Instant hour = at.truncatedTo(ChronoUnit.HOURS);
        Map<Long, HeatSnapshot> rows = heatForAll(hour);
        int saved = 0;
        for (HeatSnapshot row : rows.values()) {
            events.upsertStoryHeatHourly(row.storyId(), hour, heatIndex(row.heat()),
                    row.participants(), String.valueOf(row.editorialParticipants()),
                    row.behindParticipants() == 0);
            saved++;
        }
        return saved;
    }

    public static double heatIndex(double heat) {
        return Math.round(heat * 100d) / 10d;
    }

    private HeatSnapshot snapshot(long storyId, Map<String, List<Observation>> participants,
                                  Instant at, Set<String> behind) {
        Instant windowStart = at.minus(Duration.ofHours(HEAT_WINDOW_HOURS));
        Instant prev = at.minus(Duration.ofHours(TREND_LOOKBACK_HOURS));
        Instant prevStart = prev.minus(Duration.ofHours(HEAT_WINDOW_HOURS));
        double heat = 0d;
        double heatPrev = 0d;
        double heatObs = 0d;
        double heatPrevObs = 0d;
        int count = 0;
        int editorial = 0;
        int signal = 0;
        int recent6h = 0;
        int behindParticipants = 0;
        int uncomparable = 0;
        List<Participant> active = new ArrayList<>();
        for (Map.Entry<String, List<Observation>> entry : participants.entrySet()) {
            Observation lastNow = null;
            Observation lastEditorial = null;
            Observation lastPrev = null;
            boolean hadEditorial = false;
            boolean participantBehind = false;
            boolean late = false;
            Instant firstNow = null;
            List<Observation> observations = entry.getValue().stream()
                    .sorted(Comparator.comparing(Observation::at))
                    .toList();
            for (Observation observation : observations) {
                if (observation.at().isAfter(at)) {
                    continue;
                }
                if (behind.contains(observation.sourceId())) {
                    participantBehind = true;
                }
                if (observation.sourceSince() != null
                        && observation.sourceSince().isAfter(prevStart)) {
                    late = true;
                }
                if (observation.at().isAfter(windowStart)) {
                    if (firstNow == null) {
                        firstNow = observation.at();
                    }
                    lastNow = observation;
                    if ("editorial".equals(observation.kind())) {
                        hadEditorial = true;
                        lastEditorial = observation;
                    }
                }
                if (!observation.at().isAfter(prev) && observation.at().isAfter(prevStart)) {
                    lastPrev = observation;
                }
            }
            boolean comparable = !participantBehind && !late;
            if (lastNow != null) {
                double decayNow = decay(at, lastNow.at());
                heat += decayNow;
                count++;
                if (hadEditorial) {
                    editorial++;
                } else {
                    signal++;
                }
                if (comparable) {
                    heatObs += decayNow;
                }
                if (firstNow != null && firstNow.isAfter(prev)) {
                    recent6h++;
                }
                if (participantBehind) {
                    behindParticipants++;
                }
                Observation face = lastEditorial != null ? lastEditorial : lastNow;
                active.add(new Participant(entry.getKey(), face.sourceId(),
                        face.name(), hadEditorial ? "editorial" : "signal", face.tier(),
                        face.at()));
            }
            if (lastPrev != null) {
                double decayPrev = decay(prev, lastPrev.at());
                heatPrev += decayPrev;
                if (comparable) {
                    heatPrevObs += decayPrev;
                }
            }
            if ((lastNow != null || lastPrev != null) && !comparable) {
                uncomparable++;
            }
        }
        active.sort(Comparator.comparing((Participant p) -> !"editorial".equals(p.kind()))
                .thenComparingInt(p -> tierRank(p.tier()))
                .thenComparing(Comparator.comparing(Participant::at).reversed()));
        return new HeatSnapshot(storyId, heat, heatPrev, heatObs, heatPrevObs,
                count, editorial, signal, behindParticipants, uncomparable, recent6h,
                List.copyOf(active));
    }

    private static Set<String> behindSources(List<SourceClock> clocks, Instant at) {
        Set<String> behind = new LinkedHashSet<>();
        for (SourceClock clock : clocks) {
            long graceMinutes = Math.max(clock.intervalMinutes() * 3L, 90L);
            if (clock.lastOkAt() == null
                    || clock.lastOkAt().isBefore(at.minus(Duration.ofMinutes(graceMinutes)))) {
                behind.add(clock.id());
            }
        }
        return behind;
    }

    private static double decay(Instant at, Instant observedAt) {
        double hours = Duration.between(observedAt, at).toMillis() / 3_600_000d;
        return Math.pow(0.5d, hours / HALF_LIFE_HOURS);
    }

    public static int tierRank(String tier) {
        if ("T1".equals(tier)) {
            return 0;
        }
        if ("T1_5".equals(tier)) {
            return 1;
        }
        if ("T2".equals(tier)) {
            return 2;
        }
        return 3;
    }

    private record Observation(Instant at, String kind, String sourceId,
                               String name, String tier, Instant sourceSince) {
    }

    public record Participant(String participantKey, String sourceId, String name,
                              String kind, String tier, Instant at) {
    }

    public record HeatSnapshot(long storyId, double heat, double heatPrev,
                               double heatObs, double heatPrevObs,
                               int participants, int editorialParticipants,
                               int signalParticipants, int behindParticipants,
                               int uncomparable, int recent6h,
                               List<Participant> activeParticipants) {
    }
}
