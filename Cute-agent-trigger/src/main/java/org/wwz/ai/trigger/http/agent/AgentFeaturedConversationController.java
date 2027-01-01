package org.wwz.ai.trigger.http.agent;

import org.apache.commons.collections4.CollectionUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.agent.conversation.ConversationProtocol;
import org.wwz.ai.application.agent.conversation.ConversationSnapshot;
import org.wwz.ai.application.agent.featured.FeaturedConversationPublicQueryApplicationService;
import org.wwz.ai.domain.agent.ledger.model.ConversationHistoryPage;
import org.wwz.ai.domain.agent.ledger.model.ConversationRunReplay;
import org.wwz.ai.domain.agent.ledger.model.ConversationRunSummary;
import org.wwz.ai.domain.agent.ledger.model.FeaturedConversationCardView;
import org.wwz.ai.domain.agent.ledger.model.FeaturedConversationPageResult;
import org.wwz.ai.domain.agent.ledger.model.FeaturedConversationPublicDetail;
import org.wwz.ai.trigger.http.agent.mapper.ConversationRunReplayVoMapper;
import org.wwz.ai.trigger.http.agent.vo.ConversationHistoryPageRespVO;
import org.wwz.ai.trigger.http.agent.vo.FeaturedConversationCardRespVO;
import org.wwz.ai.trigger.http.agent.vo.FeaturedConversationDetailRespVO;
import org.wwz.ai.trigger.http.agent.vo.ConversationRunReplayRespVO;
import org.wwz.ai.trigger.http.agent.vo.ConversationRunSummaryRespVO;
import org.wwz.ai.trigger.http.agent.vo.PageRespVO;
import org.wwz.ai.types.enums.ResponseCode;

import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 精品对话公共接口。
 */
@RestController
@RequestMapping("/api/agent/featured-conversations")
public class AgentFeaturedConversationController {

    @Resource
    private FeaturedConversationPublicQueryApplicationService featuredConversationPublicQueryApplicationService;

    @GetMapping("/home")
    public Response<List<FeaturedConversationCardRespVO>> home(
            @RequestParam(name = "limit", defaultValue = "6") Integer limit
    ) {
        List<FeaturedConversationCardRespVO> cards =
                featuredConversationPublicQueryApplicationService.queryHomeCards(limit == null ? 6 : limit)
                        .stream()
                        .map(this::toCardRespVO)
                        .collect(Collectors.toList());
        return Response.<List<FeaturedConversationCardRespVO>>builder()
                .code(ResponseCode.SUCCESS.getCode())
                .info(ResponseCode.SUCCESS.getInfo())
                .data(cards)
                .build();
    }

    @GetMapping
    public Response<PageRespVO<FeaturedConversationCardRespVO>> list(
            @RequestParam(name = "pageNo", defaultValue = "1") Integer pageNo,
            @RequestParam(name = "pageSize", defaultValue = "20") Integer pageSize
    ) {
        FeaturedConversationPageResult<FeaturedConversationCardView> pageResult =
                featuredConversationPublicQueryApplicationService.queryPublicList(
                        pageNo == null ? 1 : pageNo,
                        pageSize == null ? 20 : pageSize
                );

        PageRespVO<FeaturedConversationCardRespVO> pageRespVO = PageRespVO.<FeaturedConversationCardRespVO>builder()
                .total(pageResult == null ? 0 : pageResult.getTotal())
                .list(pageResult == null || CollectionUtils.isEmpty(pageResult.getList())
                        ? List.of()
                        : pageResult.getList().stream()
                        .map(this::toCardRespVO)
                        .collect(Collectors.toList()))
                .build();
        return Response.<PageRespVO<FeaturedConversationCardRespVO>>builder()
                .code(ResponseCode.SUCCESS.getCode())
                .info(ResponseCode.SUCCESS.getInfo())
                .data(pageRespVO)
                .build();
    }

