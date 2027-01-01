package org.wwz.ai.domain.agent.ledger.model.tooloutput;

import org.wwz.ai.domain.agent.runtime.tool.contract.ToolNameAliases;

import java.util.Set;

/**
 * rich tool 输出名常量及当前持久化边界。
 * 统一收口路由和识别逻辑，避免各处散落硬编码字符串。
 */
public final class ToolOutputNames {

    public static final String DEEP_SEARCH = "deep_search";
    /** Legacy output names kept only so old ledger rows remain readable. */
    public static final String FILE_TOOL = "file_tool";
    /** Legacy output name kept only so old ledger rows remain readable. */
    public static final String REPORT_TOOL = "report_tool";
    public static final String DATA_ANALYSIS = "data_analysis";
    public static final String MULTIMODAL_AGENT = "multimodal_agent";
    public static final String IMAGE_GENERATION = "image_generation";
    public static final String SCRIPT_RUNNER = "script_runner_tool";
    /** Legacy output name kept only so old ledger rows remain readable. */
    public static final String PLANNING = "planning";

    /** spec 034 第3批：四类结构化输出落 runtime_tool_output_payloads typed payload。 */
    public static final Set<String> PERSISTED_TOOL_NAMES = Set.of(
            DEEP_SEARCH,
            DATA_ANALYSIS,
            MULTIMODAL_AGENT,
            IMAGE_GENERATION
    );

    private ToolOutputNames() {
    }

    public static boolean isPersistedTool(String toolName) {
        // 账本/DB 的 tool_name 可能为空；Set.of(...).contains(null) 会直接抛 NPE。
        return toolName != null && PERSISTED_TOOL_NAMES.contains(ToolNameAliases.canonicalize(toolName));
    }
}
