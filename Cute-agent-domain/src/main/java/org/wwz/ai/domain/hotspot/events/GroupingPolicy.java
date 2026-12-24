package org.wwz.ai.domain.hotspot.events;

import lombok.Builder;
import lombok.Value;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 冲突保护单调 Union-Find（CG-UF）与事件/信号挂接阈值。
 * 规则只合并不拆分，硬冲突阻止合并；灰区交给后台模型按四分类裁决。
 */
public final class GroupingPolicy {

    public static final double FACT_AUTO_COS = 0.878;
    public static final double FACT_AUTO_PV_COS = 0.858;
    public static final double FACT_AUTO_ULTRA_COS = 0.905;
    public static final double FACT_AUTO_SIM = 0.24;
    public static final double ARTIFACT_MIN_COS = 0.60;
    public static final int FACT_MAX_HOURS = 72;
    public static final int FACT_SPAN_MAX_DAYS = 14;
    public static final double FACT_GRAY_COS = 0.790;
    public static final double FACT_GRAY_SIM = 0.20;
    public static final double FACT_GRAY_ULTRA_COS = 0.850;
    public static final int FACT_GRAY_MAX_HOURS = 96;
    public static final double DIFF_OCC_FACT_GRAY_COS = 0.886;
    public static final double STORY_AUTO_PV_COS = 0.772;
    public static final double STORY_GRAY_COS = 0.754;
    public static final double STORY_GRAY_SIM = 0.34;
    public static final int STORY_MAX_DAYS = 60;
    public static final double SIGNAL_MIN_COS = 0.735;
    public static final double SIGNAL_AUTO_COS = 0.886;
    public static final double SIGNAL_AUTO_MARGIN = 0.06;
    public static final double SIGNAL_LAUNCH_BOOST_COS = 0.790;
    public static final double SELECTION_MIN_COS = 0.62;
    public static final double SELECTION_DEEP_BODY_COS = 0.850;
    public static final double INDEPENDENT_ECHO_COS = 0.810;

    public static final double GRAY_SAME_OCC_MIN_CONF = 0.78;
    public static final double GRAY_SAME_STORY_MIN_CONF = 0.82;

    public enum FactAttachKind {AUTO_MERGE, GRAY_FACT, NO_FACT_MATCH}

    public enum StoryAttachKind {ATTACH_STORY, GRAY_STORY, NEW_STORY}

    public enum SignalAttachKind {AUTO_ATTACH, GRAY_SIGNAL, REJECT}

    public enum GrayMode {FACT, STORY}

    public enum GrayVerdict {SAME_OCCURRENCE, SAME_STORY, UNRELATED, ROUNDUP}

    @Value
    @Builder
    public static class IndexedFact {
        long factId;
        long storyId;
        String factTitle;
        CanonicalSignature signature;
        Int8Vector centroid;
        List<Int8Vector> repVecs;
        Long minMs;
        Long maxMs;
        int sourceCount;
        boolean firstParty;
        boolean launch;
        boolean dateOnly;
        boolean selected;
    }

    @Value
    @Builder
    public static class StoryCandidate {
        long storyId;
        long coreFactId;
        CanonicalSignature coreSignature;
        Int8Vector centroid;
        List<Int8Vector> repVecs;
        Long minMs;
        Long maxMs;
        int sourceCount;
        boolean firstParty;
        boolean launch;
        boolean dateOnly;
        boolean selected;
    }

    public record ScoredCandidate(long factId, long storyId, double cos, double sim,
                                  ConflictLevel conflict, String conflictReason) {
    }

    public record FactAttachPlan(FactAttachKind kind, List<Long> mergeFactIds,
                                 List<ScoredCandidate> grayCandidates,
                                 List<ScoredCandidate> scored) {
    }

    public record StoryAttachPlan(StoryAttachKind kind, Long storyId, Long coreFactId,
                                  List<StoryCandidate> grayCandidates) {
    }

    public record SignalTarget(long storyId, long factId, double score) {
    }

