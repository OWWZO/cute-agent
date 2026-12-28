package org.wwz.ai.domain.agent.runtime.cancel;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.adapter.port.AgentMessageStream;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.planmode.PendingPlanApprovalRegistry;
import org.wwz.ai.types.agent.exception.AgentConcurrentRunException;

import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 进程内活跃 run 索引：requestId → 上下文/取消标志/当前观察流。
 * 供 POST /stop 定位当前执行，也供 SSE 断开时解绑观察流。
 * <p>同一 session 同时只有一个活跃 run；SSE 断开只解绑观察流。</p>
 */
@Slf4j
@Component
public class ActiveAgentRunRegistry {

    public static final String CONCURRENT_RUN_MESSAGE =
            "已有任务在进行中，请等待完成或先停止后再试";

    public static final class ActiveRun {
        private final String requestId;
        private final String sessionId;
        private final String userId;
        private final String commandId;
        private final RunCancellation cancellation;
        private final AtomicBoolean dispatchClaimed = new AtomicBoolean(false);
        /** 控制面 inject 队列：与 AgentContext 共享，不 begin 第二次 run */
        private final ConcurrentLinkedQueue<PendingInjectMessage> pendingInjects = new ConcurrentLinkedQueue<>();
        private volatile AgentContext agentContext;
        private final AtomicReference<AgentMessageStream> stream = new AtomicReference<>();

        public ActiveRun(String requestId, String sessionId, String userId, RunCancellation cancellation) {
            this(requestId, sessionId, userId, null, cancellation);
        }

        public ActiveRun(String requestId, String sessionId, String userId,
                         String commandId, RunCancellation cancellation) {
            this.requestId = requestId;
            this.sessionId = sessionId;
            this.userId = userId;
            this.commandId = commandId;
            this.cancellation = cancellation;
        }

        public String getRequestId() {
            return requestId;
        }

        public String getSessionId() {
            return sessionId;
        }

        public String getUserId() {
            return userId;
        }

        public String getCommandId() {
            return commandId;
        }

        public RunCancellation getCancellation() {
            return cancellation;
        }

        public ConcurrentLinkedQueue<PendingInjectMessage> getPendingInjects() {
            return pendingInjects;
        }

        public AgentContext getAgentContext() {
            return agentContext;
        }

        public void setAgentContext(AgentContext agentContext) {
            this.agentContext = agentContext;
        }

        public AgentMessageStream getStream() {
            return stream.get();
        }

        public void setStream(AgentMessageStream stream) {
            this.stream.set(stream);
        }

        /**
         * 同一 requestId 的重试只能有一个请求真正注册派发。
         */
        public boolean tryClaimDispatch() {
            return dispatchClaimed.compareAndSet(false, true);
        }

        private boolean detachStream(AgentMessageStream expected) {
            return stream.compareAndSet(expected, null);
        }
    }

    private final Map<String, ActiveRun> byRequestId = new ConcurrentHashMap<>();
    /** sessionId → requestId，供 GET 旁观按会话挂流，并保证同一会话只有一个活跃 run。 */
    private final Map<String, String> bySessionId = new ConcurrentHashMap<>();
    /**
     * 手动压缩占位：sessionId → compaction requestId。与活跃 run 共用同一把
     * claim 锁互斥，但不伪装成 ActiveRun——否则 ingress 会把新消息转成对压缩的
     * guidance inject、/stop 会去取消一个同步 HTTP 压缩，语义全错。
     * 占位期间 begin() 抛并发异常（新消息按既有链路排队/拒绝），
     * findBySessionId/findByRootSessionId 不受影响，stop/inject 不误伤压缩。
     */
    private final Map<String, String> compactionBySessionId = new ConcurrentHashMap<>();
    /** run claim 与 compaction claim 的共同互斥锁，保证两者不会同时抢到同一 session。 */
    private final Object sessionClaimLock = new Object();

