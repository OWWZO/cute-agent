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

    private static final Set<ActionClass> NO_PV_AUTO_ACTIONS =
            Set.of(ActionClass.LISTING, ActionClass.REVIEW, ActionClass.BENCHMARK);
    private static final Set<ActionClass> STORY_FOLLOWUP_ACTIONS =
            Set.of(ActionClass.LISTING, ActionClass.BENCHMARK, ActionClass.REVIEW,
                    ActionClass.RESPONSE, ActionClass.TEASER, ActionClass.MILESTONE);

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
        int evidenceVersion;
        String factTitle;
        CanonicalSignature signature;
        List<CanonicalSignature> repSigs;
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
        int evidenceVersion;
        CanonicalSignature coreSignature;
        List<CanonicalSignature> repSigs;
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

    public record FactCompatibility(boolean ok, ConflictLevel worstLevel, String reason) {
    }

    public record PreFilterSets(Set<String> entities, Set<String> proper, Set<String> slots,
                                Set<String> discZh) {
    }

    private record AutoEdge(double weight, long factId, IndexedFact fact) {
    }

    private record ScoredSignal(StoryCandidate core, double score, ConflictLevel conflict,
                                String conflictReason, boolean sharedPv, boolean hasVec) {
    }

    private GroupingPolicy() {
    }

    /**
     * 零成本预筛：任一实体、专名、槽位命中，或中文标题 bigram 至少命中两个，才值得花向量/模型调用。
     */
    public static boolean passesSignalPreFilter(CanonicalSignature sig, PreFilterSets sets) {
        if (sig == null || sig.isRoundup() || sets == null) {
            return false;
        }
        if (intersects(sig.getEntities(), sets.entities())) {
            return true;
        }
        if (intersects(sig.getRawProper(), sets.proper())) {
            return true;
        }
        if (sig.getSlotTokens() != null && sets.slots() != null) {
            for (String token : sig.getSlotTokens()) {
                if ((token.startsWith("PV:") || token.startsWith("P:")
                        || token.startsWith("A:") || token.startsWith("B:"))
                        && sets.slots().contains(token)) {
                    return true;
                }
            }
        }
        if (sig.getTitleZh() != null && sets.discZh() != null) {
            int hits = 0;
            for (String bigram : sig.getTitleZh()) {
                if (sets.discZh().contains(bigram) && ++hits >= 2) {
                    return true;
                }
            }
        }
        return false;
    }

    public static List<CanonicalSignature> repSignatures(IndexedFact fact) {
        if (fact == null) {
            return List.of();
        }
        if (fact.getRepSigs() != null && !fact.getRepSigs().isEmpty()) {
            return fact.getRepSigs();
        }
        return fact.getSignature() == null ? List.of() : List.of(fact.getSignature());
    }

    /**
     * 事实内代表签名：优先外挂 surface 最少、其次精确时间（非 dateOnly）、再按 id 最小。
     */
    public static CanonicalSignature primaryRepSignature(IndexedFact fact) {
        return primaryRepSignature(repSignatures(fact));
    }

    public static CanonicalSignature primaryRepSignature(List<CanonicalSignature> reps) {
        CanonicalSignature best = null;
        for (CanonicalSignature candidate : reps == null ? List.<CanonicalSignature>of() : reps) {
            if (candidate == null) {
                continue;
            }
            if (best == null) {
                best = candidate;
                continue;
            }
            int surfDiff = size(candidate.getSurfaces()) - size(best.getSurfaces());
            if (surfDiff != 0) {
                if (surfDiff < 0) {
                    best = candidate;
                }
                continue;
            }
            int dateDiff = (candidate.isDateOnly() ? 1 : 0) - (best.isDateOnly() ? 1 : 0);
            if (dateDiff != 0) {
                if (dateDiff < 0) {
                    best = candidate;
                }
                continue;
            }
            if (compareIds(candidate.getId(), best.getId()) < 0) {
                best = candidate;
            }
        }
        return best;
    }

    public static boolean hasFactVec(IndexedFact fact) {
        return fact != null && (fact.getCentroid() != null
                || fact.getRepVecs() != null && !fact.getRepVecs().isEmpty());
    }

    private static boolean hasFactVec(StoryCandidate story) {
        return story != null && (story.getCentroid() != null
                || story.getRepVecs() != null && !story.getRepVecs().isEmpty());
    }

    /**
     * 新报道与事实内全部代表签名做 complete-link 硬冲突检查，并校验事实总跨度不超过 14 天。
     */
    public static FactCompatibility completeLinkFactCompatible(CanonicalSignature query, IndexedFact fact) {
        ConflictLevel worstLevel = null;
        String worstReason = null;
        for (CanonicalSignature rep : repSignatures(fact)) {
            if (rep == null) {
                continue;
            }
            TextSignature.Conflict conflict = TextSignature.hardConflictCheck(query, rep);
            if (rank(conflict.level()) > rank(worstLevel)) {
                worstLevel = conflict.level();
                worstReason = conflict.reason();
            }
        }
        if (worstLevel == null && !withinFactSpan(query, fact)) {
            worstLevel = ConflictLevel.DIFF_OCC;
            worstReason = "fact_span_gt_14d";
        }
        return new FactCompatibility(worstLevel == null, worstLevel, worstReason);
    }

    public static FactAttachPlan evaluateFactAttach(CanonicalSignature query, Int8Vector queryVec,
                                                    List<IndexedFact> candidates) {
        if (query.isRoundup()) {
            return new FactAttachPlan(FactAttachKind.NO_FACT_MATCH, List.of(), List.of(), List.of());
        }
        List<ScoredCandidate> scored = new ArrayList<>();
        List<AutoEdge> autoEdges = new ArrayList<>();
        List<ScoredCandidate> grayCandidates = new ArrayList<>();
        for (IndexedFact candidate : candidates == null ? List.<IndexedFact>of() : candidates) {
            CanonicalSignature rep = primaryRepSignature(candidate);
            if (rep == null) {
                continue;
            }
            List<CanonicalSignature> reps = repSignatures(candidate);
            FactCompatibility compat = completeLinkFactCompatible(query, candidate);
            double cos = factCosine(queryVec, candidate);
            double bestSim = 0d;
            boolean sharedPv = false;
            boolean sharedArtifact = false;
            boolean isNonLaunchTrack = NO_PV_AUTO_ACTIONS.contains(query.getAction());
            boolean subCtxBlocksAuto = false;
            boolean subCtxBlocksPvAuto = false;
            for (CanonicalSignature s : reps) {
                if (s == null) {
                    continue;
                }
                double sim = TextSignature.bilingualSim(query, s);
                if (sim > bestSim) {
                    bestSim = sim;
                }
                if (TextSignature.hasSharedSpecificSlot(query, s, List.of("PV:", "AD:", "A:"))) {
                    sharedPv = true;
                }
                if (intersects(query.getArtifacts(), s.getArtifacts())) {
                    sharedArtifact = true;
                }
                boolean pairNonLaunch = NO_PV_AUTO_ACTIONS.contains(query.getAction())
                        || NO_PV_AUTO_ACTIONS.contains(s.getAction());
                if (pairNonLaunch) {
                    isNonLaunchTrack = true;
                }
                if (hasDistinguishingSubContext(query, s, pairNonLaunch)) {
                    subCtxBlocksAuto = true;
                }
                if (hasDistinguishingSubContext(query, s, true)) {
                    subCtxBlocksPvAuto = true;
                }
            }
            ScoredCandidate row = new ScoredCandidate(candidate.getFactId(), candidate.getStoryId(),
                    cos, bestSim, compat.worstLevel(), compat.reason());
            scored.add(row);
            if (compat.worstLevel() == ConflictLevel.HARD_D || compat.worstLevel() == ConflictLevel.HARD_M) {
                continue;
            }
            double dtHours = query.getEffMs() != null && rep.getEffMs() != null
                    ? Math.abs(query.getEffMs() - rep.getEffMs()) / 3_600_000d : 999d;
            boolean hasBothVec = queryVec != null && hasFactVec(candidate);

            if (compat.worstLevel() == ConflictLevel.DIFF_OCC) {
                if (dtHours <= FACT_GRAY_MAX_HOURS
                        && (hasBothVec ? cos >= DIFF_OCC_FACT_GRAY_COS : bestSim >= 0.45)) {
                    grayCandidates.add(row);
                }
                continue;
            }
            if (!hasBothVec) {
                if (sharedArtifact && dtHours <= FACT_MAX_HOURS) {
                    autoEdges.add(new AutoEdge(1.0d, candidate.getFactId(), candidate));
                } else if ((sharedArtifact || bestSim >= 0.30 || sharedPv)
                        && dtHours <= FACT_GRAY_MAX_HOURS) {
                    grayCandidates.add(row);
                }
                continue;
            }
            boolean reviewOrBenchTrack = query.getAction() == ActionClass.REVIEW
                    || query.getAction() == ActionClass.BENCHMARK
                    || reps.stream().anyMatch(s -> s != null
                    && (s.getAction() == ActionClass.REVIEW || s.getAction() == ActionClass.BENCHMARK));
            boolean allowDenseAuto = !subCtxBlocksAuto && !reviewOrBenchTrack;
            boolean allowPvDiscount = allowDenseAuto && !isNonLaunchTrack && !subCtxBlocksPvAuto;
            boolean artifactAutoPass = sharedArtifact && dtHours <= FACT_MAX_HOURS && cos >= ARTIFACT_MIN_COS;
            boolean autoPass = artifactAutoPass
                    || (allowDenseAuto && cos >= FACT_AUTO_COS && bestSim >= FACT_AUTO_SIM
                    && dtHours <= FACT_MAX_HOURS)
                    || (allowPvDiscount && cos >= FACT_AUTO_PV_COS && sharedPv && bestSim >= FACT_AUTO_SIM
                    && dtHours <= FACT_MAX_HOURS)
                    || (allowDenseAuto && cos >= FACT_AUTO_ULTRA_COS && dtHours <= FACT_MAX_HOURS);
            if (autoPass) {
                double weight = artifactAutoPass ? 1.0d
                        : Math.round((0.65d * cos + 0.35d * bestSim) * 100_000d) / 100_000d;
                autoEdges.add(new AutoEdge(weight, candidate.getFactId(), candidate));
            } else if ((sharedArtifact || (cos >= FACT_GRAY_COS && bestSim >= FACT_GRAY_SIM)
                    || cos >= FACT_GRAY_ULTRA_COS) && dtHours <= FACT_GRAY_MAX_HOURS) {
                grayCandidates.add(row);
            }
        }
        if (!autoEdges.isEmpty()) {
            autoEdges.sort(Comparator.comparingDouble(AutoEdge::weight).reversed()
                    .thenComparingLong(AutoEdge::factId));
            List<IndexedFact> accepted = new ArrayList<>();
            for (AutoEdge edge : autoEdges) {
                boolean ok = true;
                for (IndexedFact prev : accepted) {
                    if (prev.getMinMs() != null && edge.fact().getMinMs() != null
                            && prev.getMaxMs() != null && edge.fact().getMaxMs() != null) {
                        long span = Math.max(prev.getMaxMs(), edge.fact().getMaxMs())
                                - Math.min(prev.getMinMs(), edge.fact().getMinMs());
                        if (span > FACT_SPAN_MAX_DAYS * 86_400_000L) {
                            ok = false;
                            break;
                        }
                    }
                    for (CanonicalSignature sa : repSignatures(prev)) {
                        for (CanonicalSignature sb : repSignatures(edge.fact())) {
                            if (sa != null && sb != null
                                    && TextSignature.hardConflictCheck(sa, sb).level() != null) {
                                ok = false;
                                break;
                            }
                        }
                        if (!ok) {
                            break;
                        }
                    }
                    if (!ok) {
                        break;
                    }
                }
                if (ok) {
                    accepted.add(edge.fact());
                }
            }
            return new FactAttachPlan(FactAttachKind.AUTO_MERGE,
                    accepted.stream().map(IndexedFact::getFactId).toList(), List.of(), List.copyOf(scored));
        }
        if (!grayCandidates.isEmpty()) {
            grayCandidates.sort(Comparator.comparingDouble(GroupingPolicy::grayRank).reversed()
                    .thenComparingLong(ScoredCandidate::factId));
            return new FactAttachPlan(FactAttachKind.GRAY_FACT, List.of(),
                    List.copyOf(grayCandidates.subList(0, Math.min(3, grayCandidates.size()))),
                    List.copyOf(scored));
        }
        return new FactAttachPlan(FactAttachKind.NO_FACT_MATCH, List.of(), List.of(), List.copyOf(scored));
    }

    private static double grayRank(ScoredCandidate candidate) {
        return candidate.cos() > 0 ? candidate.cos() * 0.7d + candidate.sim() * 0.3d : candidate.sim();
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
        return STORY_FOLLOWUP_ACTIONS.contains(action);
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

    /**
     * 讨论帖挂接：只在事件核心锚点（Story Core）上评分，绝不合并已挂接的帖子。
     * 要求严格 margin 与 LAUNCH 事件优先保护；无向量或 DIFF_OCC 一律进灰区模型仲裁。
     */
    public static SignalAttachPlan evaluateSignalAttach(CanonicalSignature query, Int8Vector queryVec,
                                                        List<StoryCandidate> storyCores) {
        if (query == null || query.isRoundup()) {
            return new SignalAttachPlan(SignalAttachKind.REJECT, null, List.of());
        }
        List<ScoredSignal> scored = new ArrayList<>();
        for (StoryCandidate core : storyCores == null ? List.<StoryCandidate>of() : storyCores) {
            CanonicalSignature coreSig = core.getCoreSignature();
            if (coreSig == null) {
                continue;
            }
            TextSignature.Conflict conflict = TextSignature.hardConflictCheck(query, coreSig);
            if (conflict.level() == ConflictLevel.HARD_D || conflict.level() == ConflictLevel.HARD_M) {
                continue;
            }
            boolean sharedPv = TextSignature.hasSharedSpecificSlot(query, coreSig, List.of("PV:", "AD:", "A:"));
            boolean hasBothVec = queryVec != null && hasFactVec(core);
            double score = hasBothVec
                    ? bestCosine(queryVec, core.getCentroid(), core.getRepVecs())
                    : TextSignature.bilingualSim(query, coreSig);
            double minBar = hasBothVec ? SIGNAL_MIN_COS : STORY_GRAY_SIM;
            if (score >= minBar) {
                scored.add(new ScoredSignal(core, score, conflict.level(), conflict.reason(),
                        sharedPv, hasBothVec));
            }
        }
        if (scored.isEmpty()) {
            return new SignalAttachPlan(SignalAttachKind.REJECT, null, List.of());
        }
        scored.sort(Comparator.comparingDouble(ScoredSignal::score).reversed()
                .thenComparingLong(signal -> signal.core().getStoryId()));
        List<SignalTarget> topCandidates = scored.stream().limit(3)
                .map(signal -> new SignalTarget(signal.core().getStoryId(),
                        signal.core().getCoreFactId(), signal.score()))
                .toList();

        ScoredSignal best = scored.get(0);
        if (queryVec == null || !best.hasVec()) {
            return new SignalAttachPlan(SignalAttachKind.GRAY_SIGNAL, null, topCandidates);
        }
        if (best.conflict() == ConflictLevel.DIFF_OCC
                && (best.conflictReason() == null
                || !best.conflictReason().startsWith("action_contrast:"))) {
            return new SignalAttachPlan(SignalAttachKind.GRAY_SIGNAL, null, topCandidates);
        }
        ScoredSignal second = scored.size() > 1 ? scored.get(1) : null;
        double margin = second == null ? 1.0d : best.score() - second.score();

        if (!best.core().isLaunch()) {
            ScoredSignal launchRival = null;
            for (int i = 1; i < Math.min(5, scored.size()); i++) {
                ScoredSignal rival = scored.get(i);
                if (rival.core().isLaunch() && rival.sharedPv()
                        && (rival.hasVec() ? rival.score() >= SIGNAL_LAUNCH_BOOST_COS
                        : rival.score() >= STORY_GRAY_SIM)) {
                    launchRival = rival;
                    break;
                }
            }
            if (launchRival != null) {
                List<SignalTarget> reordered = new ArrayList<>();
                reordered.add(new SignalTarget(launchRival.core().getStoryId(),
                        launchRival.core().getCoreFactId(), launchRival.score()));
                reordered.add(new SignalTarget(best.core().getStoryId(),
                        best.core().getCoreFactId(), best.score()));
                for (int i = 1; i < Math.min(3, scored.size()) && reordered.size() < 3; i++) {
                    ScoredSignal row = scored.get(i);
                    if (row == launchRival) {
                        continue;
                    }
                    reordered.add(new SignalTarget(row.core().getStoryId(),
                            row.core().getCoreFactId(), row.score()));
                }
                return new SignalAttachPlan(SignalAttachKind.GRAY_SIGNAL, null, List.copyOf(reordered));
            }
        }
        if (best.score() >= SIGNAL_AUTO_COS && margin >= SIGNAL_AUTO_MARGIN) {
            return new SignalAttachPlan(SignalAttachKind.AUTO_ATTACH,
                    new SignalTarget(best.core().getStoryId(), best.core().getCoreFactId(), best.score()),
                    topCandidates);
        }
        return new SignalAttachPlan(SignalAttachKind.GRAY_SIGNAL, null, topCandidates);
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

    private static int rank(ConflictLevel level) {
        return level == null ? 0 : level.rank();
    }

    private static int size(Set<String> values) {
        return values == null ? 0 : values.size();
    }

    private static int compareIds(String left, String right) {
        return Comparator.nullsLast(String::compareTo).compare(left, right);
    }

    private static boolean setsEqual(Set<String> left, Set<String> right) {
        Set<String> a = left == null ? Set.of() : left;
        Set<String> b = right == null ? Set.of() : right;
        return a.size() == b.size() && a.containsAll(b);
    }

    private static boolean hasMutualExclusive(Set<String> left, Set<String> right) {
        Set<String> a = left == null ? Set.of() : left;
        Set<String> b = right == null ? Set.of() : right;
        if (a.isEmpty() || b.isEmpty()) {
            return false;
        }
        boolean aOnly = false;
        for (String value : a) {
            if (!b.contains(value)) {
                aOnly = true;
                break;
            }
        }
        if (!aOnly) {
            return false;
        }
        for (String value : b) {
            if (!a.contains(value)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasDistinguishingSubContext(CanonicalSignature a, CanonicalSignature b,
                                                       boolean includeProperDiff) {
        Set<String> aSku = a.getHardwareSkus() == null ? Set.of() : a.getHardwareSkus();
        Set<String> bSku = b.getHardwareSkus() == null ? Set.of() : b.getHardwareSkus();
        if (!aSku.isEmpty() && !bSku.isEmpty() && !setsEqual(aSku, bSku)) {
            return true;
        }
        if (hasMutualExclusive(a.getEntities(), b.getEntities())) {
            return true;
        }
        Set<String> aSurfaces = a.getSurfaces() == null ? Set.of() : a.getSurfaces();
        Set<String> bSurfaces = b.getSurfaces() == null ? Set.of() : b.getSurfaces();
        if (!aSurfaces.isEmpty() && !bSurfaces.isEmpty() && !intersects(aSurfaces, bSurfaces)) {
            return true;
        }
        return includeProperDiff && hasMutualExclusive(a.getRawProper(), b.getRawProper());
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
