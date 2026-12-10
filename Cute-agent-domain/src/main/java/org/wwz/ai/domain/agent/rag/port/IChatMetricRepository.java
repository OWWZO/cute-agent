package org.wwz.ai.domain.agent.rag.port;

import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatMetric;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 业务指标仓储。
 * <p>只返回启用中的指标；空集合入参返回空列表，不返回 null。</p>
 */
public interface IChatMetricRepository {

    /** 按模型编码批量查询启用中的指标。 */
    List<ChatMetric> listEnabledByModels(Collection<String> modelCodes);

    /** 按指标编码批量查询启用中的指标。 */
    List<ChatMetric> listEnabledByCodes(Collection<String> metricCodes);

    /** 管理端列表：可按模型与关键字过滤，包含停用项；条件为空时返回全部。 */
    List<ChatMetric> listForAdmin(String modelCode, String keyword);

    /** 按编码查单条（含停用），用于唯一性校验。 */
    Optional<ChatMetric> findByCode(String metricCode);

    /** 按主键查单条（含停用）。 */
    Optional<ChatMetric> findById(Long id);

    boolean insert(ChatMetric metric);

    boolean update(ChatMetric metric);

    boolean deleteById(Long id);
}
