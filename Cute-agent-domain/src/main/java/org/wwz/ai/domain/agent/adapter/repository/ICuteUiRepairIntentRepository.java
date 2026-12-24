package org.wwz.ai.domain.agent.adapter.repository;

import org.wwz.ai.domain.agent.runtime.cuteui.CuteUiRepairBlock;

import java.util.List;

/**
 * cute-ui JS 修复意图仓储端口。
 */
public interface ICuteUiRepairIntentRepository {

    void saveAll(String sessionId, String messageId, String programHash,
                 List<CuteUiRepairBlock> blocks, String model);

    List<CuteUiRepairBlock> listByProgram(String sessionId, String messageId, String programHash);
}
