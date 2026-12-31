package org.wwz.ai.trigger.http.agent.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 会话切换 bootstrap 聚合响应。
 * <p>
 * 一次返回恢复会话所需的全部数据（detail + files + Todo + 三类 HITL pending）。
 * 展示正文由 canonical 行流单独加载，bootstrap 不内联 run 回放。
 * 三类 pending 与 sessionTasks 均为类型化 DTO，不再下发自由 Map。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConversationSessionBootstrapRespVO {

    private ConversationHistoryPageRespVO detail;

    private List<ArtifactReferenceRespVO> files;

    private List<AskUserPendingRespVO> askUser;

    private List<DesktopControlPendingRespVO> desktopControl;

    private List<PlanApprovalPendingRespVO> planApproval;

    /** 会话当前 Todo 快照；与实时 session_tasks 使用同一结构。 */
    private SessionTasksRespVO sessionTasks;

    /** 上下文恢复投影（spec 034 第 2 批）：装配 seq 与生效压缩检查点。 */
    private ContextResumeRespVO contextResume;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ContextResumeRespVO {
        private Long currentContextSeq;
        private String activeCompactionId;
        private Long lastEventSeq;
    }

}
