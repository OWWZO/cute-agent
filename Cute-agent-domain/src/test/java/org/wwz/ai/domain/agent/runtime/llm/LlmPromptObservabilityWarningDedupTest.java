package org.wwz.ai.domain.agent.runtime.llm;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.Assert;
import org.junit.Test;
import org.slf4j.LoggerFactory;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;

import java.util.List;
import java.util.UUID;

/**
 * Prompt 缓存告警按会话时间窗降噪，但账本里的 cache 状态不受影响。
 */
public class LlmPromptObservabilityWarningDedupTest {

    @Test
    public void repeatedCacheMissWarnsOncePerSessionWindow() {
        Logger logger = (Logger) LoggerFactory.getLogger(LlmPromptObservability.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            AgentContext context = context();
            LlmPromptObservability.logRequest(
                    context, "test-model", ExecutionLedgerConstants.CALL_KIND_ASK_TOOL,
                    Message.systemMessage("sys", null),
                    List.of(Message.userMessage("hello", null)), new ToolCollection());
            LlmPromptObservability.logRequest(
                    context, "test-model", ExecutionLedgerConstants.CALL_KIND_ASK_TOOL,
                    Message.systemMessage("sys", null),
                    List.of(Message.userMessage("hello", null)), new ToolCollection());

            for (int i = 0; i < 3; i++) {
                LlmPromptObservability.logResponse(
                        context, "test-model", ExecutionLedgerConstants.CALL_KIND_ASK_TOOL,
                        1000, 10, 1010, 0, 1L);
            }

            Assert.assertEquals(1, warnings(appender, "[PROMPT-CACHE-MISS?]"));
            Assert.assertEquals("MISS", LlmPromptObservability.current().getCacheStatus());
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            LlmPromptObservability.clear();
        }
    }

    @Test
    public void firstPrimaryCallIsWarmupAndDoesNotWarnOnCacheMiss() {
        Logger logger = (Logger) LoggerFactory.getLogger(LlmPromptObservability.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            AgentContext context = context();
            LlmPromptObservability.logRequest(
                    context, "test-model", ExecutionLedgerConstants.CALL_KIND_ASK_TOOL,
                    Message.systemMessage("sys", null),
                    List.of(Message.userMessage("hello", null)), new ToolCollection());
            LlmPromptObservability.logResponse(
                    context, "test-model", ExecutionLedgerConstants.CALL_KIND_ASK_TOOL,
                    1000, 10, 1010, 0, 1L);

            Assert.assertEquals(0, warnings(appender, "[PROMPT-CACHE-MISS?]"));
            Assert.assertEquals("OK", LlmPromptObservability.current().getCacheStatus());
            Assert.assertTrue(LlmPromptObservability.current().isCacheWarmup());
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            LlmPromptObservability.clear();
        }
    }

    @Test
    public void repeatedCacheRiskWarnsOncePerSessionWindow() {
        Logger logger = (Logger) LoggerFactory.getLogger(LlmPromptObservability.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            AgentContext context = context();
            LlmPromptObservability.logRequest(
                    context, "test-model", ExecutionLedgerConstants.CALL_KIND_ASK_TOOL,
                    Message.systemMessage("sys-1", null),
                    List.of(Message.userMessage("hello", null)), new ToolCollection());
            for (int i = 0; i < 3; i++) {
                LlmPromptObservability.logRequest(
                        context, "test-model", ExecutionLedgerConstants.CALL_KIND_ASK_TOOL,
                        Message.systemMessage(i % 2 == 0 ? "sys-2" : "sys-1", null),
                        List.of(Message.userMessage("hello", null)), new ToolCollection());
            }

            Assert.assertEquals(1, warnings(appender, "[PROMPT-CACHE-RISK]"));
            Assert.assertEquals("RISK", LlmPromptObservability.current().getCacheStatus());
            Assert.assertEquals("systemChanged", LlmPromptObservability.current().getCacheRiskFlags());
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            LlmPromptObservability.clear();
        }
    }

    @Test
    public void internalAskCallsDoNotParticipateInCacheHealth() {
        Logger logger = (Logger) LoggerFactory.getLogger(LlmPromptObservability.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            AgentContext context = context();
            LlmPromptObservability.logRequest(
                    context, "test-model", ExecutionLedgerConstants.CALL_KIND_ASK_TOOL,
                    Message.systemMessage("stable-sys", null),
                    List.of(Message.userMessage("hello", null)), new ToolCollection());
            LlmPromptObservability.logRequest(
                    context, "test-model", ExecutionLedgerConstants.CALL_KIND_INTERNAL_TOOL_EXTRACT,
                    Message.systemMessage("internal-sys", null),
                    List.of(Message.userMessage("generate", null)), new ToolCollection());
            LlmPromptObservability.logResponse(
                    context, "test-model", ExecutionLedgerConstants.CALL_KIND_INTERNAL_TOOL_EXTRACT,
                    1000, 10, 1010, 0, 1L);

            Assert.assertEquals(0, warnings(appender, "[PROMPT-CACHE-RISK]"));
            Assert.assertEquals(0, warnings(appender, "[PROMPT-CACHE-MISS?]"));
            Assert.assertEquals("EXCLUDED", LlmPromptObservability.current().getCacheStatus());
            Assert.assertNull(LlmPromptObservability.current().getCacheRiskFlags());
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            LlmPromptObservability.clear();
        }
    }

    @Test
    public void primaryCallWithoutStablePrefixDoesNotWarnOnCacheMiss() {
        Logger logger = (Logger) LoggerFactory.getLogger(LlmPromptObservability.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            AgentContext context = context();
            LlmPromptObservability.logRequest(
                    context, "test-model", ExecutionLedgerConstants.CALL_KIND_ASK_TOOL,
                    null, List.of(Message.userMessage("hello", null)), new ToolCollection());
            LlmPromptObservability.logResponse(
                    context, "test-model", ExecutionLedgerConstants.CALL_KIND_ASK_TOOL,
                    1000, 10, 1010, 0, 1L);

            Assert.assertEquals(0, warnings(appender, "[PROMPT-CACHE-MISS?]"));
            Assert.assertEquals(0, warnings(appender, "[PROMPT-CACHE-RISK]"));
            Assert.assertEquals("EXCLUDED", LlmPromptObservability.current().getCacheStatus());
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            LlmPromptObservability.clear();
        }
    }

    private static AgentContext context() {
        String id = UUID.randomUUID().toString();
        return AgentContext.builder()
                .requestId("req-" + id)
                .sessionId("session-" + id)
                .build();
    }

    private static int warnings(ListAppender<ILoggingEvent> appender, String marker) {
        return (int) appender.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .filter(event -> event.getFormattedMessage().contains(marker))
                .count();
    }
}