    @GetMapping("/{featuredId}")
    public Response<FeaturedConversationDetailRespVO> detail(
            @PathVariable("featuredId") String featuredId
    ) {
        FeaturedConversationPublicDetail detail =
                featuredConversationPublicQueryApplicationService.queryDetail(featuredId);
        return Response.<FeaturedConversationDetailRespVO>builder()
                .code(ResponseCode.SUCCESS.getCode())
                .info(ResponseCode.SUCCESS.getInfo())
                .data(toDetailRespVO(detail))
                .build();
    }

    /**
     * 精品会话的 canonical 展示行。
     *
     * <p>与真实会话共用 {@code ConversationSnapshot} 协议，前端只做只读投影；
     * 不暴露实时流，也不提供 run 级回放。</p>
     */
    @GetMapping("/{featuredId}/rows")
    public Response<ConversationSnapshot> rows(
            @PathVariable("featuredId") String featuredId,
            @RequestParam(name = "tailRuns", required = false) Integer tailRuns,
            @RequestParam(name = "detail", required = false) String detail,
            @RequestParam(name = "protocolVersion", required = false) String protocolVersion
    ) {
        try {
            if (!ConversationProtocol.isCompatible(protocolVersion)) {
                throw new IllegalArgumentException("页面协议版本不兼容，请刷新或升级客户端");
            }
            ConversationSnapshot snapshot =
                    featuredConversationPublicQueryApplicationService.querySessionRows(
                            featuredId,
                            tailRuns,
                            detail
                    );
            if (snapshot == null) {
                throw new IllegalArgumentException("精品会话内容不存在");
            }
            return Response.<ConversationSnapshot>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(snapshot)
                    .build();
        } catch (Exception exception) {
            return Response.<ConversationSnapshot>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(exception.getMessage())
                    .build();
        }
    }

    /**
     * 只读子会话 canonical 展示行。
     *
     * <p>仅当子会话属于已上线精品会话时返回；公共页面打开子 Agent 面板时
     * 用它加载同一协议的只读投影，不需要登录态，也不建立实时流。</p>
     */
    @GetMapping("/{featuredId}/sub-sessions/{childSessionId}/rows")
    public Response<ConversationSnapshot> childRows(
            @PathVariable("featuredId") String featuredId,
            @PathVariable("childSessionId") String childSessionId,
            @RequestParam(name = "tailRuns", required = false) Integer tailRuns,
            @RequestParam(name = "detail", required = false) String detail,
            @RequestParam(name = "protocolVersion", required = false) String protocolVersion
    ) {
        try {
            if (!ConversationProtocol.isCompatible(protocolVersion)) {
                throw new IllegalArgumentException("页面协议版本不兼容，请刷新或升级客户端");
            }
            ConversationSnapshot snapshot =
                    featuredConversationPublicQueryApplicationService.queryChildSessionRows(
                            featuredId,
                            childSessionId,
                            tailRuns,
                            detail
                    );
            if (snapshot == null) {
                throw new IllegalArgumentException("精品子会话内容不存在");
            }
            return Response.<ConversationSnapshot>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(snapshot)
                    .build();
        } catch (Exception exception) {
            return Response.<ConversationSnapshot>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(exception.getMessage())
                    .build();
        }
    }

    /**
     * 旧版单 run replay 端点。
     *
     * <p>canonical 行上线后前端已改走 {@code /rows}；这里保留一个兼容期，
     * 旧前端缓存不会因为端点被直接删除而 404。响应头带 {@code Deprecation}
     * 与 successor 链接，便于调用方迁移。</p>
     *
     * @deprecated 使用 {@link #rows(String, Integer, String, String)}
     */
    @Deprecated
    @GetMapping("/{featuredId}/runs/{requestId}/replay")
    public Response<ConversationRunReplayRespVO> replay(
            @PathVariable("featuredId") String featuredId,
            @PathVariable("requestId") String requestId,
            HttpServletResponse response
    ) {
        response.setHeader("Deprecation", "true");
        response.setHeader("Link",
                "</api/agent/featured-conversations/" + featuredId + "/rows>; rel=\"successor-version\"");
        try {
            ConversationRunReplay replay =
                    featuredConversationPublicQueryApplicationService.queryRunReplay(featuredId, requestId);
            return Response.<ConversationRunReplayRespVO>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(ConversationRunReplayVoMapper.toRespVO(replay))
                    .build();
        } catch (Exception exception) {
            return Response.<ConversationRunReplayRespVO>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(exception.getMessage())
                    .build();
        }
    }

