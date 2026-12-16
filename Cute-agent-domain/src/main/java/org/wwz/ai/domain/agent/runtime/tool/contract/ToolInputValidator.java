package org.wwz.ai.domain.agent.runtime.tool.contract;

import java.util.Map;

/**
 * 工具级入参校验钩子。
 *
 * <p>默认（不声明）时执行管线按 {@code inputSchema} 做结构校验；需要语义边界
 * （数量、长度、互斥参数等）的工具在契约里声明本接口，管线在校验通过后调用。</p>
 */
@FunctionalInterface
public interface ToolInputValidator {

    ToolInputSchemaValidator.Result validate(Map<String, Object> args);
}
