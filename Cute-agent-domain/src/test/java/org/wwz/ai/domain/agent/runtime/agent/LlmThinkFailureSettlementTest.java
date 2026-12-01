package org.wwz.ai.domain.agent.runtime.agent;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.agent.ledger.AgentExecutionRecorder;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.runtime.llm.LlmUserFacingError;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmErrorCode;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmFailureClassification;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmFailureClassifier;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmFailureReason;
import org.wwz.ai.domain.agent.service.execute.support.ReactTurnCloseSupport;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * LLM think 失败必须按失败 run 收口，不能把友好文案记成成功终答。
 */
public class LlmThinkFailureSettlementTest {

    @Test
    public void shouldWriteFailedRunWithProviderDetailAndUserFacingSummary() {
        AgentExecutionRecorder recorder = mock(AgentExecutionRecorder.class);
        AgentContext context = AgentContext.builder()
                .requestId("req-llm-think-failed")
                .executionRecorder(recorder)
                .build();
        context.activateLedgerRun(77L, "req-llm-think-failed");

        RuntimeException failure = new RuntimeException("[server_error] WorkBuddy: Invalid request parameters");
        String userMessage = LlmUserFacingError.toUserMessage(failure);
        new ReactTurnCloseSupport().closeFailedTurn(
                context, userMessage, "LLM_THINK_FAILED", failure.getMessage());

        ArgumentCaptor<DialogueRunFinishRecord> captor = ArgumentCaptor.forClass(DialogueRunFinishRecord.class);
        verify(recorder).finishRun(captor.capture());
        DialogueRunFinishRecord record = captor.getValue();
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_FAILED), record.getStatus());
        Assert.assertEquals("LLM_THINK_FAILED", record.getErrorCode());
        Assert.assertTrue(record.getErrorMsg().contains("Invalid request parameters"));
        Assert.assertEquals("大模型请求参数不兼容，请稍后重试", record.getFinalSummaryText());
    }

    @Test
    public void shouldClassifyInvalidRequestParametersAsInvalidModelRequest() {
        LlmFailureClassification classification = LlmFailureClassifier.classify(
                new RuntimeException("[server_error] WorkBuddy: Invalid request parameters"));
        Assert.assertEquals(LlmErrorCode.INVALID_MODEL_REQUEST, classification.code());
        Assert.assertEquals(LlmFailureReason.INVALID_REQUEST, classification.reason());
        Assert.assertFalse(classification.isRetryable());
    }

}
