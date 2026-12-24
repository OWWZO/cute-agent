package org.wwz.ai.infrastructure.adapter.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.agent.adapter.repository.ICuteUiRepairIntentRepository;
import org.wwz.ai.domain.agent.runtime.cuteui.CuteUiRepairBlock;
import org.wwz.ai.infrastructure.dao.ICuteUiRepairIntentDao;
import org.wwz.ai.infrastructure.dao.po.CuteUiRepairIntentPO;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class CuteUiRepairIntentRepository implements ICuteUiRepairIntentRepository {

    private static final int BATCH_SIZE = 500;

    private final ICuteUiRepairIntentDao repairIntentDao;

    @Override
    @Transactional
    public void saveAll(String sessionId, String messageId, String programHash,
                        List<CuteUiRepairBlock> blocks, String model) {
        if (sessionId == null || messageId == null || programHash == null) {
            throw new IllegalArgumentException("保存意图缺少 key 三元组");
        }
        List<CuteUiRepairBlock> safeBlocks = blocks == null ? List.of() : blocks;
        repairIntentDao.deleteByProgram(sessionId, messageId, programHash);
        LocalDateTime now = LocalDateTime.now();
        List<CuteUiRepairIntentPO> rows = new ArrayList<>(safeBlocks.size());
        for (int i = 0; i < safeBlocks.size(); i++) {
            CuteUiRepairBlock block = safeBlocks.get(i);
            if (block == null || block.searchText().isBlank()) {
                continue;
            }
            rows.add(CuteUiRepairIntentPO.builder()
                    .sessionId(sessionId)
                    .messageId(messageId)
                    .programHash(programHash)
                    .intentIndex(i)
                    .searchText(block.searchText())
                    .replaceText(block.replaceText())
                    .model(model)
                    .createdAt(now)
                    .build());
        }
        for (int start = 0; start < rows.size(); start += BATCH_SIZE) {
            int end = Math.min(start + BATCH_SIZE, rows.size());
            repairIntentDao.insertBatch(rows.subList(start, end));
        }
    }

    @Override
    public List<CuteUiRepairBlock> listByProgram(String sessionId, String messageId, String programHash) {
        if (sessionId == null || messageId == null || programHash == null) {
            return List.of();
        }
        List<CuteUiRepairIntentPO> rows = repairIntentDao.listByProgram(sessionId, messageId, programHash);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<CuteUiRepairBlock> result = new ArrayList<>(rows.size());
        for (CuteUiRepairIntentPO row : rows) {
            if (row == null || row.getSearchText() == null) {
                continue;
            }
            result.add(new CuteUiRepairBlock(row.getSearchText(), row.getReplaceText()));
        }
        return result;
    }
}
