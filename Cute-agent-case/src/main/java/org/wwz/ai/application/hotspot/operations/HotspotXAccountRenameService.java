package org.wwz.ai.application.hotspot.operations;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.admin.HotspotAuditService;
import org.wwz.ai.application.hotspot.collect.HotspotSourceCollectService;
import org.wwz.ai.application.hotspot.publication.HotspotPublicationService;
import org.wwz.ai.domain.hotspot.operations.HotspotOperationsRepository;
import org.wwz.ai.domain.hotspot.operations.HotspotOperationsRepository.XRenameCandidate;
import org.wwz.ai.domain.hotspot.operations.HotspotTweetLookupPort;
import org.wwz.ai.domain.hotspot.operations.HotspotTweetLookupPort.TweetAuthor;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 每周一 04:55 检查连续 3 天无新帖的 X 信源：用已存帖子反查作者现名，改名后更新信源并补采。
 */
@Slf4j
@Service
public class HotspotXAccountRenameService {

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final Pattern X_HANDLE = Pattern.compile("from:([A-Za-z0-9_]{1,15})",
            Pattern.CASE_INSENSITIVE);
    private static final Duration QUIET_AFTER = Duration.ofDays(3);

    private final HotspotOperationsRepository repository;
    private final HotspotTweetLookupPort tweetLookup;
    private final HotspotAuditService auditService;
    private final HotspotPublicationRepository publicationRepository;
    private final HotspotPublicationService publicationService;
    private final HotspotSourceCollectService collectService;

    public HotspotXAccountRenameService(HotspotOperationsRepository repository,
                                        HotspotTweetLookupPort tweetLookup,
                                        HotspotAuditService auditService,
                                        HotspotPublicationRepository publicationRepository,
                                        HotspotPublicationService publicationService,
                                        HotspotSourceCollectService collectService) {
        this.repository = repository;
        this.tweetLookup = tweetLookup;
        this.auditService = auditService;
        this.publicationRepository = publicationRepository;
        this.publicationService = publicationService;
        this.collectService = collectService;
    }

    public RenameResult run(Instant now) {
        String window = LocalDate.ofInstant(now, BEIJING).toString();
        List<XRenameCandidate> quiet = repository.listXRenameCandidates(now.minus(QUIET_AFTER));
        List<Rename> renamed = new ArrayList<>();
        for (XRenameCandidate candidate : quiet) {
            String from = handleOf(candidate.query());
            if (from == null) {
                continue;
            }
            String to = null;
            String userId = null;
            for (String tweetId : candidate.tweetIds()) {
                try {
                    TweetAuthor author = tweetLookup.lookupTweet(tweetId,
                            "x_rename_check", "source:" + candidate.sourceId(), window)
                            .orElse(null);
                    if (author == null) {
                        continue;
                    }
                    if (candidate.xUserId() != null && !candidate.xUserId().isBlank()
                            && author.userId() != null && !author.userId().isBlank()
                            && !candidate.xUserId().equals(author.userId())) {
                        continue;
                    }
                    to = author.screenName();
                    userId = author.userId();
                    break;
                } catch (RuntimeException e) {
                    log.warn("X rename lookup failed source={} tweet={}: {}",
                            candidate.sourceId(), tweetId, e.getMessage());
                    break;
                }
            }
            if (to == null) {
                continue;
            }
            if (to.equalsIgnoreCase(from)) {
                if (userId != null && !userId.isBlank()
                        && (candidate.xUserId() == null || candidate.xUserId().isBlank())) {
                    repository.pinXUserId(candidate.sourceId(), userId);
                }
                continue;
            }
            Pattern handle = Pattern.compile("(from:|@)" + Pattern.quote(from) + "(?![A-Za-z0-9_])",
                    Pattern.CASE_INSENSITIVE);
            String query = handle.matcher(candidate.query()).replaceAll("$1" + Matcher.quoteReplacement(to));
            String name = handle.matcher(candidate.name() == null ? "" : candidate.name())
                    .replaceAll("$1" + Matcher.quoteReplacement(to));
            repository.applyXRename(candidate.sourceId(), query, name, userId, from);
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("name", candidate.name());
            before.put("config", Map.of("query", candidate.query()));
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("name", name);
            after.put("config", Map.of("query", query));
            auditService.record("system", "source.update", "source:" + candidate.sourceId(),
                    "X 账号 @" + from + " 已改名 @" + to + "（已存帖子作者的现名）",
                    before, after, null);
            for (String articleId : publicationRepository.listArticleIdsBySource(candidate.sourceId())) {
                publicationService.rebuild(articleId);
            }
            int found = 0;
            try {
                HotspotSourceCollectService.CollectResult collected =
                        collectService.collect(candidate.sourceId(), true);
                found = collected == null ? 0 : collected.getFound();
            } catch (RuntimeException e) {
                log.warn("X rename recollect failed source={}: {}",
                        candidate.sourceId(), e.getMessage());
            }
            renamed.add(new Rename(candidate.sourceId(), from, to, found));
        }
        return new RenameResult(quiet.size(), renamed);
    }

    private static String handleOf(String query) {
        if (query == null) {
            return null;
        }
        Matcher matcher = X_HANDLE.matcher(query);
        return matcher.find() ? matcher.group(1) : null;
    }

    public record RenameResult(int checked, List<Rename> renamed) {
    }

    public record Rename(String sourceId, String from, String to, int found) {
    }
}