    @Resource
    private PendingPlanApprovalRegistry pendingPlanApprovalRegistry;

    @Resource
    private org.wwz.ai.domain.agent.runtime.planmode.IPlanApprovalRepository planApprovalRepository;

    /**
     * @deprecated 使用 {@link #begin(String, String, String)}。仍转调三参数方法。
     */
    @Deprecated
    public ActiveRun begin(String requestId, String sessionId) {
        return begin(requestId, sessionId, null);
    }

    /**
     * 注册活跃 run。同一 session 若已有另一个仍存活的 requestId，抛出 {@link AgentConcurrentRunException}。
     * 同一 userId 的不同 session 可以同时 begin。
     */
    public ActiveRun begin(String requestId, String sessionId, String userId) {
        return begin(requestId, sessionId, userId, null);
    }

    public ActiveRun begin(String requestId, String sessionId, String userId, String commandId) {
        synchronized (sessionClaimLock) {
            return beginLocked(requestId, sessionId, userId, commandId);
        }
    }

    private ActiveRun beginLocked(String requestId, String sessionId, String userId, String commandId) {
        // begin 只建立进程内索引和取消令牌，不代表 ledger 已初始化；真正的运行账本
        // 仍由执行节点负责创建，避免取消注册表承担持久化职责。
        if (StringUtils.isBlank(requestId)) {
            throw new IllegalArgumentException("requestId 不能为空");
        }
        String rid = requestId.trim();
        ActiveRun existingRun = byRequestId.get(rid);
        if (existingRun != null) {
            if (StringUtils.isNotBlank(sessionId)
                    && !StringUtils.equals(existingRun.getSessionId(), sessionId.trim())) {
                throw concurrentRun(sessionId, existingRun.getRequestId(), rid);
            }
            return existingRun;
        }
        String sid = StringUtils.trimToNull(sessionId);
        if (sid != null) {
            String compactionRequestId = compactionBySessionId.get(sid);
            if (compactionRequestId != null) {
                // 手动压缩正在重写 working memory 投影，新 run 必须等它结束，
                // 否则会读到压缩前链并把新轮次 append 到即将被替换的投影上。
                throw concurrentRun(sid, compactionRequestId, rid);
            }
            String existingRequestId = bySessionId.get(sid);
            if (existingRequestId != null && !existingRequestId.equals(rid)) {
                ActiveRun existing = byRequestId.get(existingRequestId);
                // 已取消的 run 不再占用 session：用户停止后立刻发的新消息必须能开新 run，
                // 旧 run 的迟到写入由 run 身份（requestId/runId）与终态围栏丢弃。
                if (existing != null && !existing.getCancellation().isCancelled()) {
                    throw concurrentRun(sid, existingRequestId, rid);
                }
                // 索引指向的 run 已结束或已取消，允许新 run 接管。
                bySessionId.remove(sid, existingRequestId);
            }
        }

        String vid = StringUtils.trimToNull(userId);
        RunCancellation cancellation = new RunCancellation();
        ActiveRun run = new ActiveRun(rid, sessionId, vid, commandId, cancellation);
        // 判空与写入必须是同一原子操作，否则并发 begin 会替换掉仍在运行的记录。
        ActiveRun previous = byRequestId.putIfAbsent(rid, run);
        if (previous != null) {
            return previous;
        }
        if (sid != null) {
            String racedRequestId = bySessionId.putIfAbsent(sid, rid);
            if (racedRequestId != null && !racedRequestId.equals(rid)) {
                // 回滚 requestId 索引，保持「session 同时只有一个活跃 run」不变量。
                byRequestId.remove(rid, run);
                throw concurrentRun(sid, racedRequestId, rid);
            }
        }
        return run;
    }