    public record SignalAttachPlan(SignalAttachKind kind, SignalTarget target,
                                   List<SignalTarget> topCandidates) {
    }

    public record GrayDecision(GrayVerdict verdict, double confidence, String reason) {
        public static GrayDecision of(GrayVerdict verdict, double confidence, String reason) {
            return new GrayDecision(verdict, confidence, reason);
        }
    }

    private GroupingPolicy() {
    }

    public static FactAttachPlan evaluateFactAttach(CanonicalSignature query, Int8Vector queryVec,
                                                    List<IndexedFact> candidates) {
        if (query.isRoundup()) {
            return new FactAttachPlan(FactAttachKind.NO_FACT_MATCH, List.of(), List.of(), List.of());
        }
        List<ScoredCandidate> scored = new ArrayList<>();
        List<ScoredCandidate> auto = new ArrayList<>();
        List<ScoredCandidate> gray = new ArrayList<>();
        for (IndexedFact candidate : candidates == null ? List.<IndexedFact>of() : candidates) {
            if (candidate.getSignature() == null) {
                continue;
            }
            TextSignature.Conflict conflict = TextSignature.hardConflictCheck(query, candidate.getSignature());
            double cos = factCosine(queryVec, candidate);
            double sim = TextSignature.bilingualSim(query, candidate.getSignature());
            ScoredCandidate row = new ScoredCandidate(candidate.getFactId(), candidate.getStoryId(),
                    cos, sim, conflict.level(), conflict.reason());
            scored.add(row);
            long effectiveMs = query.getEffMs() == null ? 0L : query.getEffMs();
            boolean withinTime = candidate.getMinMs() == null || candidate.getMaxMs() == null
                    || withinDays(effectiveMs, candidate.getMinMs(), candidate.getMaxMs(), FACT_SPAN_MAX_DAYS);
            boolean sharedPv = TextSignature.hasSharedSpecificSlot(query, candidate.getSignature(), List.of("PV:"));
            double autoThreshold = sharedPv ? FACT_AUTO_PV_COS : FACT_AUTO_COS;
            boolean autoCompatible = conflict.level() == null && withinTime
                    && ((cos >= autoThreshold && sim >= FACT_AUTO_SIM)
                    || cos >= FACT_AUTO_ULTRA_COS
                    || cos >= ARTIFACT_MIN_COS && TextSignature.hasSharedSpecificSlot(query, candidate.getSignature(), List.of("A:")));
            if (autoCompatible) {
                auto.add(row);
            } else if (conflict.level() == null || conflict.level() == ConflictLevel.DIFF_OCC
                    && cos >= DIFF_OCC_FACT_GRAY_COS) {
                boolean grayTime = candidate.getMinMs() == null || candidate.getMaxMs() == null
                        || withinDays(effectiveMs, candidate.getMinMs(), candidate.getMaxMs(), FACT_SPAN_MAX_DAYS);
                if (grayTime && ((cos >= FACT_GRAY_COS && sim >= FACT_GRAY_SIM)
                        || cos >= FACT_GRAY_ULTRA_COS)) {
                    gray.add(row);
                }
            }
        }
        auto.sort(Comparator.comparingDouble(ScoredCandidate::cos).reversed()
                .thenComparing(Comparator.comparingDouble(ScoredCandidate::sim).reversed())
                .thenComparingLong(ScoredCandidate::factId));
        gray.sort(Comparator.comparingDouble(ScoredCandidate::cos).reversed()
                .thenComparing(Comparator.comparingDouble(ScoredCandidate::sim).reversed())
                .thenComparingLong(ScoredCandidate::factId));
        if (!auto.isEmpty()) {
            List<Long> ids = new ArrayList<>();
            Set<Long> seen = new LinkedHashSet<>();
            for (ScoredCandidate row : auto) {
                if (seen.add(row.factId())) {
                    ids.add(row.factId());
                }
            }
            return new FactAttachPlan(FactAttachKind.AUTO_MERGE, List.copyOf(ids),
                    List.copyOf(gray.subList(0, Math.min(3, gray.size()))), List.copyOf(scored));
        }
        if (!gray.isEmpty()) {
            return new FactAttachPlan(FactAttachKind.GRAY_FACT, List.of(),
                    List.copyOf(gray.subList(0, Math.min(3, gray.size()))), List.copyOf(scored));
        }
        return new FactAttachPlan(FactAttachKind.NO_FACT_MATCH, List.of(), List.of(), List.copyOf(scored));
    }

