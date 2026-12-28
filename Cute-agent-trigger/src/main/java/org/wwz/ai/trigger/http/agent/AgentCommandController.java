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
import org.wwz.ai.trigger.http.agent.vo.CommandReconcileItemRespVO;
import org.wwz.ai.types.agent.user.UserRequestContext;
import org.wwz.ai.types.enums.ResponseCode;

import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.List;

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
    public Response<List<CommandReconcileItemRespVO>> reconcile(
            @RequestParam("sessionId") String sessionId,
            @RequestParam("commandIds") String commandIds) {
        try {
            String userId = UserRequestContext.requireUserId();
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
            List<CommandReconcileItemRespVO> data = new ArrayList<>();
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
                CommandReconcileItemRespVO.CommandReconcileItemRespVOBuilder item =
                        CommandReconcileItemRespVO.builder()
                                .commandId(commandId)
                                .accepted(run != null || activeMatch);
                if (run != null) {
                    item.requestId(run.getRequestId())
                            .status(run.getStatus());
                } else if (activeMatch) {
                    item.requestId(active.getRequestId());
                }
                data.add(item.build());
            }
            return Response.<List<CommandReconcileItemRespVO>>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(data)
                    .build();
        } catch (Exception e) {
            return Response.<List<CommandReconcileItemRespVO>>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(e.getMessage())
                    .build();
        }
    }
}
