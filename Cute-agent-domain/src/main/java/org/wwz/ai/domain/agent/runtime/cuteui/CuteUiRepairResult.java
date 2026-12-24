package org.wwz.ai.domain.agent.runtime.cuteui;

import java.util.List;

/**
 * cute-ui JS 修复结果；失败由前端降级，不抛到渲染链路。
 */
public record CuteUiRepairResult(
        String status,
        List<CuteUiRepairBlock> blocks,
        String model,
        String message) {

    public static final String INTENT_OK = "intent_ok";
    public static final String INTENT_EMPTY = "intent_empty";
    public static final String DISABLED = "disabled";
    public static final String ERROR = "error";

    public static CuteUiRepairResult ok(List<CuteUiRepairBlock> blocks, String model) {
        return new CuteUiRepairResult(INTENT_OK, List.copyOf(blocks), model, null);
    }

    public static CuteUiRepairResult empty(String model) {
        return new CuteUiRepairResult(INTENT_EMPTY, List.of(), model, null);
    }

    public static CuteUiRepairResult disabled() {
        return new CuteUiRepairResult(DISABLED, List.of(), null, "cute-ui 修复未启用");
    }

    public static CuteUiRepairResult error(String message) {
        return new CuteUiRepairResult(ERROR, List.of(), null, message);
    }
}
