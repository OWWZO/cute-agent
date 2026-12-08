package org.wwz.ai.test.infrastructure;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.agent.memory.WorkingMemoryMessage;
import org.wwz.ai.domain.agent.memory.WorkingMemoryScopes;
import org.wwz.ai.domain.agent.memory.WorkingMemoryTurn;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.infrastructure.cute.service.impl.SessionWorkingMemoryServiceImpl;
import org.wwz.ai.infrastructure.dao.cute.IWorkingMemoryMessageDao;
import org.wwz.ai.infrastructure.dao.cute.IWorkingMemoryTurnDao;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 工作记忆增量追加：首段建 READY turn，后续段接在已落库 seq 之后；
 * 重试同一段（INSERT IGNORE 返回 0）不得重复推进统计。
 */
public class SessionWorkingMemoryIncrementalAppendTest {

    @Test
    public void laterAppendContinuesAfterPersistedSeq() {
        IWorkingMemoryTurnDao turnDao = mock(IWorkingMemoryTurnDao.class);
        IWorkingMemoryMessageDao messageDao = mock(IWorkingMemoryMessageDao.class);
        WorkingMemoryTurn existing = WorkingMemoryTurn.builder()
                .id(11L)
                .sessionId("session-1")
                .memoryScope(WorkingMemoryScopes.MAIN)
                .requestId("req-1")
                .turnSeq(1)
                .status(WorkingMemoryTurn.STATUS_READY)
                .messageCount(3)
                .tokenEstimate(30)
                .deleted(0)
                .build();
        when(turnDao.selectLatestReadyTurn("session-1", WorkingMemoryScopes.MAIN))
                .thenReturn(null, existing);
        when(turnDao.selectMaxTurnSeq("session-1", WorkingMemoryScopes.MAIN)).thenReturn(null);
        when(turnDao.insertTurn(any(WorkingMemoryTurn.class))).thenAnswer(invocation -> {
            WorkingMemoryTurn turn = invocation.getArgument(0);
            turn.setId(11L);
            return 1;
        });
        when(messageDao.batchInsertMessages(anyList())).thenReturn(1);
        when(messageDao.selectMaxSeqNo(11L)).thenReturn(2);

        SessionWorkingMemoryServiceImpl service =
                new SessionWorkingMemoryServiceImpl(turnDao, messageDao, null);

        Assert.assertTrue(service.appendTurnMessages("session-1", WorkingMemoryScopes.MAIN,
                "req-1", 7L, "react",
                List.of(Message.userMessage("first", null), Message.assistantMessage("a1", null))));
        Assert.assertTrue(service.appendTurnMessages("session-1", WorkingMemoryScopes.MAIN,
                "req-1", 7L, "react", List.of(Message.userMessage("second", null))));

        ArgumentCaptor<WorkingMemoryTurn> created = ArgumentCaptor.forClass(WorkingMemoryTurn.class);
        verify(turnDao).insertTurn(created.capture());
        Assert.assertEquals(Integer.valueOf(WorkingMemoryTurn.STATUS_READY),
                created.getValue().getStatus());
        Assert.assertEquals(Integer.valueOf(2), created.getValue().getMessageCount());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<WorkingMemoryMessage>> rows = ArgumentCaptor.forClass(List.class);
        verify(messageDao, org.mockito.Mockito.times(2)).batchInsertMessages(rows.capture());
        Assert.assertEquals(Integer.valueOf(0), rows.getAllValues().get(0).get(0).getSeqNo());
        Assert.assertEquals(Integer.valueOf(1), rows.getAllValues().get(0).get(1).getSeqNo());
        // 第二段必须接在已落库的最大 seq(2) 之后，而不是从 0 重来。
        Assert.assertEquals(Integer.valueOf(3), rows.getAllValues().get(1).get(0).getSeqNo());
        verify(turnDao).updateTurnStats(anyLong(), org.mockito.ArgumentMatchers.eq(4),
                anyInt(), any());
    }

    @Test
    public void duplicateAppendDoesNotAdvanceStats() {
        IWorkingMemoryTurnDao turnDao = mock(IWorkingMemoryTurnDao.class);
        IWorkingMemoryMessageDao messageDao = mock(IWorkingMemoryMessageDao.class);
        WorkingMemoryTurn existing = WorkingMemoryTurn.builder()
                .id(11L)
                .sessionId("session-1")
                .memoryScope(WorkingMemoryScopes.MAIN)
                .status(WorkingMemoryTurn.STATUS_READY)
                .messageCount(2)
                .tokenEstimate(20)
                .deleted(0)
                .build();
        when(turnDao.selectLatestReadyTurn("session-1", WorkingMemoryScopes.MAIN)).thenReturn(existing);
        when(messageDao.selectMaxSeqNo(11L)).thenReturn(1);
        // 同一段消息已经落过库：INSERT IGNORE 影响 0 行。
        when(messageDao.batchInsertMessages(anyList())).thenReturn(0);

        SessionWorkingMemoryServiceImpl service =
                new SessionWorkingMemoryServiceImpl(turnDao, messageDao, null);

        Assert.assertTrue(service.appendTurnMessages("session-1", WorkingMemoryScopes.MAIN,
                "req-1", 7L, "react", List.of(Message.userMessage("again", null))));

        verify(turnDao, never()).updateTurnStats(anyLong(), anyInt(), anyInt(), any());
    }
}
