package org.wwz.ai.trigger.http.agent;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.application.agent.authorization.SessionOwnershipDeniedException;
import org.wwz.ai.application.agent.conversation.ConversationDelivery;
import org.wwz.ai.application.agent.conversation.ConversationFrame;
import org.wwz.ai.application.agent.conversation.ConversationProtocol;
import org.wwz.ai.application.agent.conversation.ConversationProjectionTelemetryEvent;
import org.wwz.ai.application.agent.conversation.ConversationSnapshot;
import org.wwz.ai.application.agent.conversation.ConversationTurnReplay;
import org.wwz.ai.application.agent.conversation.ConversationTurnReplayApplicationService;
import org.wwz.ai.application.agent.conversation.SessionProjectionService;
import org.wwz.ai.application.agent.conversation.SubagentDirectoryApplicationService;
import org.wwz.ai.domain.agent.ledger.model.SubagentDirectoryEntry;
import org.wwz.ai.domain.agent.ledger.timeline.ITimelineItemRepository;
import org.wwz.ai.domain.agent.ledger.model.SubagentDirectoryPage;
import org.wwz.ai.trigger.http.agent.vo.SubagentDirectoryEntryRespVO;
import org.wwz.ai.trigger.http.agent.vo.SubagentDirectoryRespVO;
import org.wwz.ai.trigger.http.cute.support.SseLifecycleSupport;
import org.wwz.ai.types.agent.config.AgentExecutorNames;
import org.wwz.ai.types.agent.config.AgentExecutorProperties;
import org.wwz.ai.types.agent.user.UserRequestContext;
import org.wwz.ai.types.enums.ResponseCode;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 会话展示行投影读取入口。
 *
 * <p>与 {@link AgentConversationHistoryController} 属于同一会话读面，但职责不同：
 * 后者返回账本历史页与 run 回放，供旧展示链使用；本入口返回服务端已经组装好的
 * typed rows，是前端新渲染链的唯一数据来源。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/agent/conversation")
public class AgentConversationProjectionController {

    @Resource
    private ConversationSessionAuthorizationService conversationSessionAuthorizationService;

    @Resource
    private SessionProjectionService sessionProjectionService;

    @Resource
    private ConversationTurnReplayApplicationService conversationTurnReplayApplicationService;

    @Resource
    private SubagentDirectoryApplicationService subagentDirectoryApplicationService;

    @Resource
    private ApplicationEventPublisher eventPublisher;

    @Resource
    private ITimelineItemRepository timelineItemRepository;

    @Resource
    private AgentExecutorProperties agentExecutorProperties;

    @Resource
    @Qualifier(AgentExecutorNames.HEARTBEAT_SCHEDULER)
    private TaskScheduler heartbeatScheduler;

    /**
     * 读取会话最近若干轮的展示行快照。
     *
     * @param tailRuns 需要回溯的用户可见轮次数（缺省 8，上限 100）
     */
    @GetMapping("/sessions/{sessionId}/rows")
    public Response<ConversationSnapshot> rows(
            @PathVariable("sessionId") String sessionId,
            @RequestParam(name = "tailRuns", required = false) Integer tailRuns,
            @RequestParam(name = "detail", required = false) String detail,
            @RequestParam(name = "protocolVersion", required = false) String protocolVersion) {
        try {
            if (!ConversationProtocol.isCompatible(protocolVersion)) {
                publishProtocolMismatch("rows");
                throw new IllegalArgumentException("页面协议版本不兼容，请刷新或升级客户端");
            }
            String userId = UserRequestContext.requireUserId();
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
            ConversationSnapshot snapshot =
                    sessionProjectionService.querySnapshot(sessionId, tailRuns, detail);
            if (snapshot == null) {
                throw new IllegalArgumentException("当前会话不存在");
            }
            fillEventSeq(sessionId, snapshot);
            return Response.<ConversationSnapshot>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(snapshot)
                    .build();
        } catch (Exception e) {
            return Response.<ConversationSnapshot>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(e.getMessage())
                    .build();
        }
    }