    public static StoryAttachPlan evaluateStoryAttach(CanonicalSignature query, Int8Vector queryVec,
                                                      List<StoryCandidate> candidates) {
        if (query.isRoundup() || candidates == null || candidates.isEmpty()) {
            return new StoryAttachPlan(StoryAttachKind.NEW_STORY, null, null, List.of());
        }
        List<ScoredCandidate> auto = new ArrayList<>();
        Map<StoryCandidate, ScoredCandidate> gray = new HashMap<>();
        for (StoryCandidate candidate : candidates) {
            if (candidate.getCoreSignature() == null) {
                continue;
            }
            TextSignature.Conflict conflict = TextSignature.hardConflictCheck(query, candidate.getCoreSignature());
            if (conflict.level() == ConflictLevel.HARD_M || conflict.level() == ConflictLevel.HARD_D) {
                continue;
            }
            double sim = TextSignature.bilingualSim(query, candidate.getCoreSignature());
            if (!withinDays(query.getEffMs() == null ? 0L : query.getEffMs(),
                    candidate.getMinMs() == null ? 0L : candidate.getMinMs(),
                    candidate.getMaxMs() == null ? 0L : candidate.getMaxMs(), STORY_MAX_DAYS)) {
                continue;
            }
            CanonicalSignature core = candidate.getCoreSignature();
            if (core.getAction() == ActionClass.LAUNCH
                    && query.getSurfaces() != null && !query.getSurfaces().isEmpty()
                    && !intersects(core.getSurfaces(), query.getSurfaces())
                    && (query.getAction() == ActionClass.LAUNCH || query.getAction() == ActionClass.OTHER)) {
                continue;
            }
            boolean hasBothVec = queryVec != null
                    && (candidate.getCentroid() != null
                    || candidate.getRepVecs() != null && !candidate.getRepVecs().isEmpty());
            double cos = hasBothVec
                    ? bestCosine(queryVec, candidate.getCentroid(), candidate.getRepVecs()) : 0d;
            boolean sharedPv = TextSignature.hasSharedSpecificSlot(query, core, List.of("PV:", "AD:", "A:"));
            int nonEntity = nonEntityOverlap(core, query);
            boolean dualLaunch = core.getAction() == ActionClass.LAUNCH
                    && query.getAction() == ActionClass.LAUNCH;
            if (dualLaunch) {
                boolean grayLaunch = (hasBothVec && cos >= STORY_GRAY_COS && (sharedPv || nonEntity >= 2))
                        || (!hasBothVec && ((sharedPv && sim >= 0.25)
                        || (sim >= STORY_GRAY_SIM && nonEntity >= 3)));
                if (grayLaunch) {
                    ScoredCandidate row = new ScoredCandidate(candidate.getCoreFactId(),
                            candidate.getStoryId(), cos, sim, conflict.level(), conflict.reason());
                    gray.put(candidate, row);
                }
                continue;
            }
            boolean followUp = core.getAction() == ActionClass.LAUNCH || candidate.isLaunch();
            if (hasBothVec && followUp && sharedPv && isStoryFollowUp(query.getAction())
                    && cos >= STORY_AUTO_PV_COS) {
                ScoredCandidate row = new ScoredCandidate(candidate.getCoreFactId(),
                        candidate.getStoryId(), cos, sim, conflict.level(), conflict.reason());
                auto.add(row);
                continue;
            }
            boolean isGray = (hasBothVec && cos >= STORY_GRAY_COS && (sharedPv || nonEntity >= 2))
                    || (!hasBothVec && ((sharedPv && sim >= 0.25)
                    || (sim >= STORY_GRAY_SIM && nonEntity >= 3)));
            if (isGray) {
                ScoredCandidate row = new ScoredCandidate(candidate.getCoreFactId(),
                        candidate.getStoryId(), cos, sim, conflict.level(), conflict.reason());
                gray.put(candidate, row);
            }
        }
        if (!auto.isEmpty()) {
            auto.sort(Comparator.comparingDouble((ScoredCandidate c) -> 0.65 * c.cos() + 0.35 * c.sim())
                    .reversed().thenComparingLong(ScoredCandidate::storyId));
            ScoredCandidate chosen = auto.get(0);
            return new StoryAttachPlan(StoryAttachKind.ATTACH_STORY, chosen.storyId(),
                    chosen.factId(), List.of());
        }
        if (!gray.isEmpty()) {
            List<StoryCandidate> sorted = new ArrayList<>(gray.keySet());
            sorted.sort(Comparator.comparingDouble((StoryCandidate c) -> {
                        ScoredCandidate row = gray.get(c);
                        return row.cos() > 0 ? 0.65 * row.cos() + 0.35 * row.sim() : row.sim();
                    }).reversed().thenComparingLong(StoryCandidate::getStoryId));
            return new StoryAttachPlan(StoryAttachKind.GRAY_STORY, null, null,
                    List.copyOf(sorted.subList(0, Math.min(3, sorted.size()))));
        }
        return new StoryAttachPlan(StoryAttachKind.NEW_STORY, null, null, List.of());
    }

