package org.wwz.ai.application.agent.cuteui;

import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.adapter.repository.ICuteUiRepairIntentRepository;
import org.wwz.ai.domain.agent.runtime.cuteui.CuteUiAutofixService;
import org.wwz.ai.domain.agent.runtime.cuteui.CuteUiDiagnostic;
import org.wwz.ai.domain.agent.runtime.cuteui.CuteUiRepairBlock;
import org.wwz.ai.domain.agent.runtime.cuteui.CuteUiRepairResult;

import java.util.List;

/**
 * cute-ui JS 修复应用服务：trigger 只依赖本层，domain 类型不穿透到 HTTP 层
 * （DDD 守卫：trigger 不得 import domain）。
 */
@Service
public class CuteUiRepairApplicationService {

    /** 前端诊断的应用层视图。 */
    public record Diagnostic(String phase, String errorType, Integer line, Integer column,
                             String message, String snippet, String expected, String sourceHash) {
    }

    /** SEARCH/REPLACE 修复块的应用层视图。 */
    public record Block(String searchText, String replaceText) {
    }

    /** 修复结果的应用层视图。 */
    public record Result(String status, List<Block> blocks, String model, String message) {
    }

    private final CuteUiAutofixService autofixService;
    private final ICuteUiRepairIntentRepository repairIntentRepository;

    public CuteUiRepairApplicationService(CuteUiAutofixService autofixService,
                                          ICuteUiRepairIntentRepository repairIntentRepository) {
        this.autofixService = autofixService;
        this.repairIntentRepository = repairIntentRepository;
    }

    public Result repair(String source, List<Diagnostic> diagnostics, String feedback) {
        List<CuteUiDiagnostic> domainDiagnostics = diagnostics == null ? List.of()
                : diagnostics.stream()
                        .map(diagnostic -> new CuteUiDiagnostic(
                                diagnostic.phase(), diagnostic.errorType(),
                                diagnostic.line(), diagnostic.column(),
                                diagnostic.message(), diagnostic.snippet(),
                                diagnostic.expected(), diagnostic.sourceHash()))
                        .toList();
        CuteUiRepairResult result = autofixService.fixWithIntent(source, domainDiagnostics, feedback);
        return new Result(result.status(), toBlocks(result.blocks()), result.model(), result.message());
    }

    public void saveIntents(String sessionId, String messageId, String programHash,
                            List<Block> blocks, String model) {
        repairIntentRepository.saveAll(sessionId, messageId, programHash, toDomainBlocks(blocks), model);
    }

    public List<Block> listIntents(String sessionId, String messageId, String programHash) {
        return toBlocks(repairIntentRepository.listByProgram(sessionId, messageId, programHash));
    }

    private static List<Block> toBlocks(List<CuteUiRepairBlock> blocks) {
        return blocks.stream()
                .map(block -> new Block(block.searchText(), block.replaceText()))
                .toList();
    }

    private static List<CuteUiRepairBlock> toDomainBlocks(List<Block> blocks) {
        return blocks.stream()
                .map(block -> new CuteUiRepairBlock(block.searchText(), block.replaceText()))
                .toList();
    }
}