    /**
     * 按轮读取完整执行轨迹：首屏 summary 之后，用户展开某一轮时补齐。
     */
    @GetMapping("/sessions/{sessionId}/turns/{turnId}/rows")
    public Response<ConversationSnapshot> turnRows(
            @PathVariable("sessionId") String sessionId,
            @PathVariable("turnId") String turnId,
            @RequestParam(name = "protocolVersion", required = false) String protocolVersion) {
        try {
            if (!ConversationProtocol.isCompatible(protocolVersion)) {
                publishProtocolMismatch("turnRows");
                throw new IllegalArgumentException("页面协议版本不兼容，请刷新或升级客户端");
            }
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(
                    UserRequestContext.requireUserId(), sessionId);
            ConversationSnapshot snapshot =
                    sessionProjectionService.queryTurnRows(sessionId, turnId);
            if (snapshot == null) {
                throw new IllegalArgumentException("该轮执行轨迹不存在");
            }
            fillEventSeq(sessionId, snapshot);
            return Response.<ConversationSnapshot>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(snapshot)
                    .build();
        } catch (Exception e) {
            return Response.<ConversationSnapshot>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(e.getMessage())
                    .build();
        }
    }

    /**
     * 单轮只读展示回放：一次请求返回该轮及子 Agent 树的 canonical 行。
     *
     * <p>接口只读账本，不触发模型、工具或任何写操作；前端必须复用真实聊天
     * 的渲染组件与归约链路进行本地播放。</p>
     */
    @GetMapping("/sessions/{sessionId}/turns/{turnId}/replay")
    public Response<ConversationTurnReplay> turnReplay(
            @PathVariable("sessionId") String sessionId,
            @PathVariable("turnId") String turnId,
            @RequestParam(name = "protocolVersion", required = false) String protocolVersion) {
        try {
            if (!ConversationProtocol.isCompatible(protocolVersion)) {
                publishProtocolMismatch("turnReplay");
                throw new IllegalArgumentException("页面协议版本不兼容，请刷新或升级客户端");
            }
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(
                    UserRequestContext.requireUserId(), sessionId);
            ConversationTurnReplay replay =
                    conversationTurnReplayApplicationService.query(sessionId, turnId);
            if (replay == null) {
                throw new IllegalArgumentException("该轮执行轨迹不存在");
            }
            return Response.<ConversationTurnReplay>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(replay)
                    .build();
        } catch (Exception e) {
            return Response.<ConversationTurnReplay>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(e.getMessage())
                    .build();
        }
    }

    /**
     * 读取比游标更早的一页展示行。
     *
     * <p>返回结果只用于按 rowId 合并，不是完整快照；客户端必须保留现有
     * {@code seq/logEpoch}，不能把更早页当成整体替换。</p>
     */
    @GetMapping("/sessions/{sessionId}/rows/older")
    public Response<ConversationSnapshot> older(
            @PathVariable("sessionId") String sessionId,
            @RequestParam(name = "beforeCursor") String beforeCursor,
            @RequestParam(name = "tailRuns", required = false) Integer tailRuns,
            @RequestParam(name = "detail", required = false) String detail) {
        try {
            String userId = UserRequestContext.requireUserId();
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
            ConversationSnapshot snapshot =
                    sessionProjectionService.queryOlderSnapshot(
                            sessionId, beforeCursor, tailRuns, detail);
            if (snapshot == null) {
                throw new IllegalArgumentException("当前会话不存在");
            }
            fillEventSeq(sessionId, snapshot);
            return Response.<ConversationSnapshot>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(snapshot)
                    .build();
        } catch (Exception e) {
            return Response.<ConversationSnapshot>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(e.getMessage())
                    .build();
        }
    }

    /**
     * 当前会话的直接子 Agent 目录。
     *
     * <p>只返回直接子会话与直接后台派发，不展开整棵树，也不回放会话 run；
     * 已结束项使用 opaque cursor 分页，避免 /tree 的 100 节点上限截断名册。</p>
     */
    @GetMapping("/sessions/{sessionId}/subagents")
    public Response<SubagentDirectoryRespVO> subagents(
            @PathVariable("sessionId") String sessionId,
            @RequestParam(name = "endedCursor", required = false) String endedCursor,
            @RequestParam(name = "endedLimit", required = false) Integer endedLimit,
            @RequestParam(name = "protocolVersion", required = false) String protocolVersion) {
        try {
            if (!ConversationProtocol.isCompatible(protocolVersion)) {
                publishProtocolMismatch("subagents");
                throw new IllegalArgumentException("页面协议版本不兼容，请刷新或升级客户端");
            }
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(
                    UserRequestContext.requireUserId(), sessionId);
            SubagentDirectoryPage page = subagentDirectoryApplicationService.queryDirectory(
                    sessionId, endedCursor, endedLimit);
            return Response.<SubagentDirectoryRespVO>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(toSubagentDirectoryRespVO(page))
                    .build();
        } catch (Exception e) {
            return Response.<SubagentDirectoryRespVO>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(e.getMessage())
                    .build();
        }
    }

