package org.wwz.ai.test.domain;

import org.apache.commons.lang3.StringUtils;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.junit4.SpringRunner;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.memory.WorkingMemoryReplayService;
import org.wwz.ai.domain.agent.memory.WorkingMemoryScopes;
import org.wwz.ai.domain.agent.runtime.settlement.RunSettlementService;
import org.wwz.ai.domain.agent.runtime.settlement.SettlementRequest;

import jakarta.annotation.Resource;

/**
 * 一次性存量修复入口（Step 5）。默认不执行：
 * {@code mvn test -Dtest=HistoricalRunRepairTest -Drepair.runIds=3054,3055,3057}
 * <p>先按账本重放工作记忆，再结算为 STOPPED / TASK_STOP。</p>
 */
@RunWith(SpringRunner.class)
@SpringBootTest(properties = {
        "autobots.autoagent.run-settlement.watchdog-enabled=false"
})
public class HistoricalRunRepairTest {

    @Resource
    private IExecutionLedgerWriteRepository writeRepository;

    @Resource
    private WorkingMemoryReplayService replayService;

    @Resource
    private RunSettlementService settlementService;

    @Test
    public void repairHistoricalOrphanRuns() {
        String ids = System.getProperty("repair.runIds");
        Assume.assumeTrue("未指定 -Drepair.runIds，跳过存量修复", StringUtils.isNotBlank(ids));
        for (String raw : ids.split(",")) {
            if (StringUtils.isBlank(raw)) {
                continue;
            }
            long runId = Long.parseLong(raw.trim());
            DialogueRun run = writeRepository.queryRunById(runId);
            if (run == null) {
                continue;
            }
            replayService.replayIfMissing(run.getSessionId(), WorkingMemoryScopes.MAIN,
                    run.getRequestId(), runId, run.getEntryAgent());
            settlementService.settleNow(SettlementRequest.builder()
                    .runId(runId)
                    .requestId(run.getRequestId())
                    .sessionId(run.getSessionId())
                    .status(ExecutionLedgerConstants.STATUS_STOPPED)
                    .errorCode("TASK_STOP")
                    .errorMsg("被父 Agent 通过 TaskStop 停止（存量清理）")
                    .replayWorkingMemory(true)
                    .build());
        }
    }
}
