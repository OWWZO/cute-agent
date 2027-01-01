package org.wwz.ai.test.infrastructure;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.agent.memory.ContextChainMessage;
import org.wwz.ai.domain.agent.memory.CompactionPrompt;
import org.wwz.ai.domain.agent.memory.ContextCompactionEvent;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.infrastructure.cute.service.impl.SessionContextChainServiceImpl;
import org.wwz.ai.infrastructure.dao.cute.IContextChainDao;
import org.wwz.ai.infrastructure.dao.cute.IContextCompactionDao;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 压缩检查点（spec 034 第 2 批 T015/T017/T022）：只记摘要与被替代范围，
 * 不复制 head/tail；micro 改写落 variant；失败不动 active 指针。
 */
public class SessionContextChainCheckpointTest {

    private static ContextChainMessage row(long seq, String role, String content, String origin) {
        return ContextChainMessage.builder()
                .contextItemId("item-" + seq)
                .seq(seq)
                .role(role)
                .content(content)
                .originMessageKey(origin)
                .messageKind("USER".equals(role) ? "query" : "assistant")
                .visibility("ALL")
                .build();
    }

    private SessionContextChainServiceImpl service(IContextChainDao chainDao,
                                                   IContextCompactionDao compactionDao) {
        when(chainDao.queryAgentIdentity("session-1"))
                .thenReturn(Map.of("agentId", "agent-1", "ownerUserId", "user-1"));
        return new SessionContextChainServiceImpl(chainDao, compactionDao, null);
    }

    @Test
    public void assemblyIsHeadSummaryTail() {
        IContextChainDao chainDao = mock(IContextChainDao.class);
        IContextCompactionDao compactionDao = mock(IContextCompactionDao.class);
        ContextCompactionEvent active = ContextCompactionEvent.builder()
                .compactionId("c1").summaryText("摘要：决定用方案A")
                .replacedFirstSeq(2L).replacedLastSeq(3L).firstKeptSeq(4L)
                .status(ContextCompactionEvent.STATUS_COMPLETED).build();
        when(compactionDao.queryActiveCompaction("agent-1", "user-1")).thenReturn(active);
        when(chainDao.selectAssemblyRows("agent-1", "user-1", 2L, 4L, "req-next"))
                .thenReturn(List.of(row(1, "USER", "head问题", "r1:0"),
                        row(4, "USER", "tail问题", "r2:0"),
                        row(5, "ASSISTANT", "tail回答", "r2:1")));

        List<Message> messages = service(chainDao, compactionDao)
                .loadReadyMessages("session-1", "req-next");

        Assert.assertEquals(4, messages.size());
        Assert.assertEquals("head问题", messages.get(0).getContent());
        Assert.assertEquals("摘要：决定用方案A", messages.get(1).getContent());
        Assert.assertEquals("compaction:c1", messages.get(1).getOriginMessageKey());
        Assert.assertEquals("tail问题", messages.get(2).getContent());
        Assert.assertEquals("tail回答", messages.get(3).getContent());
    }