    private SubagentDirectoryRespVO toSubagentDirectoryRespVO(SubagentDirectoryPage page) {
        if (page == null) {
            return SubagentDirectoryRespVO.builder()
                    .childSessionIds(List.of())
                    .running(List.of())
                    .ended(SubagentDirectoryRespVO.Ended.builder()
                            .total(0)
                            .items(List.of())
                            .hasMore(false)
                            .build())
                    .build();
        }
        return SubagentDirectoryRespVO.builder()
                .revision(page.getRevision())
                .childSessionIds(page.getChildSessionIds() == null
                        ? List.of() : page.getChildSessionIds())
                .running(page.getRunning() == null
                        ? List.of()
                        : page.getRunning().stream()
                                .map(this::toSubagentDirectoryEntryRespVO)
                                .toList())
                .ended(SubagentDirectoryRespVO.Ended.builder()
                        .total(page.getEndedTotal())
                        .items(page.getEnded() == null
                                ? List.of()
                                : page.getEnded().stream()
                                        .map(this::toSubagentDirectoryEntryRespVO)
                                        .toList())
                        .nextCursor(page.getNextCursor())
                        .hasMore(page.isHasMore())
                        .build())
                .degraded(page.isDegraded())
                .build();
    }

    private SubagentDirectoryEntryRespVO toSubagentDirectoryEntryRespVO(
            SubagentDirectoryEntry entry) {
        if (entry == null) {
            return null;
        }
        return SubagentDirectoryEntryRespVO.builder()
                .childSessionId(entry.getChildSessionId())
                .childRequestId(entry.getChildRequestId())
                .agentId(entry.getAgentId())
                .toolCallId(entry.getToolCallId())
                .backgroundTaskId(entry.getBackgroundTaskId())
                .subagentType(entry.getSubagentType())
                .title(entry.getTitle())
                .summary(entry.getSummary())
                .status(entry.getStatus())
                .startedAt(iso(entry.getStartedAt()))
                .endedAt(iso(entry.getEndedAt()))
                .build();
    }

    private static String iso(LocalDateTime time) {
        return time == null
                ? null
                : time.atZone(ZoneId.systemDefault()).toInstant().toString();
    }

