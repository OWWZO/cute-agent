package org.wwz.ai.infrastructure.codemode;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeFailure;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 单次 {@code code_mode} 执行的内部失败收集器。
 * <p>
 * 失败只记录，不抛、不改外层状态：脚本可以继续跑，工具卡也不会因为一条命令失败变红。
 * 记录在内存里，随 {@link org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeResult}
 * 一起返回，不落子行、不新增表。
 * </p>
 */
public final class CodeModeFailureCollector {

    private static final int MAX_FAILURES = 20;
    private static final int MAX_ARGS_CHARS = 200;
    private static final int MAX_ERROR_CHARS = 500;

    private final List<CodeModeFailure> failures = new CopyOnWriteArrayList<>();

    public void record(String capability, Object args, String error) {
        if (failures.size() >= MAX_FAILURES) {
            return;
        }
        failures.add(CodeModeFailure.builder()
                .capability(StringUtils.defaultString(capability))
                .args(truncate(renderArgs(args), MAX_ARGS_CHARS))
                .error(truncate(StringUtils.defaultIfBlank(error, "unknown error"), MAX_ERROR_CHARS))
                .build());
    }

    /** capability 返回 {@code ok:false} 时记一条；{@code ok:true} 或缺省都不记。 */
    public void recordIfFailed(String capability, Object args, Map<String, Object> fields) {
        if (fields == null || Boolean.TRUE.equals(fields.get("ok"))) {
            return;
        }
        record(capability, args, errorOf(fields));
    }

    public int count() {
        return failures.size();
    }

    public List<CodeModeFailure> snapshot() {
        return List.copyOf(failures);
    }

    private static String errorOf(Map<String, Object> fields) {
        Object error = fields.get("error");
        if (error == null) {
            error = fields.get("stderr");
        }
        if (error == null) {
            error = fields.get("message");
        }
        return StringUtils.defaultIfBlank(error == null ? null : String.valueOf(error), "command failed");
    }

    private static String renderArgs(Object args) {
        if (args == null) {
            return "";
        }
        if (args instanceof List<?> list) {
            return list.stream()
                    .map(item -> item == null ? "" : String.valueOf(item))
                    .filter(StringUtils::isNotBlank)
                    .reduce((left, right) -> left + " " + right)
                    .orElse("");
        }
        return String.valueOf(args);
    }

    private static String truncate(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, max) + "...(truncated)";
    }
}