    private static boolean isStoryFollowUp(ActionClass action) {
        return action == ActionClass.LISTING || action == ActionClass.BENCHMARK
                || action == ActionClass.REVIEW || action == ActionClass.RESPONSE
                || action == ActionClass.TEASER || action == ActionClass.MILESTONE;
    }

    private static boolean intersects(Set<String> left, Set<String> right) {
        if (left == null || right == null || left.isEmpty() || right.isEmpty()) {
            return false;
        }
        for (String value : left) {
            if (right.contains(value)) {
                return true;
            }
        }
        return false;
    }

    private static int nonEntityOverlap(CanonicalSignature left, CanonicalSignature right) {
        if (left.getCoreTokens() == null || right.getCoreTokens() == null) {
            return 0;
        }
        Set<String> small = left.getCoreTokens().size() <= right.getCoreTokens().size()
                ? left.getCoreTokens() : right.getCoreTokens();
        Set<String> big = small == left.getCoreTokens() ? right.getCoreTokens() : left.getCoreTokens();
        int count = 0;
        for (String token : small) {
            if (!token.startsWith("E:") && big.contains(token)) {
                count++;
            }
        }
        return count;
    }

    public static SignalAttachPlan evaluateSignalAttach(Int8Vector queryVec, List<SignalTarget> candidates) {
        if (queryVec == null || candidates == null || candidates.isEmpty()) {
            return new SignalAttachPlan(SignalAttachKind.REJECT, null, List.of());
        }
        List<SignalTarget> scored = new ArrayList<>();
        for (SignalTarget candidate : candidates) {
            scored.add(new SignalTarget(candidate.storyId(), candidate.factId(), candidate.score()));
        }
        scored.sort(Comparator.comparingDouble(SignalTarget::score).reversed()
                .thenComparingLong(SignalTarget::storyId));
        if (scored.isEmpty()) {
            return new SignalAttachPlan(SignalAttachKind.REJECT, null, List.of());
        }
        SignalTarget top = scored.get(0);
        double margin = scored.size() > 1 ? top.score() - scored.get(1).score() : 1d;
        if (top.score() >= SIGNAL_AUTO_COS && margin >= SIGNAL_AUTO_MARGIN) {
            return new SignalAttachPlan(SignalAttachKind.AUTO_ATTACH, top,
                    List.copyOf(scored.subList(0, Math.min(3, scored.size()))));
        }
        if (top.score() >= SIGNAL_MIN_COS) {
            return new SignalAttachPlan(SignalAttachKind.GRAY_SIGNAL, null,
                    List.copyOf(scored.subList(0, Math.min(3, scored.size()))));
        }
        return new SignalAttachPlan(SignalAttachKind.REJECT, null, List.of());
    }

