package org.wwz.ai.trigger.http.agent.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 会话 Todo 快照响应（bootstrap 的 sessionTasks，与实时 session_tasks 同结构）。
 * 字段集与 SessionTaskListStore.toClientSnapshot 一致；
 * 无任务时下发空 tasks 与零计数（此前 Map 版下发空对象 {}）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class SessionTasksRespVO {

    private String listId;

    private List<SessionTaskItemRespVO> tasks;

    private Integer total;

    private Long pending;

    private Long inProgress;

    private Long completed;

    /** 单条 Todo（与 SessionTaskItem.toDetailMap 字段一致）。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class SessionTaskItemRespVO {

        private String id;

        private String subject;

        private String status;

        private String description;

        private String activeForm;
    }
}