    private FeaturedConversationCardRespVO toCardRespVO(FeaturedConversationCardView card) {
        if (card == null) {
            return null;
        }
        return FeaturedConversationCardRespVO.builder()
                .featuredId(card.getFeaturedId())
                .unitId(card.getUnitId())
                .unitKind(card.getUnitKind())
                .sessionId(card.getSessionId())
                .title(card.getTitle())
                .summary(card.getSummary())
                .coverUrl(card.getCoverUrl())
                .tags(card.getTags())
                .publishedAt(card.getPublishedAt())
                .contentLastActiveAt(card.getContentLastActiveAt())
                .build();
    }

    private FeaturedConversationDetailRespVO toDetailRespVO(FeaturedConversationPublicDetail detail) {
        if (detail == null) {
            return null;
        }
        return FeaturedConversationDetailRespVO.builder()
                .featuredId(detail.getFeaturedId())
                .sessionId(detail.getSessionId())
                .title(detail.getTitle())
                .summary(detail.getSummary())
                .coverUrl(detail.getCoverUrl())
                .tags(detail.getTags())
                .status(detail.getStatus())
                .publishedAt(detail.getPublishedAt())
                .contentLastActiveAt(detail.getContentLastActiveAt())
                .contentAvailable(detail.getContentAvailable())
                .contentUnavailableReason(detail.getContentUnavailableReason())
                .history(toHistoryPageRespVO(detail.getHistoryPage()))
                .build();
    }

    private ConversationHistoryPageRespVO toHistoryPageRespVO(ConversationHistoryPage page) {
        if (page == null) {
            return null;
        }
        return ConversationHistoryPageRespVO.builder()
                .sessionId(page.getSessionId())
                .title(page.getTitle())
                .status(ConversationRunReplayVoMapper.toStatusLabel(page.getStatus()))
                .collaborationMode(page.getCollaborationMode())
                .mainAgentKey(page.getMainAgentKey())
                .model(page.getModel())
                .thinking(page.getThinking())
                .thinkingEffort(page.getThinkingEffort())
                .latestRequestId(page.getLatestRequestId())
                .latestQueryPreview(page.getLatestQueryPreview())
                .latestSummaryPreview(page.getLatestSummaryPreview())
                .runCount(page.getRunCount())
                .finishedRunCount(page.getFinishedRunCount())
                .failedRunCount(page.getFailedRunCount())
                .startedAt(page.getStartedAt())
                .lastActiveAt(page.getLastActiveAt())
                .runs(page.getRuns() == null ? List.of() : page.getRuns().stream()
                        .map(this::toRunSummaryRespVO)
                        .collect(Collectors.toList()))
                .nextCursor(page.getNextCursor())
                .hasMore(page.isHasMore())
                .build();
    }

    private ConversationRunSummaryRespVO toRunSummaryRespVO(ConversationRunSummary run) {
        return ConversationRunSummaryRespVO.builder()
                .requestId(run.getRequestId())
                .turnId(run.getTurnId())
                .entryAgent(run.getEntryAgent())
                .status(ConversationRunReplayVoMapper.toStatusLabel(run.getStatus()))
                .runKind(run.getRunKind())
                .turnOrigin(run.getTurnOrigin())
                .originMeta(run.getOriginMeta())
                .queryPreview(run.getQueryPreview())
                .finalSummaryPreview(run.getFinalSummaryPreview())
                .finalSummaryText(run.getFinalSummaryText())
                .contextUsage(run.getContextUsage())
                .llmCallCount(run.getLlmCallCount())
                .toolCallCount(run.getToolCallCount())
                .artifactCount(run.getArtifactCount())
                .startedAt(run.getStartedAt())
                .finishedAt(run.getFinishedAt())
                .durationMs(run.getDurationMs())
                .hasReplay(run.getHasReplay())
                .build();
    }

}
