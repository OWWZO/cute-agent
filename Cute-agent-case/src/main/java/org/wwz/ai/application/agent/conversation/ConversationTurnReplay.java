package org.wwz.ai.application.agent.conversation;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;

import java.util.List;

/**
 * 单轮只读展示回放树。
 *
 * <p>只携带已有 canonical 行与其归约快照，不承载执行命令，也不触发任何
 * 模型或工具调用。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConversationTurnReplay {

    private String protocolVersion;
    private String sessionId;
    private String turnId;
    private String requestId;
    private ConversationSnapshot root;
    @Builder.Default
    private List<SubSession> subSessions = List.of();
    private Meta meta;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SubSession {

        private String childSessionId;
        private String childRequestId;
        private String parentToolCallId;
        private String subAgentType;
        private String description;
        private ConversationRowStatus status;
        private ConversationSnapshot snapshot;
        @Builder.Default
        private List<SubSession> subSessions = List.of();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Meta {

        private boolean truncated;
        @Builder.Default
        private List<String> omittedSubSessionIds = List.of();
        @Builder.Default
        private List<String> missingSubSessionIds = List.of();
    }
}
