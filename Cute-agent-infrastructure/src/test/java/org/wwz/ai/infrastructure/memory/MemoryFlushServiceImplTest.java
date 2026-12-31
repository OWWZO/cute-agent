package org.wwz.ai.infrastructure.memory;

import org.junit.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.memory.file.MemoryIndexPort;
import org.wwz.ai.domain.agent.memory.ltm.LtmOwner;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.dto.Message;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/**
 * spec 034 第 4 批：flush 记录改走 runtime_work_items（MemoryIndexPort.recordForkWork），
 * 请求键在每次尝试后释放，同 requestId 可再次 flush（不被 duplicate-request 吞掉）。
 */
public class MemoryFlushServiceImplTest {

    @Test
    public void requestKeyIsReleasedAfterEachFlushAttempt() {
        List<String> detailJsons = new ArrayList<>();
        MemoryIndexPort port = mock(MemoryIndexPort.class);
        doAnswer(invocation -> {
            detailJsons.add(invocation.getArgument(5));
            return null;
        }).when(port).recordForkWork(any(), any(), any(), eq("flush"), any(), any(), org.mockito.ArgumentMatchers.<Long>any());

        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        beanFactory.registerSingleton("memoryIndexPort", port);
        // 不注册 CuteRuntimeDependencies：flush 走 deps-null 跳过并记账。
        org.springframework.beans.factory.ObjectProvider<MemoryIndexPort> portProvider =
                new org.springframework.beans.factory.ObjectProvider<>() {
                    public MemoryIndexPort getObject(Object... args) { return port; }
                    public MemoryIndexPort getIfAvailable() { return port; }
                    public MemoryIndexPort getIfUnique() { return port; }
                    public MemoryIndexPort getObject() { return port; }
                };
        MemoryFlushServiceImpl service = new MemoryFlushServiceImpl(
                beanFactory.getBeanProvider(CuteRuntimeDependencies.class),
                portProvider,
                beanFactory.getBeanProvider(IExecutionLedgerReadRepository.class));
        List<Message> messages = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            messages.add(Message.userMessage("turn-" + i, null));
        }

        service.flushBeforeCompact(
                "session-1", "request-1", LtmOwner.user("user-1"), messages, null, null);
        service.flushBeforeCompact(
                "session-1", "request-1", LtmOwner.user("user-1"), messages, null, null);

        assertEquals(2, detailJsons.size());
        assertTrue(detailJsons.get(0).contains("\"skip_reason\":\"deps-null\""));
        assertTrue(detailJsons.get(1).contains("\"skip_reason\":\"deps-null\""));
    }
}