    /**
     * 会话展示行的观察流：{@code hello → snapshot → delta*}，
     * 断线重连携水位时为 {@code hello → delta*（补发）→ delta*（实时）}。
     *
     * <p>客户端可带 {@code baseLogEpoch + baseSeq} 声明已连续应用到的水位：
     * 同纪元且水位在服务端增量日志保留窗内时只补缺失增量；无水位、
     * 纪元不符或超窗时先给完整快照，客户端整体替换。之后只应用
     * {@code seq} 连续的增量，断档由客户端携水位重新订阅。</p>
     */
    @GetMapping(value = "/sessions/{sessionId}/rows/stream",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@PathVariable("sessionId") String sessionId,
                             @RequestParam(name = "tailRuns", required = false) Integer tailRuns,
                             @RequestParam(name = "detail", required = false) String detail,
                             @RequestParam(name = "protocolVersion", required = false) String protocolVersion,
                             @RequestParam(name = "baseLogEpoch", required = false) String baseLogEpoch,
                             @RequestParam(name = "baseSeq", required = false) Long baseSeq,
                             @RequestParam(name = "last_event_seq", required = false) Long lastEventSeq,
                             @RequestParam(name = "delivery", required = false) String delivery) {
        if (!ConversationProtocol.isCompatible(protocolVersion)) {
            publishProtocolMismatch("stream");
            SseEmitter rejected = SseLifecycleSupport.createLongLivedEmitter();
            sendFrame(rejected, ConversationFrame.builder()
                    .protocolVersion(ConversationProtocol.VERSION)
                    .frameType(ConversationFrame.FRAME_ERROR)
                    .topic(ConversationFrame.TOPIC_CONVERSATION)
                    .sessionId(sessionId)
                    .sentAt(Instant.now().toString())
                    .payload(new org.wwz.ai.application.agent.conversation.ConversationFramePayload.Error(
                            "页面协议版本不兼容，请刷新或升级客户端",
                            "PROTOCOL_VERSION_MISMATCH"))
                    .build());
            rejected.complete();
            log.warn("会话行协议不兼容，拒绝建流: sessionId={} protocolVersion={}",
                    sessionId, protocolVersion);
            return rejected;
        }
        try {
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(
                    UserRequestContext.requireUserId(), sessionId);
        } catch (SessionOwnershipDeniedException e) {
            // 新建会话在首条消息被 POST 接受前还没有 session 行。这是正常竞态，
            // 不能把观察流连接变成 500：空收口让客户端按自己的重连节奏再来，
            // 等 session 落库后自然拿到真实快照。
            SseEmitter pending = SseLifecycleSupport.createLongLivedEmitter();
            pending.complete();
            return pending;
        }

        // spec 034：last_event_seq 是 runtime_events 事件水位声明，与增量日志
        // baseLogEpoch+baseSeq 是不同序号空间。只带事件水位时走完整快照回放
        // （水位过旧语义）；两者同带时以增量水位续传为准。
        if (lastEventSeq != null && lastEventSeq < 0) {
            SseEmitter rejected = SseLifecycleSupport.createLongLivedEmitter();
            rejected.complete();
            log.warn("会话行观察流 last_event_seq 非法: sessionId={} lastEventSeq={}",
                    sessionId, lastEventSeq);
            return rejected;
        }
        if (lastEventSeq != null && baseSeq == null) {
            baseLogEpoch = null;
        }

        SseEmitter emitter = SseLifecycleSupport.createLongLivedEmitter();
        AtomicBoolean closed = new AtomicBoolean(false);

        AutoCloseable handle = sessionProjectionService.openStream(
                sessionId,
                tailRuns,
                frame -> sendFrame(emitter, frame),
                detail,
                baseLogEpoch,
                baseSeq,
                ConversationDelivery.parse(delivery)
        );

        ScheduledFuture<?> heartbeat = heartbeatScheduler.scheduleAtFixedRate(
                () -> sendFrame(emitter, ConversationFrame.heartbeat(sessionId, null, 0L)),
                Instant.now().plus(Duration.ofMillis(heartbeatIntervalMillis())),
                Duration.ofMillis(heartbeatIntervalMillis())
        );

        Runnable cleanup = () -> {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            heartbeat.cancel(true);
            try {
                handle.close();
            } catch (Exception e) {
                log.debug("关闭会话行观察流失败: sessionId={}", sessionId, e);
            }
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(() -> {
            cleanup.run();
            emitter.complete();
        });
        emitter.onError(throwable -> cleanup.run());
        return emitter;
    }

    /** 填充 timeline 事件水位；查询失败降级为 0，不阻断快照读取。 */
    private void fillEventSeq(String sessionId, ConversationSnapshot snapshot) {
        try {
            snapshot.setEventSeq(timelineItemRepository.maxEventSeq(sessionId));
        } catch (RuntimeException e) {
            log.debug("读取 timeline 事件水位失败: sessionId={}", sessionId, e);
            snapshot.setEventSeq(0L);
        }
    }

    private void publishProtocolMismatch(String reason) {
        try {
            eventPublisher.publishEvent(new ConversationProjectionTelemetryEvent(
                    ConversationProjectionTelemetryEvent.Metric.PROTOCOL_MISMATCH, reason));
        } catch (RuntimeException e) {
            log.debug("会话行协议不兼容指标发布失败: reason={}", reason, e);
        }
    }

    private void sendFrame(SseEmitter emitter, ConversationFrame frame) {
        try {
            emitter.send(SseEmitter.event()
                    .name("frame")
                    .data(frame, MediaType.APPLICATION_JSON));
        } catch (Exception e) {
            // 客户端断开由 emitter 生命周期回调统一收口，这里不再重复关闭。
            log.debug("会话行帧发送失败: sessionId={} frameType={}",
                    frame == null ? null : frame.getSessionId(),
                    frame == null ? null : frame.getFrameType(), e);
        }
    }

    private long heartbeatIntervalMillis() {
        long configured = agentExecutorProperties.getHeartbeat().getIntervalMillis();
        return configured > 0 ? configured : 10_000L;
    }
}
