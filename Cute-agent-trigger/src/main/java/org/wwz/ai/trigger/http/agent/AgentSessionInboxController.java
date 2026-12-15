package org.wwz.ai.trigger.http.agent;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.application.agent.authorization.SessionOwnershipDeniedException;
import org.wwz.ai.application.agent.run.SessionInboxQueueApplicationService;
import org.wwz.ai.application.agent.conversation.ConversationRewindApplicationService;
import org.wwz.ai.types.agent.user.UserRequestContext;
import org.wwz.ai.types.enums.ResponseCode;

import java.util.Map;

/**
 * 会话 Inbox 队列写入口：取消排队消息 / 继续被暂停的消息。
 */
@Slf4j
@RestController
@RequestMapping("/api/agent/sessions")
public class AgentSessionInboxController {

    @Resource
    private ConversationSessionAuthorizationService conversationSessionAuthorizationService;

    @Resource
    private SessionInboxQueueApplicationService sessionInboxQueueApplicationService;

    @Resource
    private ConversationRewindApplicationService conversationRewindApplicationService;

    /**
     * 撤销最后一轮：服务端软删除时间线与 run，并重算会话汇总。
     * 成功后由客户端重新拉取快照，不做本地删列表。
     */
    @PostMapping("/{sessionId}/rewind")
    public Response<Map<String, Object>> rewind(
            @PathVariable("sessionId") String sessionId,
            @RequestBody(required = false) Map<String, Object> body) {
        try {
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(
                    UserRequestContext.requireUserId(), sessionId);
            Object rawRequestId = body == null ? null : body.get("requestId");
            String requestId = rawRequestId == null ? null : String.valueOf(rawRequestId);
            return success(conversationRewindApplicationService.rewindLastTurn(
                    sessionId, requestId));
        } catch (SessionOwnershipDeniedException e) {
            return forbidden(e.getMessage());
        } catch (Exception e) {
            return error(e.getMessage());
        }
    }

    @PostMapping("/{sessionId}/inbox/{itemId}/cancel")
    public Response<Map<String, Object>> cancel(
            @PathVariable("sessionId") String sessionId,
            @PathVariable("itemId") long itemId) {
        try {
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(
                    UserRequestContext.requireUserId(), sessionId);
            return success(sessionInboxQueueApplicationService.cancel(sessionId, itemId));
        } catch (SessionOwnershipDeniedException e) {
            return forbidden(e.getMessage());
        } catch (Exception e) {
            return error(e.getMessage());
        }
    }

    @PostMapping("/{sessionId}/inbox/resume")
    public Response<Map<String, Object>> resume(
            @PathVariable("sessionId") String sessionId) {
        try {
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(
                    UserRequestContext.requireUserId(), sessionId);
            return success(sessionInboxQueueApplicationService.resume(sessionId));
        } catch (SessionOwnershipDeniedException e) {
            return forbidden(e.getMessage());
        } catch (Exception e) {
            return error(e.getMessage());
        }
    }

    @PostMapping("/{sessionId}/inbox/{itemId}/edit")
    public Response<Map<String, Object>> edit(
            @PathVariable("sessionId") String sessionId,
            @PathVariable("itemId") long itemId) {
        try {
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(
                    UserRequestContext.requireUserId(), sessionId);
            return success(sessionInboxQueueApplicationService.edit(sessionId, itemId));
        } catch (SessionOwnershipDeniedException e) {
            return forbidden(e.getMessage());
        } catch (Exception e) {
            return error(e.getMessage());
        }
    }

    @PostMapping("/{sessionId}/inbox/{itemId}/retry")
    public Response<Map<String, Object>> retry(
            @PathVariable("sessionId") String sessionId,
            @PathVariable("itemId") long itemId) {
        try {
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(
                    UserRequestContext.requireUserId(), sessionId);
            return success(sessionInboxQueueApplicationService.retry(sessionId, itemId));
        } catch (SessionOwnershipDeniedException e) {
            return forbidden(e.getMessage());
        } catch (Exception e) {
            return error(e.getMessage());
        }
    }

    private static Response<Map<String, Object>> success(Map<String, Object> data) {
        return Response.<Map<String, Object>>builder()
                .code(ResponseCode.SUCCESS.getCode())
                .info(ResponseCode.SUCCESS.getInfo())
                .data(data)
                .build();
    }

    private static Response<Map<String, Object>> forbidden(String message) {
        return Response.<Map<String, Object>>builder()
                .code(ResponseCode.FORBIDDEN.getCode())
                .info(message)
                .build();
    }

    private static Response<Map<String, Object>> error(String message) {
        return Response.<Map<String, Object>>builder()
                .code(ResponseCode.UN_ERROR.getCode())
                .info(message)
                .build();
    }
}
