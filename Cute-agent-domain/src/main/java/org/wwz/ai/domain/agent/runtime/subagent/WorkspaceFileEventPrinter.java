package org.wwz.ai.domain.agent.runtime.subagent;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.adapter.port.WorkspaceFileUiEventPort;
import org.wwz.ai.domain.agent.runtime.enums.AgentType;
import org.wwz.ai.domain.agent.runtime.printer.Printer;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 子 Agent 的 workspace 文件事件出口。
 *
 * <p>{@code file} 事件有两个去处：</p>
 * <ul>
 *   <li>子 Agent 自己的投影流（隔离模式）或父流（透传回退模式），保持原有时间线行为；</li>
 *   <li>根会话文件事件总线，让左侧文件列表不依赖父 run 是否仍在观察。</li>
 * </ul>
 *
 * <p>父 run 流不再作为文件事件的跨会话中继：后台子 Agent 的父 run 已经收尾，
 * 嵌套子 Agent 的父流也不是根会话流。</p>
 */
public final class WorkspaceFileEventPrinter implements Printer {

    public static final String FILE_MESSAGE_TYPE = "file";
    public static final String WORKSPACE_ONLY_KEY = "workspaceOnly";

    private final Printer delegatePrinter;
    private final WorkspaceFileUiEventPort fileEventPort;
    private final String rootSessionId;
    private final Map<String, Object> workspaceIdentity;
    private final boolean enrichDelegateFileEvents;

    public WorkspaceFileEventPrinter(Printer delegatePrinter,
                                     WorkspaceFileUiEventPort fileEventPort,
                                     String rootSessionId,
                                     String childSessionId,
                                     String childRequestId,
                                     String parentToolUseId,
                                     String subAgentId,
                                     String subAgentType,
                                     boolean enrichDelegateFileEvents) {
        this.delegatePrinter = delegatePrinter;
        this.fileEventPort = fileEventPort;
        this.rootSessionId = rootSessionId;
        this.enrichDelegateFileEvents = enrichDelegateFileEvents;
        this.workspaceIdentity = new LinkedHashMap<>();
        putIfNotBlank(workspaceIdentity, "rootSessionId", rootSessionId);
        putIfNotBlank(workspaceIdentity, "producerSessionId", childSessionId);
        putIfNotBlank(workspaceIdentity, "childSessionId", childSessionId);
        putIfNotBlank(workspaceIdentity, "childRequestId", childRequestId);
        putIfNotBlank(workspaceIdentity, "parentToolUseId", parentToolUseId);
        putIfNotBlank(workspaceIdentity, SubAgentPrinter.KEY_SUB_AGENT_ID, subAgentId);
        putIfNotBlank(workspaceIdentity, SubAgentPrinter.KEY_SUB_AGENT_TYPE, subAgentType);
        workspaceIdentity.put(WORKSPACE_ONLY_KEY, Boolean.TRUE);
    }

    /**
     * @param delegatePrinter          子会话流；透传回退模式下是父流 Printer
     * @param fileEventPort            根会话文件事件总线；null 时只保留原有流行为
     * @param enrichDelegateFileEvents delegate 是父流时为 true，文件事件需打 workspaceOnly，
     *                                 避免子 Agent 产物混进主时间线；隔离子会话流为 false
     */
    public static Printer wrap(Printer delegatePrinter,
                               WorkspaceFileUiEventPort fileEventPort,
                               String rootSessionId,
                               String childSessionId,
                               String childRequestId,
                               String parentToolUseId,
                               String subAgentId,
                               String subAgentType,
                               boolean enrichDelegateFileEvents) {
        if (delegatePrinter == null) {
            return null;
        }
        if (fileEventPort == null && !enrichDelegateFileEvents) {
            return delegatePrinter;
        }
        return new WorkspaceFileEventPrinter(
                delegatePrinter,
                fileEventPort,
                rootSessionId,
                childSessionId,
                childRequestId,
                parentToolUseId,
                subAgentId,
                subAgentType,
                enrichDelegateFileEvents
        );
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
        boolean fileEvent = isFileEvent(messageType, message);
        if (delegatePrinter != null) {
            if (fileEvent && enrichDelegateFileEvents) {
                delegatePrinter.send(
                        messageId,
                        messageType,
                        enrich(message),
                        enrichExtra(extraResultMap),
                        null,
                        Boolean.TRUE
                );
            } else {
                delegatePrinter.send(messageId, messageType, message, extraResultMap, digitalEmployee, isFinal);
            }
        }
        if (fileEvent && fileEventPort != null) {
            fileEventPort.publish(rootSessionId, enrich(message));
        }
    }

    @Override
    public void close() {
        // 子会话流由 SubAgentRunner 拥有并关闭；父流不能由子 Agent 关闭。
    }

    @Override
    public void updateAgentType(AgentType agentType) {
        if (delegatePrinter != null) {
            delegatePrinter.updateAgentType(agentType);
        }
    }

    private static boolean isFileEvent(String messageType, Object message) {
        return FILE_MESSAGE_TYPE.equals(messageType) && message instanceof Map<?, ?>;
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
        payload.put("messageType", FILE_MESSAGE_TYPE);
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
