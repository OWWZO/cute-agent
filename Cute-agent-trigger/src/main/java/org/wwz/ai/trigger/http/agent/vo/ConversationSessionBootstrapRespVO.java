package org.wwz.ai.trigger.http.agent.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * 会话切换 bootstrap 聚合响应。
 * <p>
 * 一次返回恢复会话所需的全部数据（detail + files + Todo + 三类 HITL pending）。
 * 展示正文由 canonical 行流单独加载，bootstrap 不内联 run 回放。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConversationSessionBootstrapRespVO {

    private ConversationHistoryPageRespVO detail;

    private List<ArtifactReferenceRespVO> files;

    private List<Map<String, Object>> askUser;

    private List<Map<String, Object>> desktopControl;

    private List<Map<String, Object>> planApproval;

    /** 会话当前 Todo 快照；与实时 session_tasks 使用同一结构。 */
    private Map<String, Object> sessionTasks;

}