    private AgentConcurrentRunException concurrentRun(String sid, String existingRequestId, String newRequestId) {
        ActiveRun existing = byRequestId.get(existingRequestId);
        String existingSession = existing == null || StringUtils.isBlank(existing.getSessionId())
                ? sid
                : existing.getSessionId();
        log.warn("reject concurrent run sessionId={} activeRequestId={} activeSessionId={} newRequestId={}",
                sid, existingRequestId, existingSession, newRequestId);
        return new AgentConcurrentRunException(
                CONCURRENT_RUN_MESSAGE,
                existingRequestId,
                existingSession);
    }

    public void bindContext(String requestId, AgentContext agentContext) {
        // Context 在执行树准备完成后才绑定，因此 stop 可能先于 bind 到达；这种情况下
        // 取消令牌仍然有效，后续 bind 会把同一令牌注入 context。
        // inject 队列与 cancel 同理：bind 前到达的指导消息保留在 ActiveRun 队列中。
        ActiveRun run = byRequestId.get(requestId);
        if (run == null || agentContext == null) {
            return;
        }
        run.setAgentContext(agentContext);
        // 用户 stop 令牌是外部注入的父令牌：经令牌链透传，/stop 杀得到嵌套子 Agent；
        // 子 Agent 后续覆盖自己的任务级令牌（TaskStop）不会顶掉它。
        agentContext.control().bindParentCancellation(run.getCancellation());
        agentContext.bindPendingInjectQueue(run.getPendingInjects());
    }

    public void bindStream(String requestId, AgentMessageStream stream) {
        // SSE 只负责承载观察结果。客户端断开后解绑当前流，但不能影响仍在后台执行的
        // run；真正的取消只允许由显式 stop 入口触发。
        ActiveRun run = byRequestId.get(requestId);
        if (run == null) {
            return;
        }
        run.setStream(stream);
        if (stream != null) {
            // 回调捕获具体流实例，旧连接的迟到 abort 不能清掉后来绑定的新连接。
            stream.onAbort(() -> detachStream(requestId, stream));
        }
    }

    /**
     * 解绑已经断开的观察流，但保留 run、取消令牌和 Agent 上下文。
     *
     * @return true 表示当前绑定的正是 expectedStream，并且已完成解绑
     */
    public boolean detachStream(String requestId, AgentMessageStream expectedStream) {
        if (StringUtils.isBlank(requestId) || expectedStream == null) {
            return false;
        }
        ActiveRun run = byRequestId.get(requestId.trim());
        if (run == null || !run.detachStream(expectedStream)) {
            return false;
        }
        log.info("detach agent run stream requestId={}", requestId);
        return true;
    }

    /**
     * @return true 若首次成功取消
     */
    public boolean cancel(String requestId, String reason) {
        // 取消顺序是“原子置位 -> 解除交互等待”。先置位保证并发的显式 stop
        // 只有一个调用者执行清理。detached 后台任务不级联停止。
        ActiveRun run = byRequestId.get(StringUtils.trimToEmpty(requestId));
        if (run == null) {
            return false;
        }
        boolean first = run.getCancellation().cancel(reason);
        if (!first) {
            return false;
        }
        log.info("cancel agent run requestId={} reason={}", requestId, reason);
        // 两条清理路径处理的是不同状态：持久化记录 + 进程内等待中的 Future，
        // 必须都执行，且任一路异常不能挡住另一条。
        if (planApprovalRepository != null) {
            try {
                planApprovalRepository.cancelBySourceRequestId(requestId, reason);
            } catch (Exception e) {
                log.warn("cancel persisted plan approval failed requestId={}", requestId, e);
            }
        }
        if (pendingPlanApprovalRegistry != null) {
            try {
                pendingPlanApprovalRegistry.cancelByRequestId(requestId, reason);
            } catch (Exception e) {
                log.warn("cancel pending plan approval failed requestId={}", requestId, e);
            }
        }
        // detached 后台子 Agent 不随父 stop 级联；父占用释放后子任务继续。
        return true;
    }

