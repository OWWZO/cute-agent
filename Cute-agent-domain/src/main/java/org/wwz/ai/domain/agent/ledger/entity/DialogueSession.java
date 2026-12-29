package org.wwz.ai.domain.agent.ledger.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.SessionTitleSource;

import java.time.LocalDateTime;

/**
 * 会话级执行摘要。
 * <p>
 * 充血模型：所有者绑定、标题变更与 run 计数转移由实体自身承载，并强制以下不变量：
 * <ul>
 *     <li>已绑定会话不能被其他用户覆盖所有者；</li>
 *     <li>runCount / finishedRunCount / failedRunCount 均不得为负数；</li>
 *     <li>finishedRunCount 不得超过 runCount；</li>
 *     <li>failedRunCount 不得超过 finishedRunCount。</li>
 * </ul>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DialogueSession {

    private Long id;

    private String sessionId;

    private String userId;

    /**
     * 所属 IM 渠道绑定；{@code null} 表示 Web UI 原生会话。
     * <p>非空时该会话的读权限除了本人，还对该绑定 owner 开放。</p>
     */
    private Long bindingId;

    /**
     * IM 出站会话形态（C2C / GROUP / GUILD / DM）。
     * <p>唤醒轮和主动推送据此恢复出站目标；{@code null} 表示未记录。</p>
     */
    private String channelChatType;

    /** IM 出站目标 ID（openid / group_openid / channel_id）；{@code null} 表示未记录。 */
    private String channelTargetId;

    /** 最近入站消息 ID；终答据此走被动回复，{@code null} 表示未记录。 */
    private String channelLastMsgId;

    /** 最近入站时刻（UTC）；与 {@link #channelLastMsgId} 一起判断被动回复窗口。 */
    private LocalDateTime channelLastReceivedAt;

    /**
     * 会话类型 code，见 {@link org.wwz.ai.domain.agent.ledger.model.SessionKind}。
     */
    private String sessionKind;

    /** 父会话ID，仅审计与授权穿透。 */
    private String parentSessionId;

    /**
     * 根会话ID：根会话指向自己，子会话指向树根。
     * <p>{@code parent_session_id} 是权威血缘链，本列是它的缓存——用于一次查询取整棵会话树。
     * 将来开放多层嵌套时不必再改 schema。</p>
     */
    private String rootSessionId;

    /**
     * 子智能体类型（对应 {@code ai_agent_sub_agent_definition.agent_key}），决定该会话的工具池。
     * <p>身份列，只在建行时写入；{@code null} 表示未记录类型，装配时回退全量工具池。</p>
     */
    private String subAgentType;

    /** 普通模式主 Agent key；cluster 模式为空。 */
    private String mainAgentKey;

    private String title;

    /**
     * 标题来源 code，见 {@link org.wwz.ai.domain.agent.ledger.model.SessionTitleSource}。
     * <p>{@code null} 视为历史数据，读取侧按 {@code default/first_input} 兼容。</p>
     */
    private String titleSource;

    /** 产生 AI 标题的首轮 requestId；{@code null} 表示标题不是 AI 生成的。 */
    private String titleRequestId;

    /** AI 标题生成时间；{@code null} 表示未生成过。 */
    private LocalDateTime titleGeneratedAt;

    private Integer status;

    private String latestRequestId;

    private String latestQueryText;

    private String latestSummaryText;

    private Integer runCount;

    private Integer finishedRunCount;

    private Integer failedRunCount;

    private LocalDateTime startedAt;

    private LocalDateTime lastActiveAt;

    /** 用户置顶时间；null 表示未置顶。只由置顶接口写入，upsert 不覆盖。 */
    private LocalDateTime pinnedAt;

    /**
     * 会话当前目录指针：相对用户 Home 的逻辑 POSIX 路径（如 {@code workspace}、
     * {@code workspace/projects/demo}）；{@code null} 表示未设置，装配时默认
     * {@code workspace}，子会话继承父/root 会话。只由专用 update 写入，upsert 不覆盖；
     * 主查询不读此列（迁移未执行时不拖垮会话查询），经专用容错查询填充。
     */
    private String cwdRel;

    /**
     * 会话级模型标识；{@code null} 表示用户从未显式选择过。
     * <p>子会话在父 Agent 结束、内存上下文被回收后，靠这一列重建自己的运行时选择。</p>
     */
    private String model;

    /** 是否开启深度思考；{@code null} 表示未显式选择。 */
    private Boolean thinking;

    /** 思考强度（low/medium/high）；{@code null} 表示用默认。 */
    private String thinkingEffort;

    /** 主模式：normal=普通 Agent；cluster=通用协调者。 */
    private String collaborationMode;

    /** 会话首轮冻结的稳定提示词版本与内容。 */
    private String promptVersion;
    private String promptHash;
    private String promptSnapshot;

    private Long eventSeq;

    /**
     * 会话级 committed timeline 排序高水位。
     * <p>与 SSE 的 {@link #eventSeq} 分离，只用于在 Ledger 事务内分配 order_key。</p>
     */
    private Long timelineSeq;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    private Integer deleted;

    /**
     * 绑定所有者。已绑定会话不能被其他用户覆盖。
     */
    public void bindOwner(String userId) {
        if (StringUtils.isBlank(userId)) {
            return;
        }
        if (StringUtils.isNotBlank(this.userId) && !this.userId.equals(userId)) {
            throw new IllegalStateException("会话已绑定其他用户，不能覆盖所有者: sessionId=" + sessionId);
        }
        this.userId = userId;
    }

    /**
     * 重命名会话。空白标题视为无效输入，保持原值。
     * <p>用户改名后来源固定为 {@code custom}，之后自动标题不能再覆盖。</p>
     */
    public void rename(String title) {
        if (StringUtils.isNotBlank(title)) {
            this.title = title;
            this.titleSource = SessionTitleSource.CUSTOM.code();
        }
    }

    /**
     * 记录一次新的 run 开始：runCount 自增，并刷新最新活动信息。
     */
    public void startRun(String requestId, String queryText, LocalDateTime now) {
        int runs = normalizeCount(this.runCount) + 1;
        int finished = normalizeCount(this.finishedRunCount);
        int failed = normalizeCount(this.failedRunCount);
        validateInvariants(runs, finished, failed);
        this.runCount = runs;
        this.finishedRunCount = finished;
        this.failedRunCount = failed;
        this.latestRequestId = requestId;
        this.latestQueryText = queryText;
        this.status = ExecutionLedgerConstants.STATUS_RUNNING;
        if (this.startedAt == null) {
            this.startedAt = now;
        }
        this.lastActiveAt = now;
    }

    /**
     * 记录一次 run 结束：finishedRunCount 自增，并刷新终态与最新摘要。
     */
    public void finishRun(Integer status, String summary, LocalDateTime now) {
        int runs = normalizeCount(this.runCount);
        int finished = normalizeCount(this.finishedRunCount) + 1;
        int failed = normalizeCount(this.failedRunCount);
        validateInvariants(runs, finished, failed);
        this.runCount = runs;
        this.finishedRunCount = finished;
        this.failedRunCount = failed;
        this.status = status;
        if (summary != null) {
            this.latestSummaryText = summary;
        }
        this.lastActiveAt = now;
    }

    /**
     * 记录一次失败 run。必须在对应 run 已计入 finishedRunCount 之后调用，否则违反不变量。
     */
    public void recordFailedRun(LocalDateTime now) {
        int runs = normalizeCount(this.runCount);
        int finished = normalizeCount(this.finishedRunCount);
        int failed = normalizeCount(this.failedRunCount) + 1;
        validateInvariants(runs, finished, failed);
        this.runCount = runs;
        this.finishedRunCount = finished;
        this.failedRunCount = failed;
        this.lastActiveAt = now;
    }

    /**
     * 校验会话计数不变量。任何一次状态转移后都必须成立。
     */
    public void assertInvariants() {
        validateInvariants(
                normalizeCount(this.runCount),
                normalizeCount(this.finishedRunCount),
                normalizeCount(this.failedRunCount)
        );
    }

    private void validateInvariants(int runs, int finished, int failed) {
        if (runs < 0) {
            throw new IllegalStateException("runCount 不得为负数: " + runs);
        }
        if (finished < 0) {
            throw new IllegalStateException("finishedRunCount 不得为负数: " + finished);
        }
        if (failed < 0) {
            throw new IllegalStateException("failedRunCount 不得为负数: " + failed);
        }
        if (finished > runs) {
            throw new IllegalStateException("finishedRunCount 不得超过 runCount: finished=" + finished + ", runs=" + runs);
        }
        if (failed > finished) {
            throw new IllegalStateException("failedRunCount 不得超过 finishedRunCount: failed=" + failed + ", finished=" + finished);
        }
    }

    private int normalizeCount(Integer value) {
        return value == null ? 0 : value;
    }
}
