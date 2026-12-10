package org.wwz.ai.trigger.http.agent;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.types.agent.user.UserRequestContext;
import org.wwz.ai.types.enums.ResponseCode;

import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 命令对账读面：ACK 丢失后，客户端用自己保存的 commandId 询问服务端
 * 是否已经接受、对应的 requestId 是什么。只读 Execution Ledger，不触发执行。
 */
@Slf4j
@RestController
@RequestMapping("/api/agent/commands")
public class AgentCommandController {

    @Resource
    private IExecutionLedgerReadRepository executionLedgerReadRepository;

    @Resource
    private ConversationSessionAuthorizationService conversationSessionAuthorizationService;

    @Resource
    private ActiveAgentRunRegistry activeAgentRunRegistry;

    @GetMapping
    public Response<List<Map<String, Object>>> reconcile(
            @RequestParam("sessionId") String sessionId,
            @RequestParam("commandIds") String commandIds) {
        try {
            String userId = UserRequestContext.requireUserId();
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
            List<Map<String, Object>> data = new ArrayList<>();
            for (String raw : StringUtils.defaultString(commandIds).split(",")) {
                String commandId = StringUtils.trimToNull(raw);
                if (commandId == null) {
                    continue;
                }
                DialogueRun run = executionLedgerReadRepository
                        .queryRunByClientCommandId(sessionId, commandId);
                ActiveAgentRunRegistry.ActiveRun active =
                        activeAgentRunRegistry.findBySessionId(sessionId).orElse(null);
                boolean activeMatch = active != null
                        && commandId.equals(active.getCommandId());
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("commandId", commandId);
                item.put("accepted", run != null || activeMatch);
                if (run != null) {
                    item.put("requestId", run.getRequestId());
                    item.put("status", run.getStatus());
                } else if (activeMatch) {
                    item.put("requestId", active.getRequestId());
                }
                data.add(item);
            }
            return Response.<List<Map<String, Object>>>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(data)
                    .build();
        } catch (Exception e) {
            return Response.<List<Map<String, Object>>>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(e.getMessage())
                    .build();
        }
    }
}
