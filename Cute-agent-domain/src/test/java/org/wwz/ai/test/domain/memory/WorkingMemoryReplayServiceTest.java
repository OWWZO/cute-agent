package org.wwz.ai.test.domain.memory;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.ledger.entity.ArtifactRecord;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.entity.LlmInvocation;
import org.wwz.ai.domain.agent.ledger.entity.ToolInvocation;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.memory.SessionWorkingMemoryService;
import org.wwz.ai.domain.agent.memory.WorkingMemoryReplayService;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 只有账本、没有工作记忆行时，能从 llm/tool invocation 重建等价消息序列。
 */
public class WorkingMemoryReplayServiceTest {

    @Test
    public void replaysUserAssistantAndToolMessagesFromLedger() {
        IExecutionLedgerReadRepository readRepository = mock(IExecutionLedgerReadRepository.class);
        IExecutionLedgerWriteRepository writeRepository = mock(IExecutionLedgerWriteRepository.class);
        SessionWorkingMemoryService workingMemory = mock(SessionWorkingMemoryService.class);
        when(workingMemory.hasMessagesForRun(5L)).thenReturn(false);
        when(writeRepository.queryRunById(5L)).thenReturn(DialogueRun.builder()
                .id(5L).requestId("req-5").sessionId("s1")
                .entryAgent("sub_agent").queryText("研究一下").build());
        when(readRepository.queryLlmInvocationsByRunId(5L)).thenReturn(List.of(
                LlmInvocation.builder()
                        .id(51L).runId(5L).status(2)
                        .responseText("我先查资料")
                        .reasoningContent("thinking")
                        .build()));
        when(readRepository.queryToolInvocationsByRunId(5L)).thenReturn(List.of(
                ToolInvocation.builder()
                        .id(61L).runId(5L).llmInvocationId(51L)
                        .toolCallId("call-1").toolName("workspace_read")
                        .inputJson("{\"path\":\"a.md\"}")
                        .toolResult("文件内容")
                        .status(2)
                        .build()));
        when(workingMemory.appendTurnMessages(
                eq("s1"), eq("main"), eq("req-5:run:5"), eq(5L), eq("sub_agent"), any()))
                .thenReturn(true);

        WorkingMemoryReplayService service =
                new WorkingMemoryReplayService(readRepository, writeRepository, workingMemory);
        Assert.assertTrue(service.replayIfMissing("s1", "main", "req-5", 5L, "sub_agent"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Message>> captor = ArgumentCaptor.forClass(List.class);
        verify(workingMemory).appendTurnMessages(
                eq("s1"), eq("main"), eq("req-5:run:5"), eq(5L), eq("sub_agent"), captor.capture());
        List<Message> messages = captor.getValue();
        Assert.assertEquals(3, messages.size());
        Assert.assertEquals(RoleType.USER, messages.get(0).getRole());
        Assert.assertEquals("研究一下", messages.get(0).getContent());
        Assert.assertEquals(RoleType.ASSISTANT, messages.get(1).getRole());
        Assert.assertEquals(1, messages.get(1).getToolCalls().size());
        Assert.assertEquals("call-1", messages.get(1).getToolCalls().get(0).getId());
        Assert.assertEquals(RoleType.TOOL, messages.get(2).getRole());
        Assert.assertEquals("文件内容", messages.get(2).getContent());
        verify(writeRepository).queryRunById(5L);
        verify(readRepository).queryLlmInvocationsByRunId(5L);
        verify(readRepository).queryToolInvocationsByRunId(5L);
    }

    @Test
    public void skipsReplayWhenIncrementalRowsAlreadyExist() {
        IExecutionLedgerReadRepository readRepository = mock(IExecutionLedgerReadRepository.class);
        IExecutionLedgerWriteRepository writeRepository = mock(IExecutionLedgerWriteRepository.class);
        SessionWorkingMemoryService workingMemory = mock(SessionWorkingMemoryService.class);
        when(workingMemory.hasMessagesForRun(5L)).thenReturn(true);

        WorkingMemoryReplayService service =
                new WorkingMemoryReplayService(readRepository, writeRepository, workingMemory);
        Assert.assertFalse(service.replayIfMissing("s1", "main", "req-5", 5L, "sub_agent"));

        verify(writeRepository, never()).queryRunById(anyLong());
        verify(workingMemory, never()).appendTurnMessages(
                anyString(), anyString(), anyString(), anyLong(), anyString(), any());
    }

    @Test
    public void replaysExpandedAssetTokensFromInputArtifacts() {
        IExecutionLedgerReadRepository readRepository = mock(IExecutionLedgerReadRepository.class);
        IExecutionLedgerWriteRepository writeRepository = mock(IExecutionLedgerWriteRepository.class);
        SessionWorkingMemoryService workingMemory = mock(SessionWorkingMemoryService.class);
        when(workingMemory.hasMessagesForRun(5L)).thenReturn(false);
        when(writeRepository.queryRunById(5L)).thenReturn(DialogueRun.builder()
                .id(5L).requestId("req-5").sessionId("s1")
                .entryAgent("react")
                .queryText("首页 [Image #1] 改成苹果风")
                .build());
        when(readRepository.queryLlmInvocationsByRunId(5L)).thenReturn(List.of(
                LlmInvocation.builder().id(51L).runId(5L).status(2).responseText("收到").build()));
        when(readRepository.queryArtifactsByRunId(5L)).thenReturn(List.of(
                ArtifactRecord.builder()
                        .runId(5L)
                        .artifactRole("input")
                        .fileName("home.png")
                        .mimeType("image/png")
                        .fileSize(327680L)
                        .metadataJson("{\"slot\":1,\"assetKind\":\"image\","
                                + "\"relativePath\":\"attachments/home.png\"}")
                        .build()));
        when(workingMemory.appendTurnMessages(
                eq("s1"), eq("main"), eq("req-5:run:5"), eq(5L), eq("react"), any()))
                .thenReturn(true);

        WorkingMemoryReplayService service =
                new WorkingMemoryReplayService(readRepository, writeRepository, workingMemory);
        Assert.assertTrue(service.replayIfMissing("s1", "main", "req-5", 5L, "react"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Message>> captor = ArgumentCaptor.forClass(List.class);
        verify(workingMemory).appendTurnMessages(
                eq("s1"), eq("main"), eq("req-5:run:5"), eq(5L), eq("react"), captor.capture());
        String userContent = captor.getValue().get(0).getContent();
        Assert.assertEquals("首页 [asset:1 kind=image name=\"home.png\" "
                + "path=\"attachments/home.png\" mime=\"image/png\" size=327680] 改成苹果风",
                userContent);
        verify(readRepository).queryArtifactsByRunId(5L);
    }

    @Test
    public void skipsReplayWhenSessionHasNewerRun() {
        IExecutionLedgerReadRepository readRepository = mock(IExecutionLedgerReadRepository.class);
        IExecutionLedgerWriteRepository writeRepository = mock(IExecutionLedgerWriteRepository.class);
        SessionWorkingMemoryService workingMemory = mock(SessionWorkingMemoryService.class);
        when(workingMemory.hasMessagesForRun(5L)).thenReturn(false);
        when(writeRepository.queryRunById(5L)).thenReturn(DialogueRun.builder()
                .id(5L).requestId("req-5").sessionId("s1").queryText("旧问题").build());
        when(writeRepository.queryRunsBySessionId("s1", 50)).thenReturn(List.of(
                DialogueRunView.builder().id(6L).requestId("req-6").sessionId("s1").status(1).build()));

        WorkingMemoryReplayService service =
                new WorkingMemoryReplayService(readRepository, writeRepository, workingMemory);
        Assert.assertFalse(service.replayIfMissing("s1", "main", "req-5", 5L, "react"));

        verify(workingMemory, never()).appendTurnMessages(
                anyString(), anyString(), anyString(), anyLong(), anyString(), any());
    }
}
