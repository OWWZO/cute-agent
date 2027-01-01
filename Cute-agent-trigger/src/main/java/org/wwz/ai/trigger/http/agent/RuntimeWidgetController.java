package org.wwz.ai.trigger.http.agent;

import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.application.agent.widget.RuntimeWidgetApplicationService;
import org.wwz.ai.domain.agent.widget.RuntimeWidget;
import org.wwz.ai.types.agent.user.UserRequestContext;
import org.wwz.ai.types.enums.ResponseCode;

import java.util.List;

/**
 * widget 状态读写入口（spec 034 第 5 批）：与 rows 同属会话读面，
 * owner 由登录态决定，他人 widget 不可见。
 */
@RestController
@RequestMapping("/api/agent/conversation")
public class RuntimeWidgetController {

    @Resource
    private ConversationSessionAuthorizationService conversationSessionAuthorizationService;

    @Resource
    private RuntimeWidgetApplicationService runtimeWidgetApplicationService;

    @GetMapping("/sessions/{sessionId}/widgets")
    public Response<List<RuntimeWidget>> list(@PathVariable("sessionId") String sessionId) {
        try {
            String userId = UserRequestContext.requireUserId();
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
            return Response.<List<RuntimeWidget>>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(runtimeWidgetApplicationService.list(userId, sessionId))
                    .build();
        } catch (Exception e) {
            return Response.<List<RuntimeWidget>>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(e.getMessage())
                    .build();
        }
    }

    @PutMapping("/sessions/{sessionId}/widgets/{widgetId}")
    public Response<RuntimeWidget> upsert(@PathVariable("sessionId") String sessionId,
                                          @PathVariable("widgetId") String widgetId,
                                          @RequestBody UpsertWidgetRequest request) {
        try {
            String userId = UserRequestContext.requireUserId();
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
            RuntimeWidget widget = runtimeWidgetApplicationService.upsert(
                    userId, sessionId, widgetId,
                    request == null ? null : request.getMessageId(),
                    request == null ? null : request.getKind(),
                    request == null ? null : request.getDataJson(),
                    request == null ? null : request.getStateJson(),
                    request == null || request.getExpectedVersion() == null
                            ? 0 : request.getExpectedVersion());
            return Response.<RuntimeWidget>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(widget)
                    .build();
        } catch (Exception e) {
            return Response.<RuntimeWidget>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(e.getMessage())
                    .build();
        }
    }

    @Data
    public static class UpsertWidgetRequest {
        private String messageId;
        private String kind;
        private String dataJson;
        private String stateJson;
        private Integer expectedVersion;
    }
}
