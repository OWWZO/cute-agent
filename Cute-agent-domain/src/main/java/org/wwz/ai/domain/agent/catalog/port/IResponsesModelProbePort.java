package org.wwz.ai.domain.agent.catalog.port;

import org.wwz.ai.domain.agent.catalog.model.ModelConnectionTestResult;

/**
 * Responses 模型级真实探测端口。
 *
 * <p>探测必须使用目标模型发出一次极小、无工具的 Responses 请求，不能只用 API
 * 连通性或配置字段判断模型能力。</p>
 */
public interface IResponsesModelProbePort {

    ModelConnectionTestResult probe(String modelReference);
}
