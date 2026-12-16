package org.wwz.ai.domain.agent.runtime.subagent;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.enums.AgentType;
import org.wwz.ai.domain.agent.runtime.printer.Printer;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 子 Agent 隔离流不可用、回退到父流时的最小时间线隔离包装。
 *
 * <p>只给文件事件补 {@code workspaceOnly} 标记，避免子 Agent 文件卡混入父时间线；
 * 不再向根会话发布任何文件失效消息，文件树和预览由文件系统 watcher 负责。</p>
 */
public final class WorkspaceOnlyPrinter implements Printer {

    public static final String WORKSPACE_ONLY_KEY = "workspaceOnly";

    private final Printer delegatePrinter;
    private final Map<String, Object> workspaceIdentity;

    private WorkspaceOnlyPrinter(Printer delegatePrinter,
                                 Map<String, Object> workspaceIdentity) {
        this.delegatePrinter = delegatePrinter;
        this.workspaceIdentity = workspaceIdentity;
    }

    public static Printer wrap(Printer delegatePrinter,
                               String rootSessionId,
                               String childSessionId,
                               String childRequestId,
                               String parentToolUseId,
                               String subAgentId,
                               String subAgentType) {
        if (delegatePrinter == null) {
            return null;
        }
        Map<String, Object> identity = new LinkedHashMap<>();
        putIfNotBlank(identity, "rootSessionId", rootSessionId);
        putIfNotBlank(identity, "producerSessionId", childSessionId);
        putIfNotBlank(identity, "childSessionId", childSessionId);
        putIfNotBlank(identity, "childRequestId", childRequestId);
        putIfNotBlank(identity, "parentToolUseId", parentToolUseId);
        putIfNotBlank(identity, SubAgentPrinter.KEY_SUB_AGENT_ID, subAgentId);
        putIfNotBlank(identity, SubAgentPrinter.KEY_SUB_AGENT_TYPE, subAgentType);
        identity.put(WORKSPACE_ONLY_KEY, Boolean.TRUE);
        return new WorkspaceOnlyPrinter(delegatePrinter, identity);
    }

    @Override
    public void send(String messageId,
                     String messageType,
                     Object message,
                     String digitalEmployee,
                     Boolean isFinal) {
        send(messageId, messageType, message, null, digitalEmployee, isFinal);
    }

    @Override
    public void send(String messageId,
                     String messageType,
                     Object message,
                     Map<String, Object> extraResultMap,
                     String digitalEmployee,
                     Boolean isFinal) {
        if (isFileEvent(messageType, message)) {
            delegatePrinter.send(
                    messageId,
                    messageType,
                    enrich(message),
                    enrichExtra(extraResultMap),
                    null,
                    Boolean.TRUE
            );
            return;
        }
        delegatePrinter.send(
                messageId, messageType, message, extraResultMap, digitalEmployee, isFinal);
    }

    @Override
    public void close() {
        // 父流不能由子 Agent 关闭。
    }

    @Override
    public void updateAgentType(AgentType agentType) {
        delegatePrinter.updateAgentType(agentType);
    }

    private static boolean isFileEvent(String messageType, Object message) {
        return "file".equals(messageType) && message instanceof Map<?, ?>;
    }

    private Map<String, Object> enrich(Object source) {
        if (!(source instanceof Map<?, ?> map)) {
            return null;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        map.forEach((key, value) -> {
            if (key != null) {
                payload.put(String.valueOf(key), value);
            }
        });
        payload.put("messageType", "file");
        payload.putAll(workspaceIdentity);
        return payload;
    }

    private Map<String, Object> enrichExtra(Map<String, Object> extraResultMap) {
        Map<String, Object> extra = extraResultMap == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(extraResultMap);
        extra.putAll(workspaceIdentity);
        return extra;
    }

    private static void putIfNotBlank(Map<String, Object> target, String key, String value) {
        if (StringUtils.isNotBlank(value)) {
            target.put(key, value);
        }
    }
}