    /**
     * 同根会话下的活跃 run。用户 stop 是整棵树停止，不能只取消根 requestId。
     *
     * <p>子 Agent 的 ActiveRun 在 {@code SubAgentRunner.registerChildRun()} 中
     * 绑定了自己的子上下文，因此 {@code getRootSessionId()} 能给出树根；
     * 根 run 自己（context 尚未绑定时）回退到 sessionId。</p>
     */
    public List<ActiveRun> findByRootSessionId(String rootSessionId) {
        String root = StringUtils.trimToNull(rootSessionId);
        if (root == null) {
            return List.of();
        }
        List<ActiveRun> matched = new ArrayList<>();
        for (ActiveRun run : byRequestId.values()) {
            if (StringUtils.equals(root, resolveRootSessionId(run))) {
                matched.add(run);
            }
        }
        return matched;
    }

    /** run 所属树根；context 未绑定时按 sessionId 兜底。 */
    public String resolveRootSessionId(ActiveRun run) {
        if (run == null) {
            return null;
        }
        AgentContext context = run.getAgentContext();
        if (context == null) {
            return run.getSessionId();
        }
        return StringUtils.defaultIfBlank(
                context.getRootSessionId(),
                StringUtils.defaultIfBlank(context.getSessionId(), run.getSessionId()));
    }

    public Optional<ActiveRun> find(String requestId) {
        if (StringUtils.isBlank(requestId)) {
            return Optional.empty();
        }
        return Optional.ofNullable(byRequestId.get(requestId.trim()));
    }

    public Optional<ActiveRun> findBySessionId(String sessionId) {
        if (StringUtils.isBlank(sessionId)) {
            return Optional.empty();
        }
        String requestId = bySessionId.get(sessionId.trim());
        if (StringUtils.isBlank(requestId)) {
            return Optional.empty();
        }
        return find(requestId);
    }

    /**
     * 尝试为手动压缩占位。会话已有活跃 run（含子 Agent，其 root 指向本会话）、
     * 已取消但未收口的 run、或已有压缩在跑时返回 false，调用方据此回 409。
     * 与 begin() 同锁，保证「查无活跃 run + 占位」与「新 run claim」原子互斥。
     */
    public boolean tryBeginCompaction(String sessionId, String requestId) {
        String sid = StringUtils.trimToNull(sessionId);
        String rid = StringUtils.trimToNull(requestId);
        if (sid == null || rid == null) {
            return false;
        }
        synchronized (sessionClaimLock) {
            if (compactionBySessionId.containsKey(sid)
                    || bySessionId.containsKey(sid)
                    || !findByRootSessionId(sid).isEmpty()) {
                return false;
            }
            compactionBySessionId.put(sid, rid);
            return true;
        }
    }

    /** 释放压缩占位；只删自己那一份，迟到释放不会误删后一轮压缩。 */
    public void endCompaction(String sessionId, String requestId) {
        String sid = StringUtils.trimToNull(sessionId);
        String rid = StringUtils.trimToNull(requestId);
        if (sid != null && rid != null) {
            compactionBySessionId.remove(sid, rid);
        }
    }

    public boolean isCompacting(String sessionId) {
        String sid = StringUtils.trimToNull(sessionId);
        return sid != null && compactionBySessionId.containsKey(sid);
    }

    public void end(String requestId) {
        // end 只移除进程内索引；run 的最终状态已经由 ledger finishRun 持久化，不能
        // 因为内存清理而丢失历史查询所需事实。
        if (StringUtils.isBlank(requestId)) {
            return;
        }
        String rid = requestId.trim();
        ActiveRun removed = byRequestId.remove(rid);
        if (removed != null && StringUtils.isNotBlank(removed.getSessionId())) {
            bySessionId.remove(removed.getSessionId().trim(), rid);
        }
    }

    public boolean isCancelled(String requestId) {
        ActiveRun run = byRequestId.get(StringUtils.trimToEmpty(requestId));
        return run != null && run.getCancellation().isCancelled();
    }
}