    @Test
    public void applyCompactionRecordsRangeWithoutCopyingBody() {
        IContextChainDao chainDao = mock(IContextChainDao.class);
        IContextCompactionDao compactionDao = mock(IContextCompactionDao.class);
        when(chainDao.selectAssemblyRows(eq("agent-1"), eq("user-1"), any(), any(), any()))
                .thenReturn(List.of(
                        row(1, "USER", "head", "r1:0"),
                        row(2, "ASSISTANT", "middle1", "r1:1"),
                        row(3, "USER", "middle2", "r1:2"),
                        row(4, "USER", "tail", "r2:0")));
        Message head = Message.userMessage("head", null);
        head.setOriginMessageKey("r1:0");
        String summaryText = CompactionPrompt.wrapSummaryForReinject("摘要决定", true);
        Message summary = Message.userMessage(summaryText, null);
        Message tail = Message.userMessage("tail", null);
        tail.setOriginMessageKey("r2:0");

        String id = service(chainDao, compactionDao).applyCompaction(
                "session-1", "req-9", "compact-1",
                List.of(head, Message.assistantMessage("middle1", null),
                        Message.userMessage("middle2", null), tail),
                List.of(head, summary, tail),
                "full-llm", 1000, 200, 800, "model-x", null);

        Assert.assertEquals("compact-1", id);
        ArgumentCaptor<Long> replacedFirst = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<Long> replacedLast = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<Long> firstKept = ArgumentCaptor.forClass(Long.class);
        verify(compactionDao).insertCompaction(anyString(), eq("user-1"), eq("session-1"),
                eq("agent-1"), eq(summaryText), eq("full-llm"),
                eq(ContextCompactionEvent.STATUS_COMPLETED),
                replacedFirst.capture(), replacedLast.capture(), firstKept.capture(),
                any(), eq(1000), eq(200), eq(800), eq("req-9"), eq("compact-1"),
                eq("model-x"), any());
        Assert.assertEquals(Long.valueOf(2L), replacedFirst.getValue());
        Assert.assertEquals(Long.valueOf(3L), replacedLast.getValue());
        Assert.assertEquals(Long.valueOf(4L), firstKept.getValue());
        verify(compactionDao).setActiveCompaction(eq("agent-1"), anyString());
        // 不复制 head/tail 正文：压缩落库不写 runtime_messages / context_items
        verify(chainDao, never()).insertRuntimeMessage(anyString(), anyString(), anyString(),
                anyString(), anyString(), any(), anyString(), anyString(), anyString(), any(),
                anyInt(), anyString());
        verify(chainDao, never()).insertContextItem(anyString(), anyString(), anyString(),
                anyString(), anyLong(), anyString(), anyString(), any(), anyString(), anyString(),
                any(), anyString(), anyString(), anyInt(), any());
    }

    @Test
    public void microOnlyUpdatesVariantWithoutCheckpoint() {
        IContextChainDao chainDao = mock(IContextChainDao.class);
        IContextCompactionDao compactionDao = mock(IContextCompactionDao.class);
        ContextChainMessage toolRow = row(2, "TOOL", "very long tool result", "r1:1");
        toolRow.setToolCallId("call-1");
        toolRow.setMessageKind("tool_observation");
        when(chainDao.selectAssemblyRows(eq("agent-1"), eq("user-1"), any(), any(), any()))
                .thenReturn(List.of(row(1, "USER", "q", "r1:0"), toolRow));
        Message user = Message.userMessage("q", null);
        user.setOriginMessageKey("r1:0");
        Message cleared = Message.toolMessage("[cleared]", "call-1", null);
        cleared.setOriginMessageKey("r1:1");

        service(chainDao, compactionDao).applyCompaction(
                "session-1", "req-9", "compact-micro",
                List.of(user, Message.toolMessage("very long tool result", "call-1", null)),
                List.of(user, cleared),
                "micro-only", 500, 100, 800, null, null);

        ArgumentCaptor<String> variant = ArgumentCaptor.forClass(String.class);
        verify(chainDao).updateVariantJson(eq("item-2"), eq("user-1"), variant.capture());
        Assert.assertTrue(variant.getValue().contains("microContent"));
        Assert.assertTrue(variant.getValue().contains("[cleared]"));
        verify(compactionDao, never()).insertCompaction(anyString(), anyString(), anyString(),
                anyString(), anyString(), anyString(), anyString(), anyLong(), anyLong(), anyLong(),
                any(), anyInt(), anyInt(), anyInt(), anyString(), anyString(), any(), any());
        verify(compactionDao, never()).setActiveCompaction(anyString(), anyString());
    }

    @Test
    public void failureRecordDoesNotMoveActivePointer() {
        IContextChainDao chainDao = mock(IContextChainDao.class);
        IContextCompactionDao compactionDao = mock(IContextCompactionDao.class);
        service(chainDao, compactionDao).recordCompactionFailure(
                "session-1", "req-9", "abort-unchanged", 1000, 800, "401 unauthorized");
        verify(compactionDao).insertCompaction(anyString(), eq("user-1"), eq("session-1"),
                eq("agent-1"), eq(""), eq("abort-unchanged"),
                eq(ContextCompactionEvent.STATUS_FAILED),
                anyLong(), anyLong(), anyLong(), any(), eq(1000), eq(1000), eq(800),
                eq("req-9"), anyString(), any(), eq("401 unauthorized"));
        verify(compactionDao, never()).setActiveCompaction(anyString(), anyString());
    }
}
