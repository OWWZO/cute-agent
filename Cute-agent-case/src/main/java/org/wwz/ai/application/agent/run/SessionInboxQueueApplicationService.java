package org.wwz.ai.application.agent.run;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskWakePort;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxItem;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPayloads;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 队列写操作：取消尚未投递的消息，或继续被 Stop 暂停的消息。
 *
 * <p>取消只改 Inbox 事实，队列展示由 {@code SessionInboxChangedEvent}
 * 驱动投影刷新，前端不本地增删。</p>
 */
@Slf4j
@Service
public class SessionInboxQueueApplicationService {

    @Autowired(required = false)
    private SessionInboxPort sessionInboxPort;

    @Autowired(required = false)
    private BackgroundTaskWakePort backgroundTaskWakePort;

    public Map<String, Object> cancel(String sessionId, long itemId) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (sessionInboxPort == null || StringUtils.isBlank(sessionId) || itemId <= 0) {
            result.put("accepted", false);
            result.put("message", "消息不存在");
            return result;
        }
        if (sessionInboxPort.cancelPending(sessionId, itemId)) {
            result.put("accepted", true);
            result.put("state", SessionInboxItem.STATE_CANCELLED);
            result.put("message", "已取消排队消息");
            return result;
        }
        SessionInboxItem current = sessionInboxPort.findItem(sessionId, itemId);
        if (current == null) {
            result.put("accepted", false);
            result.put("message", "消息不存在");
            return result;
        }
        result.put("state", current.getState());
        if (SessionInboxItem.STATE_CANCELLED.equals(current.getState())) {
            // 重复取消是幂等成功，不重复写库。
            result.put("accepted", true);
            result.put("message", "消息已取消");
        } else if (SessionInboxItem.STATE_CLAIMED.equals(current.getState())) {
            result.put("accepted", false);
            result.put("message", "正在接入 Agent，无法取消");
        } else if (SessionInboxItem.STATE_DELIVERED.equals(current.getState())) {
            result.put("accepted", false);
            result.put("message", "消息已投递，无法取消");
        } else {
            result.put("accepted", false);
            result.put("message", "当前状态无法取消");
        }
        return result;
    }

    public Map<String, Object> resume(String sessionId) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (sessionInboxPort == null || StringUtils.isBlank(sessionId)) {
            result.put("accepted", false);
            result.put("released", 0);
            result.put("message", "会话队列不可用");
            return result;
        }
        int released = sessionInboxPort.releaseHeldUserMessages(sessionId, null);
        boolean wakeScheduled = false;
        if (released > 0 && backgroundTaskWakePort != null) {
            try {
                wakeScheduled = backgroundTaskWakePort.resumeHeld(sessionId);
            } catch (RuntimeException e) {
                log.warn("resume inbox wake failed sessionId={}", sessionId, e);
            }
        }
        result.put("accepted", true);
        result.put("released", released);
        result.put("wakeScheduled", wakeScheduled);
        result.put("message", released > 0 ? "已继续排队消息" : "没有已暂停的消息");
        return result;
    }

    public Map<String, Object> retry(String sessionId, long itemId) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (sessionInboxPort == null || StringUtils.isBlank(sessionId) || itemId <= 0) {
            result.put("accepted", false);
            result.put("message", "消息不存在");
            return result;
        }
        SessionInboxItem current = sessionInboxPort.findItem(sessionId, itemId);
        if (current == null) {
            result.put("accepted", false);
            result.put("message", "消息不存在");
            return result;
        }
        if (!SessionInboxItem.STATE_FAILED.equals(current.getState())) {
            result.put("accepted", false);
            result.put("state", current.getState());
            result.put("message", "只有投递失败的消息可以重试");
            return result;
        }
        if (!sessionInboxPort.retryFailed(sessionId, itemId)) {
            result.put("accepted", false);
            result.put("state", SessionInboxItem.STATE_FAILED);
            result.put("message", "消息状态已变化，请刷新后重试");
            return result;
        }
        boolean wakeScheduled = false;
        if (backgroundTaskWakePort != null) {
            try {
                wakeScheduled = backgroundTaskWakePort.onInboxChanged(sessionId);
            } catch (RuntimeException e) {
                log.warn("retry inbox wake failed sessionId={} itemId={}", sessionId, itemId, e);
            }
        }
        result.put("accepted", true);
        result.put("state", SessionInboxItem.STATE_PENDING);
        result.put("wakeScheduled", wakeScheduled);
        result.put("message", "已重新排队");
        return result;
    }

    /**
     * 编辑一条尚未投递的用户消息：取消原队列项，并把完整原文交还前端回填输入框。
     *
     * <p>不能直接用展示用的 {@code preview} 回填，它是截断文本；编辑必须读
     * Inbox payload 里的完整 {@code text}，否则用户会静默丢掉后半句。</p>
     */
    public Map<String, Object> edit(String sessionId, long itemId) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (sessionInboxPort == null || StringUtils.isBlank(sessionId) || itemId <= 0) {
            result.put("accepted", false);
            result.put("message", "消息不存在");
            return result;
        }
        SessionInboxItem current = sessionInboxPort.findItem(sessionId, itemId);
        if (current == null) {
            result.put("accepted", false);
            result.put("message", "消息不存在");
            return result;
        }
        if (!SessionInboxItem.STATE_PENDING.equals(current.getState())
                && !SessionInboxItem.STATE_HELD.equals(current.getState())) {
            result.put("accepted", false);
            result.put("state", current.getState());
            result.put("message", SessionInboxItem.STATE_CLAIMED.equals(current.getState())
                    ? "正在接入 Agent，无法编辑"
                    : "当前状态无法编辑");
            return result;
        }
        String text = SessionInboxPayloads.userText(current.getPayloadJson());
        if (StringUtils.isBlank(text)) {
            result.put("accepted", false);
            result.put("message", "消息内容不可用");
            return result;
        }
        if (!sessionInboxPort.cancelPending(sessionId, itemId)) {
            SessionInboxItem latest = sessionInboxPort.findItem(sessionId, itemId);
            result.put("accepted", false);
            result.put("state", latest == null ? null : latest.getState());
            result.put("message", "消息已被接入，无法编辑");
            return result;
        }
        result.put("accepted", true);
        result.put("text", text);
        result.put("state", SessionInboxItem.STATE_CANCELLED);
        result.put("message", "已载入输入框");
        return result;
    }
}
