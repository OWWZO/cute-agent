package org.wwz.ai.trigger.http.agent.mapper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.trigger.http.agent.vo.AskUserPendingRespVO;
import org.wwz.ai.trigger.http.agent.vo.DesktopControlPendingRespVO;
import org.wwz.ai.trigger.http.agent.vo.PlanApprovalPendingRespVO;
import org.wwz.ai.trigger.http.agent.vo.SessionTasksRespVO;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * HITL pending / Todo 快照 Map 投影 → DTO 的边界映射：
 * 已知字段保留、未知键剥离、null 字段不上 wire、空输入给空壳。
 */
public class HitlPendingRespMapperTest {

    private final HitlPendingRespMapper mapper = new HitlPendingRespMapper();
    private final ObjectMapper json = new ObjectMapper();

    @Test
    public void askUserKeepsKnownFieldsAndStripsUnknownKeys() throws Exception {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("messageType", "ask_user_question");
        source.put("questionId", "q-1");
        source.put("sessionId", "s-1");
        source.put("status", "pending");
        source.put("persistenceStatus", "PENDING");
        source.put("questions", List.of(Map.of("question", "选哪个？")));
        source.put("resumeRequestId", null);
        source.put("futureField", "drop-me");

        AskUserPendingRespVO vo = mapper.askUser(source);

        Assert.assertEquals("q-1", vo.getQuestionId());
        Assert.assertEquals("pending", vo.getStatus());
        Assert.assertEquals(1, vo.getQuestions().size());
        JsonNode wire = json.valueToTree(vo);
        Assert.assertFalse("未知键剥离", wire.has("futureField"));
        Assert.assertFalse("null 字段省略", wire.has("resumeRequestId"));
        Assert.assertEquals("ask_user_question", wire.get("messageType").asText());
    }

    @Test
    public void desktopAndPlanApprovalMapTypedFields() {
        DesktopControlPendingRespVO desktop = mapper.desktopControl(Map.of(
                "messageType", "desktop_control",
                "controlId", "c-1",
                "holdUntil", 123.5,
                "status", "pending"));
        Assert.assertEquals("c-1", desktop.getControlId());
        Assert.assertEquals(Double.valueOf(123.5), desktop.getHoldUntil());

        PlanApprovalPendingRespVO plan = mapper.planApproval(Map.of(
                "messageType", "plan_approval",
                "approvalId", "a-1",
                "approved", true,
                "editedPlanContent", "改后计划",
                "status", "decided"));
        Assert.assertEquals(Boolean.TRUE, plan.getApproved());
        Assert.assertEquals("改后计划", plan.getEditedPlanContent());
    }

    @Test
    public void sessionTasksMapsCountsAndItems() {
        SessionTasksRespVO vo = mapper.sessionTasks(Map.of(
                "listId", "list-1",
                "tasks", List.of(Map.of(
                        "id", "1",
                        "subject", "写代码",
                        "status", "in_progress")),
                "total", 1,
                "pending", 0L,
                "inProgress", 1L,
                "completed", 0L));
        Assert.assertEquals("list-1", vo.getListId());
        Assert.assertEquals(Integer.valueOf(1), vo.getTotal());
        Assert.assertEquals(Long.valueOf(1L), vo.getInProgress());
        Assert.assertEquals("写代码", vo.getTasks().get(0).getSubject());
    }

    @Test
    public void emptyInputsReturnEmptyShells() {
        Assert.assertTrue(mapper.askUserList(null).isEmpty());
        Assert.assertTrue(mapper.desktopControlList(null).isEmpty());
        Assert.assertTrue(mapper.planApprovalList(null).isEmpty());
        SessionTasksRespVO empty = mapper.sessionTasks(Map.of());
        Assert.assertTrue(empty.getTasks().isEmpty());
        Assert.assertEquals(Integer.valueOf(0), empty.getTotal());
        Assert.assertEquals(Long.valueOf(0L), empty.getPending());
    }
}
