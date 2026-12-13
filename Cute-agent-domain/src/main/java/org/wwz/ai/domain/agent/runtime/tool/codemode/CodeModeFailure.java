package org.wwz.ai.domain.agent.runtime.tool.codemode;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 一次 {@code code_mode} 内部 capability 失败。
 * <p>
 * 只作为附加事实存在：它不会改变 {@code code_mode} 的 success 判定，也不会让工具卡变红。
 * 脚本抛异常、超时、语法错才算整次执行失败。
 * </p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CodeModeFailure {

    /** {@code browser} / {@code host} / {@code workspace}。 */
    private String capability;

    /** 命令或参数摘要，已截断。 */
    private String args;

    /** 原始错误，已截断。 */
    private String error;
}
