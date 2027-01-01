package org.wwz.ai.application.agent.featured;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.agent.conversation.ConversationSnapshot;
import org.wwz.ai.application.agent.conversation.SessionProjectionService;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerQueryService;
import org.wwz.ai.domain.agent.ledger.IFeaturedConversationRepository;
import org.wwz.ai.domain.agent.ledger.entity.FeaturedConversation;
import org.wwz.ai.domain.agent.ledger.model.ConversationRunReplay;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.DialogueSessionView;
import org.wwz.ai.domain.agent.ledger.model.FeaturedConversationCardView;
import org.wwz.ai.domain.agent.ledger.model.FeaturedConversationPageResult;
import org.wwz.ai.domain.agent.ledger.model.FeaturedConversationPublicDetail;
import org.wwz.ai.domain.agent.ledger.replay.ConversationHistoryReplayService;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 精品对话公共查询应用服务。
 */
@Service
@RequiredArgsConstructor
public class FeaturedConversationPublicQueryApplicationService {

    private static final String ONLINE_STATUS = "ONLINE";
    private static final String CONTENT_UNAVAILABLE_REASON = "session_history_missing";
    private static final int DEFAULT_HISTORY_PAGE_SIZE = 20;

    private final IFeaturedConversationRepository featuredConversationRepository;
    private final ExecutionLedgerQueryService executionLedgerQueryService;
    private final ConversationHistoryReplayService conversationHistoryReplayService;

    /**
     * 精品详情的 canonical 行与实时会话共用同一份投影；公共入口没有登录态，
     * 因此只允许读取已上线精品绑定的 session。
     */
    @Autowired(required = false)
    private SessionProjectionService sessionProjectionService;

    public List<FeaturedConversationCardView> queryHomeCards(int limit) {
        int normalizedLimit = Math.max(1, limit);
        return featuredConversationRepository.queryOnlineList(0, normalizedLimit)
                .stream()
                .map(this::toCardView)
                .toList();
    }

    public FeaturedConversationPageResult<FeaturedConversationCardView> queryPublicList(
            int pageNo,
            int pageSize
    ) {
        int normalizedPageNo = Math.max(1, pageNo);
        int normalizedPageSize = Math.max(1, pageSize);
        int offset = (normalizedPageNo - 1) * normalizedPageSize;
        return FeaturedConversationPageResult.<FeaturedConversationCardView>builder()
                .total(featuredConversationRepository.countOnline())
                .list(featuredConversationRepository.queryOnlineList(offset, normalizedPageSize)
                        .stream()
                        .map(this::toCardView)
                        .toList())
                .build();
    }

    public FeaturedConversationPublicDetail queryDetail(String featuredId) {
        if (StringUtils.isBlank(featuredId)) {
            return null;
        }
        FeaturedConversation featured = featuredConversationRepository.queryByFeaturedId(featuredId);
        if (featured == null || !ONLINE_STATUS.equalsIgnoreCase(StringUtils.trimToEmpty(featured.getStatus()))) {
            return null;
        }

        LocalDateTime contentLastActiveAt = resolveContentLastActiveAt(featured.getSessionId());
        var historyPage = conversationHistoryReplayService == null
                ? null
                : conversationHistoryReplayService.queryConversationHistoryPage(
                featured.getSessionId(), DEFAULT_HISTORY_PAGE_SIZE, null);

        return FeaturedConversationPublicDetail.builder()
                .featuredId(featured.getFeaturedId())
                .unitId(featured.getUnitId())
                .unitKind("featured_conversation")
                .sessionId(featured.getSessionId())
                .title(featured.getTitle())
                .summary(featured.getSummary())
                .coverUrl(featured.getCoverUrl())
                .tags(featured.getTags())
                .status(featured.getStatus())
                .publishedAt(featured.getPublishedAt())
                .contentLastActiveAt(contentLastActiveAt)
                .contentAvailable(historyPage != null)
                .contentUnavailableReason(historyPage == null ? CONTENT_UNAVAILABLE_REASON : null)
                .historyPage(historyPage)
                .build();
    }

    /**
     * 读取精品会话的 canonical 展示行。
     *
     * <p>只读账本投影，不订阅实时流，也不触发任何执行；前端拿到后按只读
     * projection 渲染，与真实会话共用同一套行协议。</p>
     */
    public ConversationSnapshot querySessionRows(String featuredId,
                                                 Integer tailRuns,
                                                 String detail) {
        FeaturedConversation featured = requireOnlineFeatured(featuredId);
        if (sessionProjectionService == null) {
            return null;
        }
        return sessionProjectionService.querySnapshot(
                featured.getSessionId(),
                tailRuns,
                detail
        );
    }