    public static boolean acceptGray(GrayDecision decision, GrayMode mode) {
        if (decision == null || decision.verdict() == null) {
            return false;
        }
        if (decision.verdict() == GrayVerdict.UNRELATED || decision.verdict() == GrayVerdict.ROUNDUP) {
            return false;
        }
        if (decision.verdict() == GrayVerdict.SAME_STORY) {
            return decision.confidence() >= GRAY_SAME_STORY_MIN_CONF;
        }
        return mode == GrayMode.FACT
                ? decision.confidence() >= GRAY_SAME_OCC_MIN_CONF
                : decision.confidence() >= GRAY_SAME_STORY_MIN_CONF;
    }

    public static double factCosine(Int8Vector query, IndexedFact fact) {
        return bestCosine(query, fact.getCentroid(), fact.getRepVecs());
    }

    public static double bestCosine(Int8Vector query, Int8Vector centroid, List<Int8Vector> vectors) {
        if (query == null) {
            return 0d;
        }
        double best = centroid == null ? 0d : Int8VectorCodec.dot(query, centroid);
        if (vectors != null) {
            for (Int8Vector vector : vectors) {
                double cos = Int8VectorCodec.dot(query, vector);
                if (cos > best) {
                    best = cos;
                }
            }
        }
        return best;
    }

    public static boolean withinFactSpan(CanonicalSignature query, IndexedFact fact) {
        if (query.getEffMs() == null || fact.getMinMs() == null || fact.getMaxMs() == null) {
            return true;
        }
        return withinDays(query.getEffMs(), fact.getMinMs(), fact.getMaxMs(), FACT_SPAN_MAX_DAYS);
    }

    private static boolean withinDays(long at, long min, long max, int days) {
        long low = Math.min(at, min);
        long high = Math.max(at, max);
        return high - low <= days * 86_400_000L;
    }

    /**
     * 单调并查集：只有两边所有成员都不存在硬冲突时才合并，合并后不拆分。
     */
    public static final class ConflictGuardedUnionFind {
        private final Map<Long, Long> parent = new HashMap<>();
        private final Map<Long, Set<Long>> members = new HashMap<>();
        private final Map<Long, CanonicalSignature> signatures = new HashMap<>();

        public void add(long id, CanonicalSignature signature) {
            parent.putIfAbsent(id, id);
            members.computeIfAbsent(id, key -> new LinkedHashSet<>()).add(id);
            if (signature != null) {
                signatures.put(id, signature);
            }
        }

        public long find(long id) {
            long root = parent.getOrDefault(id, id);
            if (root != id) {
                root = find(root);
                parent.put(id, root);
            }
            return root;
        }

        public boolean union(long left, long right) {
            long a = find(left);
            long b = find(right);
            if (a == b) {
                return true;
            }
            Set<Long> leftMembers = members.getOrDefault(a, Set.of(left));
            Set<Long> rightMembers = members.getOrDefault(b, Set.of(right));
            for (Long l : leftMembers) {
                for (Long r : rightMembers) {
                    CanonicalSignature ls = signatures.get(l);
                    CanonicalSignature rs = signatures.get(r);
                    if (ls != null && rs != null && TextSignature.hardConflictCheck(ls, rs).level() != null) {
                        return false;
                    }
                }
            }
            parent.put(b, a);
            members.computeIfAbsent(a, key -> new LinkedHashSet<>()).addAll(rightMembers);
            members.remove(b);
            return true;
        }
    }
}
