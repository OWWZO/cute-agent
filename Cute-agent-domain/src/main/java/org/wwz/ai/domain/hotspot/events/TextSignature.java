package org.wwz.ai.domain.hotspot.events;

import org.wwz.ai.domain.hotspot.industry.TaxonomyEntity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 中英文文字签名、硬冲突特征与三通道稀疏相似度；纯规则，零网络零数据库。
 */
public final class TextSignature {

    public record Conflict(ConflictLevel level, String reason) {
        public static Conflict none() {
            return new Conflict(null, null);
        }
    }

    private record VersionExtraction(Map<String, Set<String>> pvs, Set<String> standalone) {
    }

    private static final Pattern URL_STRIP = Pattern.compile("https?://\\S+", Pattern.CASE_INSENSITIVE);
    private static final Pattern ROUNDUP = Pattern.compile(
            "(?:^|[\\s·：:\\-|【\\[])(?:[A-Za-z]{1,4}\\s*)?(?:日报|早报|晚报|周报|周刊|月报|速览|盘点|汇总|总览|精选周刊|"
                    + "(?:Daily\\s+(?:AI\\s+)?Brief|AI\\s+Daily|Weekly\\s+Digest|Roundup|Recap)\\b)|等多项(?:更新|发布|功能|进展|新品)|大会回顾|新品汇总",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern HARDWARE_SKU = Pattern.compile(
            "\\b(?:(?:rtx|gtx|rx|dgx|hgx|tpu|npu)\\s*[- ]?(?:[a-z0-9]{2,8})|m[1-9]\\s+(?:pro|max|ultra)|"
                    + "[abgh][123]00(?:\\s*(?:sxm|pcie|ultra))?|gb[23]00|mi3[025]0x?|l40s?)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern STANDALONE_VER = Pattern.compile(
            "(?<![a-z0-9])v(\\d+(?:\\.\\d+)+(?:-[a-z0-9]{2,12}|\\s+(?:instruct|preview|thinking|coder|vision|flash|pro|mini|lite|turbo|plus|max|ultra|air|nano|chat|base))?"
                    + "|\\d+-(?:\\d{4}|[a-z]{4,12}))(?![a-z0-9])|(?<![a-z0-9])(202\\d\\.\\d{1,2}\\.\\d{1,2})(?![a-z0-9])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BARE_PRODUCT_VER = Pattern.compile(
            "(?<![a-z0-9$/])([A-Za-z][A-Za-z0-9\\-_]{2,})[\\s\\-_]+(\\d+\\.\\d+(?:\\.\\d+|[a-z]\\d+)?)(?![a-z0-9.%$万亿倍元分秒天年月日])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern HYPHEN_INT_VER = Pattern.compile(
            "(?<![a-z0-9$/])([A-Za-z][A-Za-z0-9]*(?:-[A-Za-z][A-Za-z0-9]*)+)-([1-9]\\d?)(?![a-z0-9.%$万亿倍元分秒天年月日])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ADAPTER_REPO = Pattern.compile(
            "(?<![a-z0-9])([a-z0-9_.-]+)/[a-z0-9._-]+-([a-z]{4,20})(?![a-z0-9])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern HYPHEN_IDENT = Pattern.compile(
            "(?<![a-z0-9])([A-Za-z][A-Za-z0-9]*(?:-[A-Za-z0-9]+){1,4})(?![a-z0-9])");
    private static final Pattern RAW_PROPER = Pattern.compile("\\b([A-Z][a-zA-Z0-9]{3,})\\b");
    private static final Pattern EN_WORD = Pattern.compile("[a-z][a-z0-9+#.-]{1,30}", Pattern.CASE_INSENSITIVE);
    private static final Pattern ZH_RUN = Pattern.compile("[\\u3400-\\u9fff]+");
    private static final Pattern ARXIV = Pattern.compile("arxiv\\.org/(?:abs|pdf)/(\\d{4}\\.\\d{4,5})", Pattern.CASE_INSENSITIVE);
    private static final Pattern GITHUB = Pattern.compile(
            "github\\.com/([a-z0-9_.-]+)/([a-z0-9_.-]+)(?:/([^\\s\"'<>#?]*))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern HUGGINGFACE = Pattern.compile(
            "huggingface\\.co/([a-z0-9_.-]+)(?:/([a-z0-9_.-]+))?(?:/([a-z0-9_.-]+))?(?:/([^\\s\"'<>#?]*))?",
            Pattern.CASE_INSENSITIVE);

    private static final Set<String> STOP_EN = Set.of(
            "the", "and", "for", "with", "that", "this", "from", "are", "was", "were", "has", "have", "had",
            "its", "not", "but", "you", "your", "our", "new", "now", "how", "why", "what", "when", "who",
            "all", "can", "will", "just", "more", "about", "into", "over", "after", "than", "also", "model",
            "models", "ai", "agent", "agents", "api", "update", "updates", "release", "launch", "launched",
            "released", "says", "said", "using", "use", "via", "today", "here", "make", "get", "https",
            "http", "com", "www", "org", "news", "post");
    private static final Set<String> STOP_ZH = Set.of(
            "发布", "推出", "上线", "更新", "模型", "大模型", "智能体", "人工智能", "宣布", "表示", "支持",
            "功能", "版本", "系统", "平台", "技术", "产品", "公司", "全球", "最新", "正式", "开源", "研究",
            "报告", "消息", "今天", "近日", "日前", "目前", "已经", "可以", "通过", "进行", "提供", "使用");
    private static final Set<String> PROPER_STOP = Set.of(
            "The", "This", "That", "With", "From", "How", "Why", "What", "When", "New", "Now", "Here",
            "Meet", "Introducing", "Announcing", "Update", "Release", "Launch", "Open", "Source", "Model",
            "Agent", "Paper", "Report", "Today", "Daily", "Weekly", "First", "Best", "Free", "Live");
    private static final Set<String> BARE_VER_STOP_PREFIX = Set.of(
            "score", "scores", "scored", "ranked", "ranks", "top", "with", "from", "over", "under", "than",
            "about", "nearly", "almost", "around", "version", "after", "within", "for", "and", "the", "usd",
            "cny", "rmb", "hit", "hits", "per", "day", "days", "week", "weeks", "month", "months", "year",
            "years", "hour", "hours", "times", "billion", "million", "thousand", "percent", "raises",
            "raised", "valued", "worth", "down", "cuts", "cut");
    private static final Set<String> HYPHEN_INT_STOP_TAIL = Set.of(
            "to", "of", "in", "on", "at", "by", "for", "the", "and", "or", "top", "part", "day", "week",
            "month", "year", "phase", "stage", "round", "tier", "level", "step", "rank", "series",
            "episode", "chapter", "page", "unit", "no", "num", "number", "bit", "way", "point", "track",
            "shot", "turn", "hop", "pass", "line", "node", "core", "gen", "dim", "class");
    private static final Set<String> ADAPTER_IGNORE = Set.of(
            "instruct", "chat", "base", "preview", "mini", "lite", "flash", "turbo", "pro");
    private static final Set<String> EDITION_SUFFIXES = Set.of(
            "instruct", "preview", "thinking", "coder", "vision", "flash", "pro", "mini", "lite", "turbo",
            "plus", "max", "ultra", "air", "nano", "chat", "base");

    private static final Pattern MARKET = Pattern.compile(
            "暴跌|大跌|大涨|股价|币价|财报|季报|营收|股市|市值|\\bplunge[sd]?\\b|\\bstocks?\\s+(?:drop|surge|fall)\\b|\\bearnings\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BENCHMARK = Pattern.compile(
            "登顶|登上|排名|榜单|得分|评测结果|基准测试|leaderboard|ranks?\\s*#?\\d|tops?\\s+.*(?:index|arena|bench)|score[sd]?\\s+\\d",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LISTING = Pattern.compile(
            "(?:^|[\\s，,])(?:上线|登陆|接入|上架|入驻)\\s*[A-Za-z\\u3400-\\u9fff]|(?:上线|登陆|接入|上架)\\s*(?:平台|市场|云|网关|gateway|cloud|router|arena|hub)|"
                    + "now\\s+available\\s+(?:in|on)|live\\s+in\\s+|support\\s+for\\s+|现已登陆|现已上线|已接入",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern RESPONSE = Pattern.compile(
            "回应|否认|反驳|道歉|澄清|声明回应|发声回应|respond[s]?|denies|denied|apologiz|clarif|address(?:es|ing)?\\s+feedback",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TEASER = Pattern.compile(
            "或(?:将|本周|下周|即将)?发布|预告|传闻|曝光|泄露|官图公布|或于|拟于|rumor|leak|teaser|coming\\s+soon|expected\\s+to\\s+launch",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MILESTONE = Pattern.compile(
            "订单突破|累计订单|用户突破|下载量突破|营收突破|24\\s*小时.*突破|orders?\\s+(?:surpass|top|hit)|milestone",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern INCIDENT = Pattern.compile(
            "宕机|故障|漏洞|入侵|起诉|诉讼|被诉|攻击|泄漏|间谍|bug|outage|down|breach|hack|vulnerab|lawsuit|sues?\\b|probe|spy|spies",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LAUNCH = Pattern.compile(
            "发布|推出|开源|开放权重|焕新版上市|上市|正式推出|新增|升级为|launch(?:es|ed)?|releas(?:es|ed)?|introduc(?:es|ed|ing)|unveil|announc(?:es|ed)|open[- ]sourc|now\\s+live|rolling\\s+out|is\\s+here|meet\\s+",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REVIEW = Pattern.compile(
            "实测|上手|体验|前端测试|评测对比|复盘|评\\s*[A-Z\\u3400-\\u9fff]|变通方案|hands-?on|review(?:s|ed)?|tested|testing|benchmarking|workaround",
            Pattern.CASE_INSENSITIVE);

    private TextSignature() {
    }

    public static CanonicalSignature extract(SignatureInput item) {
        return extract(item, GroupingPack.empty());
    }

    public static CanonicalSignature extract(SignatureInput item, GroupingPack pack) {
        GroupingPack safePack = pack == null ? GroupingPack.empty() : pack;
        String titleOrig = safe(item.getTitle());
        String titleZh = safe(item.getTitleZh());
        String summary = firstNonBlank(item.getSummaryZh(), item.getBodyHead());
        String url = safe(item.getUrl());
        String titleBoth = (titleOrig + " " + titleZh).trim();
        String titleNoUrl = URL_STRIP.matcher(titleBoth).replaceAll(" ");
        String summaryShort = safeSlice(summary, 260);
        String fullShort = (titleNoUrl + " " + summaryShort).trim();

        Set<String> entities = new LinkedHashSet<>();
        if (item.getSubjects() != null) {
            for (String subject : item.getSubjects()) {
                if (subject != null && !subject.isBlank()) {
                    entities.add(normalizeTag(subject));
                }
            }
        }
        for (GroupingPack.EntityPattern entity : safePack.getEntities()) {
            if (entity.pattern().matcher(titleNoUrl).find()) {
                entities.add(entity.id());
            }
        }
        if (entities.isEmpty() && !summaryShort.isBlank()) {
            String head = safeSlice(summaryShort, 200);
            for (GroupingPack.EntityPattern entity : safePack.getEntities()) {
                if (entity.pattern().matcher(head).find()) {
                    entities.add(entity.id());
                }
            }
        }

        String factSubject = item.getFactFrame() == null ? "" : safe(item.getFactFrame().getSubject());
        String factAction = item.getFactFrame() == null ? "" : safe(item.getFactFrame().getAction());
        String objStr = item.getFactFrame() == null ? "" : safe(item.getFactFrame().getObject()).toLowerCase(Locale.ROOT).trim();
        String ffPair = (factSubject + " " + objStr).trim();
        Set<String> primarySubjects = extractPrimarySubjects(factSubject, titleNoUrl, entities, safePack);

        Set<String> surfaces = new LinkedHashSet<>();
        String surfaceText = (titleNoUrl + " " + objStr + " " + safe(item.getSourceName())).trim();
        for (Pattern pattern : safePack.getHostSurfaces()) {
            Matcher matcher = pattern.matcher(surfaceText);
            while (matcher.find()) {
                String hit = matcher.groupCount() >= 1 && matcher.group(1) != null ? matcher.group(1) : matcher.group();
                hit = hit.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
                if (!hit.isEmpty()) {
                    surfaces.add(hit);
                }
            }
        }

        Set<String> hardwareSkus = new LinkedHashSet<>();
        Matcher skuMatcher = HARDWARE_SKU.matcher(titleNoUrl);
        while (skuMatcher.find()) {
            hardwareSkus.add(skuMatcher.group().toLowerCase(Locale.ROOT).replaceAll("[\\s\\-]+", " ").trim());
        }

        Set<String> factObjTokens = tokensOf(objStr, true);
        Set<String> adapterSeries = new LinkedHashSet<>();
        Matcher adapterMatcher = ADAPTER_REPO.matcher(titleNoUrl);
        while (adapterMatcher.find()) {
            String suffix = adapterMatcher.group(2).toLowerCase(Locale.ROOT);
            if (!ADAPTER_IGNORE.contains(suffix)) {
                adapterSeries.add(adapterMatcher.group(1).toLowerCase(Locale.ROOT) + ":" + suffix);
            }
        }

        boolean hasEntity = !entities.isEmpty();
        VersionExtraction titleVersions = extractProductVersions((titleNoUrl + " " + ffPair).trim(), safePack, hasEntity);
        VersionExtraction objVersions = extractProductVersions(objStr, safePack, hasEntity);
        VersionExtraction summaryVersions = extractProductVersions(safeSlice(summaryShort, 220), safePack, hasEntity);
        Map<String, Set<String>> pvs = new LinkedHashMapCopy(titleVersions.pvs());
        for (Map.Entry<String, Set<String>> entry : summaryVersions.pvs().entrySet()) {
            pvs.computeIfAbsent(entry.getKey(), key -> new LinkedHashSet<>()).addAll(entry.getValue());
        }
        Set<String> standaloneVers = titleVersions.standalone().isEmpty()
                ? summaryVersions.standalone() : titleVersions.standalone();
        Map<String, Set<String>> bareProductVers = extractBareProductVersions(titleNoUrl);

        Set<String> namedModels = new LinkedHashSet<>();
        Matcher namedMatcher = HYPHEN_IDENT.matcher(titleNoUrl);
        while (namedMatcher.find()) {
            String value = namedMatcher.group(1).toLowerCase(Locale.ROOT);
            if (value.length() >= 5) {
                namedModels.add(value);
            }
        }

        Set<String> benchmarks = new LinkedHashSet<>();
        Set<String> titleBenchmarks = new LinkedHashSet<>();
        for (GroupingPack.BenchmarkPattern benchmark : safePack.getBenchmarks()) {
            if (benchmark.pattern().matcher(fullShort).find()) {
                benchmarks.add(benchmark.id());
            }
            if (benchmark.pattern().matcher(titleNoUrl).find()) {
                titleBenchmarks.add(benchmark.id());
            }
        }

        Set<String> researchOrgs = new LinkedHashSet<>();
        for (String org : safePack.getResearchOrgs()) {
            String lower = titleNoUrl.toLowerCase(Locale.ROOT);
            String target = org.toLowerCase(Locale.ROOT);
            if (target.chars().allMatch(c -> c < 128)
                    ? Pattern.compile("(?<![a-z])" + Pattern.quote(target) + "(?![a-z])").matcher(lower).find()
                    : lower.contains(target)) {
                researchOrgs.add(target);
            }
        }

        boolean roundup = "composite".equalsIgnoreCase(item.getScope()) || ROUNDUP.matcher(titleNoUrl).find();
        String origNoUrl = URL_STRIP.matcher(titleOrig).replaceAll(" ");
        String zhNoUrl = URL_STRIP.matcher(titleZh).replaceAll(" ");
        int slashCount = Math.max(count(origNoUrl, '/'), count(zhNoUrl, '/'));
        if (slashCount >= 2 && entities.size() >= 3 && adapterSeries.isEmpty()) {
            roundup = true;
        }
        int semiCount = Math.max(origNoUrl.length() <= 120 ? count(origNoUrl, '；') : 0, count(zhNoUrl, '；'));
        if (semiCount >= 2) {
            roundup = true;
        }

        ActionClass action = classifyAction(item, titleNoUrl, roundup);
        Set<String> artifacts = extractArtifacts(url + " " + safe(item.getBodyHead()));
        Set<String> tweetRefs = new LinkedHashSet<>();
        if (item.getXPost() != null) {
            addIfPresent(tweetRefs, item.getXPost().getTweetId());
            addIfPresent(tweetRefs, item.getXPost().getReplyTo());
            addIfPresent(tweetRefs, item.getXPost().getQuotedTweetId());
        }

        Set<String> slotTokens = new LinkedHashSet<>();
        for (String entity : entities) {
            slotTokens.add("E:" + entity);
        }
        for (Map.Entry<String, Set<String>> entry : pvs.entrySet()) {
            slotTokens.add("P:" + entry.getKey());
            for (String version : entry.getValue()) {
                slotTokens.add("PV:" + entry.getKey() + "=" + version);
            }
        }
        for (String benchmark : benchmarks) {
            slotTokens.add("B:" + benchmark);
        }
        for (String artifact : artifacts) {
            slotTokens.add("A:" + artifact);
        }
        for (String adapter : adapterSeries) {
            slotTokens.add("AD:" + adapter);
        }

        Set<String> rawProper = new LinkedHashSet<>();
        Matcher properMatcher = RAW_PROPER.matcher(titleNoUrl);
        while (properMatcher.find()) {
            String word = properMatcher.group(1);
            if (PROPER_STOP.contains(word)) {
                continue;
            }
            boolean entityWord = false;
            for (GroupingPack.EntityPattern entity : safePack.getEntities()) {
                if (entity.pattern().matcher(word).find()) {
                    entityWord = true;
                    break;
                }
            }
            if (!entityWord) {
                rawProper.add(word.toLowerCase(Locale.ROOT));
            }
        }

        Set<String> titleEn = extractEnTokens(titleNoUrl);
        Set<String> enTokens = new LinkedHashSet<>(titleEn);
        enTokens.addAll(extractEnTokens(fullShort));
        Set<String> titleZhTokens = zhBigrams(titleZh + " " + titleOrig);
        Set<String> zhTokens = new LinkedHashSet<>(titleZhTokens);
        zhTokens.addAll(zhBigrams(safeSlice(summaryShort, 120)));
        Set<String> coreTokens = new LinkedHashSet<>(slotTokens);
        coreTokens.addAll(titleEn);
        coreTokens.addAll(titleZhTokens);

        return CanonicalSignature.builder()
                .id(item.getId())
                .entities(Set.copyOf(entities))
                .primarySubjects(Set.copyOf(primarySubjects))
                .surfaces(Set.copyOf(surfaces))
                .hardwareSkus(Set.copyOf(hardwareSkus))
                .factObjTokens(Set.copyOf(factObjTokens))
                .rawProper(Set.copyOf(rawProper))
                .titlePvs(immutableMap(titleVersions.pvs()))
                .objPvs(immutableMap(objVersions.pvs()))
                .bareProductVers(immutableMap(bareProductVers))
                .standaloneVers(Set.copyOf(standaloneVers))
                .namedModels(Set.copyOf(namedModels))
                .adapterSeries(Set.copyOf(adapterSeries))
                .titleBenchmarks(Set.copyOf(titleBenchmarks))
                .researchOrgs(Set.copyOf(researchOrgs))
                .roundup(roundup)
                .action(action)
                .artifacts(Set.copyOf(artifacts))
                .tweetRefs(Set.copyOf(tweetRefs))
                .slotTokens(Set.copyOf(slotTokens))
                .titleEn(Set.copyOf(titleEn))
                .titleZh(Set.copyOf(titleZhTokens))
                .enTokens(Set.copyOf(enTokens))
                .zhTokens(Set.copyOf(zhTokens))
                .coreTokens(Set.copyOf(coreTokens))
                .effMs(firstNonNull(item.getPublishedAt() == null ? null : item.getPublishedAt().toEpochMilli(),
                        item.getDiscoveredAt() == null ? null : item.getDiscoveredAt().toEpochMilli()))
                .dateOnly(item.getPublicationTime() != null && !item.getPublicationTime().contains("T"))
                .sourceId(safe(item.getSourceId()))
                .firstParty(item.isFirstParty())
                .titleBoth(titleNoUrl)
                .build();
    }

    public static double bilingualSim(CanonicalSignature left, CanonicalSignature right) {
        double sEn = channelCos(left.getEnTokens(), right.getEnTokens(), false);
        double sZh = channelCos(left.getZhTokens(), right.getZhTokens(), false);
        double sSlot = channelCos(left.getSlotTokens(), right.getSlotTokens(), true);
        double lex = Math.max(sEn, sZh);
        if (sSlot > 0 && lex > 0) {
            return 0.60 * lex + 0.40 * sSlot;
        }
        return Math.max(lex * 0.85, sSlot * 0.75);
    }

    public static Conflict hardConflictCheck(CanonicalSignature a, CanonicalSignature b) {
        if (a.isRoundup() != b.isRoundup()) {
            return new Conflict(ConflictLevel.HARD_M, "roundup_asymmetry");
        }
        if (a.isRoundup() && b.isRoundup() && !safe(a.getSourceId()).equals(safe(b.getSourceId()))) {
            return new Conflict(ConflictLevel.HARD_M, "both_roundup");
        }
        Double dtDays = a.getEffMs() != null && b.getEffMs() != null
                ? Math.abs(a.getEffMs() - b.getEffMs()) / 86_400_000d : null;
        if (dtDays != null && dtDays > 60d) {
            return new Conflict(ConflictLevel.HARD_D, "date_gap_" + Math.round(dtDays) + "d");
        }
        boolean sharedAdapter = intersects(a.getAdapterSeries(), b.getAdapterSeries());
        if (!sharedAdapter) {
            for (Map.Entry<String, Set<String>> entry : a.getTitlePvs().entrySet()) {
                Set<String> other = b.getTitlePvs().get(entry.getKey());
                if (other != null && !entry.getValue().isEmpty() && !other.isEmpty()
                        && !anyVersionCompatible(entry.getValue(), other, dtDays)) {
                    return new Conflict(ConflictLevel.HARD_D, "version_conflict:" + entry.getKey());
                }
            }
            for (Map.Entry<String, Set<String>> entry : a.getBareProductVers().entrySet()) {
                Set<String> other = b.getBareProductVers().get(entry.getKey());
                if (other != null && !entry.getValue().isEmpty() && !other.isEmpty()
                        && !anyVersionCompatible(entry.getValue(), other, dtDays)) {
                    return new Conflict(ConflictLevel.HARD_D, "bare_version_conflict:" + entry.getKey());
                }
            }
            if (!a.getStandaloneVers().isEmpty() && !b.getStandaloneVers().isEmpty()
                    && !anyVersionCompatible(a.getStandaloneVers(), b.getStandaloneVers(), dtDays)) {
                return new Conflict(ConflictLevel.HARD_D, "standalone_ver_conflict");
            }
        }
        if (!a.getTitleBenchmarks().isEmpty() && !b.getTitleBenchmarks().isEmpty()
                && !intersects(a.getTitleBenchmarks(), b.getTitleBenchmarks())) {
            return new Conflict(ConflictLevel.HARD_D, "benchmark_conflict");
        }
        if (!a.getResearchOrgs().isEmpty() && !b.getResearchOrgs().isEmpty()
                && !intersects(a.getResearchOrgs(), b.getResearchOrgs())) {
            return new Conflict(ConflictLevel.HARD_D, "research_org_conflict");
        }
        if ((a.getAction() == ActionClass.MARKET) != (b.getAction() == ActionClass.MARKET)) {
            return new Conflict(ConflictLevel.DIFF_OCC,
                    "market_vs_event:" + a.getAction() + "_vs_" + b.getAction());
        }
        if (a.getEntities().size() == 1 && b.getEntities().size() == 1
                && !intersects(a.getEntities(), b.getEntities())
                && !intersects(a.getArtifacts(), b.getArtifacts())
                && !intersects(a.getRawProper(), b.getRawProper())) {
            int sharedTitleWords = 0;
            for (String word : a.getTitleEn()) {
                if (b.getTitleEn().contains(word) && ++sharedTitleWords >= 2) {
                    break;
                }
            }
            if (sharedTitleWords < 2) {
                return new Conflict(ConflictLevel.HARD_D, "distinct_single_entity_subject");
            }
        }
        if ((a.getAction() == ActionClass.LAUNCH && b.getAction() == ActionClass.LAUNCH)
                || (a.getAction() == ActionClass.LISTING && b.getAction() == ActionClass.LISTING)) {
            boolean surfacesDiffer = !a.getSurfaces().equals(b.getSurfaces());
            boolean sharedPv = hasSharedSpecificSlot(a, b, List.of("PV:"));
            if (surfacesDiffer && (!a.getSurfaces().isEmpty() || !b.getSurfaces().isEmpty())
                    && ((!a.getSurfaces().isEmpty() && !b.getSurfaces().isEmpty()
                    && !intersects(a.getSurfaces(), b.getSurfaces())) || sharedPv)) {
                return new Conflict(ConflictLevel.DIFF_OCC, "host_surface_conflict");
            }
        }
        if (dtDays != null && dtDays > 21d) {
            return new Conflict(ConflictLevel.DIFF_OCC, "fact_date_gap_" + Math.round(dtDays) + "d");
        }
        if (isLaunchContrast(a.getAction(), b.getAction())) {
            return new Conflict(ConflictLevel.DIFF_OCC,
                    "action_contrast:" + a.getAction() + "_vs_" + b.getAction());
        }
        if (a.getAction() == ActionClass.REVIEW && b.getAction() == ActionClass.REVIEW
                && !a.isFirstParty() && !b.isFirstParty()
                && !safe(a.getSourceId()).equals(safe(b.getSourceId()))) {
            return new Conflict(ConflictLevel.DIFF_OCC, "independent_reviews");
        }
        return Conflict.none();
    }

    public static boolean hasSharedSpecificSlot(CanonicalSignature a, CanonicalSignature b,
                                                List<String> prefixes) {
        Set<String> small = a.getSlotTokens().size() <= b.getSlotTokens().size()
                ? a.getSlotTokens() : b.getSlotTokens();
        Set<String> big = small == a.getSlotTokens() ? b.getSlotTokens() : a.getSlotTokens();
        for (String token : small) {
            if (prefixes.stream().anyMatch(token::startsWith) && big.contains(token)) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasSharedSpecificSlot(CanonicalSignature a, CanonicalSignature b) {
        return hasSharedSpecificSlot(a, b, List.of("PV:", "AD:", "A:"));
    }

    public static double idfPrior(String token) {
        if (token.startsWith("PV:") || token.startsWith("AD:") || token.startsWith("A:")) {
            return 6.5;
        }
        if (token.startsWith("B:")) {
            return 6.0;
        }
        if (token.startsWith("P:")) {
            return 4.5;
        }
        if (token.startsWith("E:")) {
            return 3.0;
        }
        return 4.5;
    }

    public static String normalizedFactKey(SignatureInput.FactFrame frame) {
        if (frame == null) {
            return "";
        }
        return norm(frame.getSubject()) + "|" + norm(frame.getAction()) + "|" + norm(frame.getObject());
    }

    public static boolean isRollingUrl(String url, GroupingPack pack) {
        if (url == null || url.isBlank() || pack == null) {
            return false;
        }
        String lower = url.trim().toLowerCase(Locale.ROOT);
        for (String prefix : pack.getRollingUrlPrefixes()) {
            String p = prefix.toLowerCase(Locale.ROOT).replaceAll("/+$", "");
            if (lower.equals(p) || lower.startsWith(p + "/") || lower.startsWith(p + "?") || lower.startsWith(p + "#")) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> extractPrimarySubjects(String factSubject, String titleNoUrl,
                                                      Set<String> entities, GroupingPack pack) {
        Set<String> out = new LinkedHashSet<>();
        if (!factSubject.isBlank()) {
            out.add(normalizeTag(factSubject));
        }
        for (String entity : entities) {
            out.add(entity);
        }
        for (GroupingPack.EntityPattern entity : pack.getEntities()) {
            if (out.isEmpty() && entity.pattern().matcher(titleNoUrl).find()) {
                out.add(entity.id());
            }
        }
        if (out.isEmpty()) {
            Matcher proper = RAW_PROPER.matcher(titleNoUrl);
            while (proper.find()) {
                String word = proper.group(1);
                if (!PROPER_STOP.contains(word)) {
                    out.add("raw:" + word.toLowerCase(Locale.ROOT));
                    break;
                }
            }
        }
        return out;
    }

    private static VersionExtraction extractProductVersions(String text, GroupingPack pack, boolean hasEntity) {
        Map<String, Set<String>> pvs = new HashMap<>();
        Set<String> standalone = new LinkedHashSet<>();
        if (text == null || text.isBlank()) {
            return new VersionExtraction(pvs, standalone);
        }
        if (!pack.getProductFamilies().isEmpty()) {
            String families = String.join("|", pack.getProductFamilies());
            Pattern familyVersion = Pattern.compile(
                    "(?<![a-z0-9])(" + families + ")[\\s\\-_]*?(?:v)?(\\d+(?:\\.\\d+)*(?:-(?:\\d{4}|[a-z]{4,12})|\\s+(?:instruct|preview|thinking|coder|vision|flash|pro|mini|lite|turbo|plus|max|ultra|air|nano|chat|base))?|[mr]\\d+(?:\\.\\d+)?)(?![a-z0-9])",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            Matcher matcher = familyVersion.matcher(text);
            while (matcher.find()) {
                String family = matcher.group(1).toLowerCase(Locale.ROOT).trim().replaceAll("[\\s_]+", "-");
                family = pack.getFamilyAliases().getOrDefault(family, family);
                String version = matcher.group(2).toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", "-");
                if (version.matches("(?:19|20)\\d{2}")) {
                    continue;
                }
                if (pack.getAmbiguousBareFamilies().contains(family)
                        && Set.of("1", "2", "3").contains(version) && !hasEntity) {
                    continue;
                }
                pvs.computeIfAbsent(family, key -> new LinkedHashSet<>()).add(version);
            }
        }
        Matcher standaloneMatcher = STANDALONE_VER.matcher(text);
        while (standaloneMatcher.find()) {
            String val = standaloneMatcher.group(1) != null
                    ? standaloneMatcher.group(1) : standaloneMatcher.group(2);
            if (val != null && !val.isBlank()) {
                standalone.add(val.toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", "-"));
            }
        }
        return new VersionExtraction(pvs, standalone);
    }

    private static Map<String, Set<String>> extractBareProductVersions(String titleNoUrl) {
        Map<String, Set<String>> out = new HashMap<>();
        Matcher matcher = BARE_PRODUCT_VER.matcher(titleNoUrl);
        while (matcher.find()) {
            String product = matcher.group(1).toLowerCase(Locale.ROOT);
            String version = matcher.group(2).toLowerCase(Locale.ROOT);
            if (BARE_VER_STOP_PREFIX.contains(product)) {
                continue;
            }
            String[] parts = version.split("\\.");
            if (parts.length == 2 && Integer.parseInt(parts[0]) >= 2020) {
                continue;
            }
            out.computeIfAbsent(product, key -> new LinkedHashSet<>()).add(version);
        }
        Matcher hyphen = HYPHEN_INT_VER.matcher(titleNoUrl);
        while (hyphen.find()) {
            String product = hyphen.group(1).toLowerCase(Locale.ROOT);
            String version = hyphen.group(2).toLowerCase(Locale.ROOT);
            String[] segs = product.split("-");
            String tail = segs[segs.length - 1];
            if (BARE_VER_STOP_PREFIX.contains(segs[0]) || BARE_VER_STOP_PREFIX.contains(tail)
                    || HYPHEN_INT_STOP_TAIL.contains(tail)) {
                continue;
            }
            boolean allSingle = true;
            for (String seg : segs) {
                if (seg.length() != 1) {
                    allSingle = false;
                    break;
                }
            }
            if (allSingle) {
                continue;
            }
            String after = titleNoUrl.substring(Math.min(titleNoUrl.length(), hyphen.end()));
            if (after.matches("^\\s*(?:ms|s|sec|min|hr|hours?|days?|weeks?|months?|years?|gb|tb|mb|kb|px|fps|hz|%|倍|万|亿|元|美元|天|周|月|年|小时|分钟|秒)\\b.*")) {
                continue;
            }
            out.computeIfAbsent(product, key -> new LinkedHashSet<>()).add(version);
        }
        return out;
    }

    private static ActionClass classifyAction(SignatureInput item, String title, boolean roundup) {
        if (roundup) {
            return ActionClass.ROUNDUP;
        }
        if (MARKET.matcher(title).find()) {
            return ActionClass.MARKET;
        }
        if (BENCHMARK.matcher(title).find()) {
            return ActionClass.BENCHMARK;
        }
        if (LISTING.matcher(title).find()) {
            return ActionClass.LISTING;
        }
        if (RESPONSE.matcher(title).find()) {
            return ActionClass.RESPONSE;
        }
        if (TEASER.matcher(title).find()) {
            return ActionClass.TEASER;
        }
        if (MILESTONE.matcher(title).find()) {
            return ActionClass.MILESTONE;
        }
        if (INCIDENT.matcher(title).find()) {
            return ActionClass.INCIDENT;
        }
        if (LAUNCH.matcher(title).find()) {
            return ActionClass.LAUNCH;
        }
        if (REVIEW.matcher(title).find()) {
            return ActionClass.REVIEW;
        }
        return ActionClass.OTHER;
    }

    private static Set<String> extractArtifacts(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null || text.isBlank()) {
            return out;
        }
        Matcher arxiv = ARXIV.matcher(text);
        while (arxiv.find()) {
            out.add("arxiv:" + arxiv.group(1).toLowerCase(Locale.ROOT));
        }
        Matcher github = GITHUB.matcher(text);
        while (github.find()) {
            String owner = github.group(1).toLowerCase(Locale.ROOT);
            String repo = github.group(2).toLowerCase(Locale.ROOT).replaceAll("\\.git$", "");
            if (!owner.isBlank() && !repo.isBlank()) {
                out.add("github:" + owner + "/" + repo);
            }
        }
        Matcher hf = HUGGINGFACE.matcher(text);
        while (hf.find()) {
            String first = hf.group(1).toLowerCase(Locale.ROOT);
            String second = hf.group(2) == null ? "" : hf.group(2).toLowerCase(Locale.ROOT);
            if ("papers".equals(first) && second.matches("\\d{4}\\.\\d{4,5}")) {
                out.add("arxiv:" + second);
            } else if (!first.isBlank() && !second.isBlank()
                    && !Set.of("blog", "posts", "docs", "models", "datasets", "spaces", "papers").contains(first)) {
                out.add("hf:" + first + "/" + second);
            }
        }
        return out;
    }

    private static Set<String> extractEnTokens(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null) {
            return out;
        }
        Matcher matcher = EN_WORD.matcher(text.toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            String word = matcher.group().replaceAll("[+#.-]+$", "");
            if (word.length() >= 2 && !STOP_EN.contains(word) && !word.matches("\\d+")) {
                out.add("W:" + word);
            }
        }
        return out;
    }

    private static Set<String> zhBigrams(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null) {
            return out;
        }
        Matcher run = ZH_RUN.matcher(text);
        while (run.find()) {
            String value = run.group();
            if (value.length() == 1) {
                out.add("Z:" + value);
                continue;
            }
            for (int i = 0; i < value.length() - 1; i++) {
                String bigram = value.substring(i, i + 2);
                if (!STOP_ZH.contains(bigram)) {
                    out.add("Z:" + bigram);
                }
            }
        }
        return out;
    }

    private static Set<String> tokensOf(String text, boolean asciiOnly) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null || text.isBlank()) {
            return out;
        }
        Matcher matcher = Pattern.compile(asciiOnly ? "[a-z0-9][a-z0-9.\\-_]{1,24}" : "[\\w\\u3400-\\u9fff]+")
                .matcher(text.toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            String word = matcher.group();
            if (!STOP_EN.contains(word) && !word.matches("\\d+")) {
                out.add(word);
            }
        }
        return out;
    }

    private static double channelCos(Set<String> left, Set<String> right, boolean boostPv) {
        if (left.isEmpty() || right.isEmpty()) {
            return 0d;
        }
        double dot = 0d;
        double leftNorm = 0d;
        double rightNorm = 0d;
        for (String token : left) {
            double weight = weight(token, boostPv);
            double sq = weight * weight;
            leftNorm += sq;
            if (right.contains(token)) {
                dot += sq;
            }
        }
        if (dot == 0d) {
            return 0d;
        }
        for (String token : right) {
            double weight = weight(token, boostPv);
            rightNorm += weight * weight;
        }
        return leftNorm > 0 && rightNorm > 0 ? dot / Math.sqrt(leftNorm * rightNorm) : 0d;
    }

    private static double weight(String token, boolean boostPv) {
        double base = idfPrior(token);
        if (!boostPv) {
            return base;
        }
        if (token.startsWith("PV:") || token.startsWith("AD:") || token.startsWith("A:")) {
            return base * 2.5;
        }
        if (token.startsWith("B:") || token.startsWith("P:")) {
            return base * 1.8;
        }
        return base;
    }

    private static boolean anyVersionCompatible(Set<String> left, Set<String> right, Double dtDays) {
        for (String a : left) {
            for (String b : right) {
                if (versionCompatible(a, b, dtDays)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean versionCompatible(String left, String right, Double dtDays) {
        String a = left.replaceAll("\\.0+$", "");
        String b = right.replaceAll("\\.0+$", "");
        if (a.equals(b)) {
            return true;
        }
        for (String[] pair : new String[][]{{a, b}, {b, a}}) {
            String shortVer = pair[0];
            String full = pair[1];
            if (full.startsWith(shortVer + "-")) {
                String suffix = full.substring(shortVer.length() + 1);
                if (shortVer.matches("\\d+") && suffix.matches("\\d{4}")
                        && (dtDays == null || dtDays <= 10d)) {
                    return true;
                }
                if (shortVer.matches("\\d+(?:\\.\\d+)*") && EDITION_SUFFIXES.contains(suffix)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isLaunchContrast(ActionClass a, ActionClass b) {
        return a == ActionClass.LAUNCH && Set.of(
                ActionClass.TEASER, ActionClass.LISTING, ActionClass.REVIEW, ActionClass.RESPONSE,
                ActionClass.MILESTONE, ActionClass.BENCHMARK).contains(b)
                || b == ActionClass.LAUNCH && Set.of(
                ActionClass.TEASER, ActionClass.LISTING, ActionClass.REVIEW, ActionClass.RESPONSE,
                ActionClass.MILESTONE, ActionClass.BENCHMARK).contains(a);
    }

    private static boolean intersects(Set<String> left, Set<String> right) {
        if (left == null || right == null || left.isEmpty() || right.isEmpty()) {
            return false;
        }
        Set<String> small = left.size() <= right.size() ? left : right;
        Set<String> big = small == left ? right : left;
        for (String value : small) {
            if (big.contains(value)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeTag(String value) {
        String trimmed = value.trim().toLowerCase(Locale.ROOT).replaceAll("[-_\\s]+", "");
        return trimmed;
    }

    private static String norm(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\u3400-\\u9fff]+", "");
    }

    private static int count(String text, char ch) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == ch) {
                count++;
            }
        }
        return count;
    }

    private static String safeSlice(String text, int maxCodePoints) {
        if (text == null || text.isEmpty() || maxCodePoints <= 0) {
            return "";
        }
        if (text.codePointCount(0, text.length()) <= maxCodePoints) {
            return text;
        }
        int end = text.offsetByCodePoints(0, maxCodePoints);
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    private static void addIfPresent(Set<String> out, String value) {
        if (value != null && !value.isBlank()) {
            out.add(value.trim());
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private static <T> T firstNonNull(T first, T second) {
        return first != null ? first : second;
    }

    private static Map<String, Set<String>> immutableMap(Map<String, Set<String>> source) {
        Map<String, Set<String>> out = new HashMap<>();
        source.forEach((key, value) -> out.put(key, Set.copyOf(value)));
        return Map.copyOf(out);
    }

    private static final class LinkedHashMapCopy extends java.util.LinkedHashMap<String, Set<String>> {
        LinkedHashMapCopy(Map<String, Set<String>> source) {
            source.forEach((key, value) -> put(key, new LinkedHashSet<>(value)));
        }
    }
}
