package org.wwz.ai.infrastructure.adapter.repository.dataquery;

import lombok.RequiredArgsConstructor;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Repository;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatMetric;
import org.wwz.ai.domain.agent.rag.port.IChatMetricRepository;
import org.wwz.ai.infrastructure.dao.cute.chatmodel.ChatMetricMapper;
import org.wwz.ai.infrastructure.dao.po.cute.chatmodel.ChatMetricPO;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 业务指标仓储实现。
 */
@Repository
@RequiredArgsConstructor
public class ChatMetricRepository implements IChatMetricRepository {

    private final ChatMetricMapper chatMetricMapper;

    @Override
    public List<ChatMetric> listEnabledByModels(Collection<String> modelCodes) {
        Set<String> codes = normalized(modelCodes);
        if (codes.isEmpty()) {
            return List.of();
        }
        return toDomain(chatMetricMapper.selectEnabledByModels(codes));
    }

    @Override
    public List<ChatMetric> listEnabledByCodes(Collection<String> metricCodes) {
        Set<String> codes = normalized(metricCodes);
        if (codes.isEmpty()) {
            return List.of();
        }
        return toDomain(chatMetricMapper.selectEnabledByCodes(codes));
    }

    @Override
    public List<ChatMetric> listForAdmin(String modelCode, String keyword) {
        return toDomain(chatMetricMapper.selectAdminList(
                StringUtils.trimToNull(modelCode), StringUtils.trimToNull(keyword)));
    }

    @Override
    public Optional<ChatMetric> findByCode(String metricCode) {
        if (StringUtils.isBlank(metricCode)) {
            return Optional.empty();
        }
        ChatMetricPO row = chatMetricMapper.selectByCode(metricCode.trim());
        return row == null ? Optional.empty() : Optional.of(toDomain(row));
    }

    @Override
    public Optional<ChatMetric> findById(Long id) {
        if (id == null) {
            return Optional.empty();
        }
        ChatMetricPO row = chatMetricMapper.selectById(id);
        return row == null ? Optional.empty() : Optional.of(toDomain(row));
    }

    @Override
    public boolean insert(ChatMetric metric) {
        if (metric == null) {
            return false;
        }
        return chatMetricMapper.insert(toPO(metric)) > 0;
    }

    @Override
    public boolean update(ChatMetric metric) {
        if (metric == null || metric.getId() == null) {
            return false;
        }
        return chatMetricMapper.updateAllById(toPO(metric)) > 0;
    }

    @Override
    public boolean deleteById(Long id) {
        if (id == null) {
            return false;
        }
        return chatMetricMapper.deleteById(id) > 0;
    }

    private List<ChatMetric> toDomain(List<ChatMetricPO> rows) {
        if (CollectionUtils.isEmpty(rows)) {
            return List.of();
        }
        List<ChatMetric> result = new ArrayList<>(rows.size());
        for (ChatMetricPO row : rows) {
            result.add(toDomain(row));
        }
        return result;
    }

    private ChatMetric toDomain(ChatMetricPO po) {
        ChatMetric metric = new ChatMetric();
        metric.setId(po.getId());
        metric.setMetricCode(po.getMetricCode());
        metric.setDisplayName(po.getDisplayName());
        metric.setSynonyms(po.getSynonyms());
        metric.setModelCode(po.getModelCode());
        metric.setFormula(po.getFormula());
        metric.setAggregation(po.getAggregation());
        metric.setUnit(po.getUnit());
        metric.setTimeColumn(po.getTimeColumn());
        metric.setDefaultFilter(po.getDefaultFilter());
        metric.setDescription(po.getDescription());
        metric.setStatus(po.getStatus());
        return metric;
    }

    private ChatMetricPO toPO(ChatMetric metric) {
        return ChatMetricPO.builder()
                .id(metric.getId())
                .metricCode(metric.getMetricCode())
                .displayName(metric.getDisplayName())
                .synonyms(metric.getSynonyms())
                .modelCode(metric.getModelCode())
                .formula(metric.getFormula())
                .aggregation(metric.getAggregation())
                .unit(metric.getUnit())
                .timeColumn(metric.getTimeColumn())
                .defaultFilter(metric.getDefaultFilter())
                .description(metric.getDescription())
                .status(metric.getStatus())
                .build();
    }

    private Set<String> normalized(Collection<String> values) {
        Set<String> normalized = new LinkedHashSet<>();
        if (values == null) {
            return normalized;
        }
        for (String value : values) {
            if (StringUtils.isNotBlank(value)) {
                normalized.add(value.trim());
            }
        }
        return normalized;
    }
}
