package org.wwz.ai.domain.agent.ledger.model.tooloutput;

import org.wwz.ai.domain.agent.runtime.tool.common.canvas.CanvasToolNames;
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
    public static final String CODE_INTERPRETER = "code_interpreter";
    /** Legacy output name kept only so old ledger rows remain readable. */
    public static final String REPORT_TOOL = "report_tool";
    /** Structured tool name; not yet a dedicated output table (artifact + projector). */
    public static final String CANVAS_PUBLISH = CanvasToolNames.CANVAS_PUBLISH;
    public static final String DATA_ANALYSIS = "data_analysis";
    public static final String MULTIMODAL_AGENT = "multimodal_agent";
    public static final String IMAGE_GENERATION = "image_generation";
    public static final String SCRIPT_RUNNER = "script_runner_tool";
    /** Legacy output name kept only so old ledger rows remain readable. */
    public static final String PLANNING = "planning";

    /** 当前仍落到专用数据库输出表的 rich tool。 */
    public static final Set<String> PERSISTED_TOOL_NAMES = Set.of(
            DEEP_SEARCH,
            CODE_INTERPRETER,
            DATA_ANALYSIS,
            MULTIMODAL_AGENT,
            IMAGE_GENERATION,
            CANVAS_PUBLISH
    );

    private ToolOutputNames() {
    }

    public static boolean isPersistedTool(String toolName) {
        // 账本/DB 的 tool_name 可能为空；Set.of(...).contains(null) 会直接抛 NPE。
        return toolName != null && PERSISTED_TOOL_NAMES.contains(ToolNameAliases.canonicalize(toolName));
    }
}
