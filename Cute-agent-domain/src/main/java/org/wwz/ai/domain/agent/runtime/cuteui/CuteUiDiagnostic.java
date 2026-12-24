package org.wwz.ai.domain.agent.runtime.cuteui;

/**
 * 前端 JS 界面运行时上报的结构化诊断。
 */
public record CuteUiDiagnostic(
        String phase,
        String errorType,
        Integer line,
        Integer column,
        String message,
        String snippet,
        String expected,
        String sourceHash) {
}