    /**
     * 旧精选 replay 端点：先校验 run 属于已上线精品会话，再返回单 run 回放。
     *
     * <p>只为兼容期保留；新前端应改用 canonical 行端点。</p>
     *
     * @deprecated 使用 {@link #querySessionRows(String, Integer, String)}
     */
    @Deprecated
    public ConversationRunReplay queryRunReplay(String featuredId, String requestId) {
        if (StringUtils.isBlank(featuredId) || StringUtils.isBlank(requestId)) {
            throw new IllegalArgumentException("featuredId 和 requestId 不能为空");
        }
        FeaturedConversation featured = requireOnlineFeatured(featuredId);
        DialogueRunView run = executionLedgerQueryService.queryRunSummary(requestId);
        if (run == null || !StringUtils.equals(featured.getSessionId(), run.getSessionId())) {
            throw new IllegalArgumentException("requestId 不属于该精品会话");
        }
        ConversationRunReplay replay = conversationHistoryReplayService.queryRunReplay(requestId);
        if (replay == null) {
            throw new IllegalArgumentException("run replay 不可用");
        }
        return replay;
    }

    /**
     * 只读子会话行：先确认父级精选已上线，再确认该子会话确实属于父会话。
     */
    public ConversationSnapshot queryChildSessionRows(String featuredId,
                                                      String childSessionId,
                                                      Integer tailRuns,
                                                      String detail) {
        if (StringUtils.isBlank(childSessionId)) {
            return null;
        }
        ConversationSnapshot rootSnapshot = querySessionRows(featuredId, tailRuns, detail);
        if (rootSnapshot == null || !resolveChildSessionIds(rootSnapshot).contains(childSessionId)) {
            return null;
        }
        return sessionProjectionService.querySnapshot(childSessionId, tailRuns, detail);
    }

    private List<String> resolveChildSessionIds(ConversationSnapshot snapshot) {
        if (snapshot == null) {
            return List.of();
        }
        LinkedHashSet<String> childSessionIds = new LinkedHashSet<>();
        if (snapshot.getState() != null
                && snapshot.getState().getSubagents() != null
                && snapshot.getState().getSubagents().getChildSessionIds() != null) {
            childSessionIds.addAll(snapshot.getState().getSubagents().getChildSessionIds());
        }
        if (snapshot.getRows() != null) {
            for (var row : snapshot.getRows()) {
                if (row.getPayload() == null) {
                    continue;
                }
                Object childSessionId = row.getPayload().get("childSessionId");
                if (childSessionId != null && StringUtils.isNotBlank(String.valueOf(childSessionId))) {
                    childSessionIds.add(String.valueOf(childSessionId));
                }
            }
        }
        return List.copyOf(childSessionIds);
    }

    private FeaturedConversation requireOnlineFeatured(String featuredId) {
        if (StringUtils.isBlank(featuredId)) {
            throw new IllegalArgumentException("featuredId 不能为空");
        }
        FeaturedConversation featured =
                featuredConversationRepository.queryByFeaturedId(featuredId);
        if (featured == null
                || !ONLINE_STATUS.equalsIgnoreCase(
                        StringUtils.trimToEmpty(featured.getStatus()))) {
            throw new IllegalArgumentException("精品会话不存在或未上线");
        }
        return featured;
    }

    private FeaturedConversationCardView toCardView(FeaturedConversation featured) {
        if (featured == null) {
            return null;
        }
        return FeaturedConversationCardView.builder()
                .featuredId(featured.getFeaturedId())
                .unitId(featured.getUnitId())
                .unitKind("featured_conversation")
                .sessionId(featured.getSessionId())
                .title(featured.getTitle())
                .summary(featured.getSummary())
                .coverUrl(featured.getCoverUrl())
                .tags(featured.getTags())
                .publishedAt(featured.getPublishedAt())
                .contentLastActiveAt(resolveContentLastActiveAt(featured.getSessionId()))
                .build();
    }

    private LocalDateTime resolveContentLastActiveAt(String sessionId) {
        if (StringUtils.isBlank(sessionId) || executionLedgerQueryService == null) {
            return null;
        }
        DialogueSessionView session = executionLedgerQueryService.querySessionHistorySummary(sessionId);
        return session == null ? null : session.getLastActiveAt();
    }
}
