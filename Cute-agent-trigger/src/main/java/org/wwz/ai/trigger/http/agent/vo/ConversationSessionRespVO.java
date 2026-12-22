package org.wwz.ai.trigger.http.agent.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 近期会话摘要返回对象。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConversationSessionRespVO {

    private String sessionId;

    private String title;

    /** 标题来源：default / first_input / generated / delegated / custom。 */
    private String titleSource;

    private String status;

    /** 最近一轮 run 的错误码；会话树用它区分 SERVER_RESTART / USER_STOP 等终态原因。 */
    private String latestErrorCode;

    /** 最近一轮 LLM invocation 的失败阶段；用于区分未出首 token 和流中断。 */
    private String latestFailureStage;

    /** 会话类型：conversation / subagent。会话树据此区分根与子节点。 */
    private String sessionKind;

    /** 父会话 ID；根会话为 null。前端按它挂子节点。 */
    private String parentSessionId;

    /** 根会话 ID；根会话指向自己。 */
    private String rootSessionId;

    /** 子智能体类型；{@code null} 表示未记录。 */
    private String subAgentType;

    /** 该会话下的子会话数量；侧栏据此决定是否展示展开入口。 */
    private Integer subSessionCount;

    /** 所属 IM 渠道绑定；{@code null} 表示 Web UI 原生会话。 */
    private Long bindingId;

    /** 渠道会话形态：C2C / GROUP；非渠道会话为 {@code null}。 */
    private String channelChatType;

    /** 匿名访客短码（如「访客 a1b2」）；非渠道会话为 {@code null}。 */
    private String visitorLabel;

    private String latestQueryText;

    private Integer runCount;

    private Integer finishedRunCount;

    private Integer failedRunCount;

    private LocalDateTime startedAt;

    private LocalDateTime lastActiveAt;

    /** 置顶时间；未置顶为 null。侧栏据此分组与切换菜单文案。 */
    private LocalDateTime pinnedAt;
}
