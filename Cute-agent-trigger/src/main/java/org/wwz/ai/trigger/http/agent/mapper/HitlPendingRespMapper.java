package org.wwz.ai.trigger.http.agent.mapper;

import org.springframework.stereotype.Component;
import org.wwz.ai.trigger.http.agent.vo.AskUserPendingRespVO;
import org.wwz.ai.trigger.http.agent.vo.DesktopControlPendingRespVO;
import org.wwz.ai.trigger.http.agent.vo.PlanApprovalPendingRespVO;
import org.wwz.ai.trigger.http.agent.vo.SessionTasksRespVO;

import java.util.List;
import java.util.Map;

/**
 * HITL pending 与 Todo 快照的 Map 投影 → 类型化响应 DTO 的边界映射。
 *
 * <p>应用层 listPending 仍返回与 SSE 观察载荷共用的 Map 投影
 * （toClientPayload），REST 出口在这里收口成 DTO：未知键剥离、
 * 类型不对的字段降为 null，不让自由 Map 直接上 wire。</p>
 */
@Component
public class HitlPendingRespMapper {

    public List<AskUserPendingRespVO> askUserList(List<Map<String, Object>> pending) {
        if (pending == null) {
            return List.of();
        }
        return pending.stream().map(this::askUser).toList();
    }

    public List<DesktopControlPendingRespVO> desktopControlList(List<Map<String, Object>> pending) {
        if (pending == null) {
            return List.of();
        }
        return pending.stream().map(this::desktopControl).toList();
    }

    public List<PlanApprovalPendingRespVO> planApprovalList(List<Map<String, Object>> pending) {
        if (pending == null) {
            return List.of();
        }
        return pending.stream().map(this::planApproval).toList();
    }

    public AskUserPendingRespVO askUser(Map<String, Object> source) {
        Map<String, Object> map = source == null ? Map.of() : source;
        return AskUserPendingRespVO.builder()
                .messageType(text(map, "messageType"))
                .questionId(text(map, "questionId"))
                .sessionId(text(map, "sessionId"))
                .requestId(text(map, "requestId"))
                .toolCallId(text(map, "toolCallId"))
                .status(text(map, "status"))
                .persistenceStatus(text(map, "persistenceStatus"))
                .questions(mapList(map.get("questions")))
                .answers(stringMap(map.get("answers")))
                .expiresAt(text(map, "expiresAt"))
                .resumeRequestId(text(map, "resumeRequestId"))
                .sourceType(text(map, "sourceType"))
                .mcpId(text(map, "mcpId"))
                .toolName(text(map, "toolName"))
                .build();
    }

    public DesktopControlPendingRespVO desktopControl(Map<String, Object> source) {
        Map<String, Object> map = source == null ? Map.of() : source;
        return DesktopControlPendingRespVO.builder()
                .messageType(text(map, "messageType"))
                .controlId(text(map, "controlId"))
                .sessionId(text(map, "sessionId"))
                .requestId(text(map, "requestId"))
                .toolCallId(text(map, "toolCallId"))
                .reason(text(map, "reason"))
                .streamUrl(text(map, "streamUrl"))
                .holdUntil(number(map.get("holdUntil")))
                .status(text(map, "status"))
                .persistenceStatus(text(map, "persistenceStatus"))
                .resumeRequestId(text(map, "resumeRequestId"))
                .build();
    }

    public PlanApprovalPendingRespVO planApproval(Map<String, Object> source) {
        Map<String, Object> map = source == null ? Map.of() : source;
        return PlanApprovalPendingRespVO.builder()
                .messageType(text(map, "messageType"))
                .approvalId(text(map, "approvalId"))
                .sessionId(text(map, "sessionId"))
                .requestId(text(map, "requestId"))
                .toolCallId(text(map, "toolCallId"))
                .planContent(text(map, "planContent"))
                .planFilePath(text(map, "planFilePath"))
                .status(text(map, "status"))
                .persistenceStatus(text(map, "persistenceStatus"))
                .expiresAt(text(map, "expiresAt"))
                .resumeRequestId(text(map, "resumeRequestId"))
                .approved(bool(map.get("approved")))
                .feedback(text(map, "feedback"))
                .editedPlanContent(text(map, "editedPlanContent"))
                .build();
    }

    public SessionTasksRespVO sessionTasks(Map<String, Object> source) {
        Map<String, Object> map = source == null ? Map.of() : source;
        List<SessionTasksRespVO.SessionTaskItemRespVO> tasks = mapList(map.get("tasks")) == null
                ? List.of()
                : mapList(map.get("tasks")).stream()
                        .map(item -> SessionTasksRespVO.SessionTaskItemRespVO.builder()
                                .id(text(item, "id"))
                                .subject(text(item, "subject"))
                                .status(text(item, "status"))
                                .description(text(item, "description"))
                                .activeForm(text(item, "activeForm"))
                                .build())
                        .toList();
        return SessionTasksRespVO.builder()
                .listId(text(map, "listId"))
                .tasks(tasks)
                .total(intValue(map.get("total"), tasks.size()))
                .pending(longValue(map.get("pending")))
                .inProgress(longValue(map.get("inProgress")))
                .completed(longValue(map.get("completed")))
                .build();
    }

    private static String text(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static Boolean bool(Object value) {
        return value instanceof Boolean bool ? bool : null;
    }

    private static Double number(Object value) {
        return value instanceof Number number ? number.doubleValue() : null;
    }

    private static Integer intValue(Object value, int fallback) {
        return value instanceof Number number ? number.intValue() : fallback;
    }

    private static Long longValue(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> mapList(Object value) {
        if (!(value instanceof List<?> list)) {
            return null;
        }
        return list.stream()
                .filter(item -> item instanceof Map)
                .map(item -> (Map<String, Object>) item)
                .toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> stringMap(Object value) {
        return value instanceof Map ? (Map<String, String>) value : null;
    }
}
