package org.wwz.ai.application.agent.dataquery;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatMetric;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelInfo;
import org.wwz.ai.domain.agent.rag.port.IChatMetricRepository;
import org.wwz.ai.domain.agent.rag.port.IChatModelMetadataRepository;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 指标字典管理应用服务。
 * <p>只做“编码/模型/公式”这类可机械校验的规则；口径是否正确仍由人负责，
 * 因为判断公式业务含义需要外部知识。写入后无需刷新缓存：取数工具每次直接读库。</p>
 */
@Service
@RequiredArgsConstructor
public class ChatMetricAdminApplicationService {

    private static final Pattern METRIC_CODE = Pattern.compile("^[A-Za-z][A-Za-z0-9_]{1,63}$");
    private static final Set<String> AGGREGATIONS = Set.of("sum", "count", "avg", "min", "max");

    private final IChatMetricRepository chatMetricRepository;
    private final IChatModelMetadataRepository chatModelMetadataRepository;

    public List<ChatMetric> list(String modelCode, String keyword) {
        return chatMetricRepository.listForAdmin(modelCode, keyword);
    }

    public boolean create(ChatMetric metric) {
        ChatMetric normalized = normalize(metric);
        if (chatMetricRepository.findByCode(normalized.getMetricCode()).isPresent()) {
            throw new IllegalArgumentException("metricCode 已存在: " + normalized.getMetricCode());
        }
        requireModel(normalized.getModelCode());
        normalized.setStatus(normalized.getStatus() == null ? 1 : normalized.getStatus());
        return chatMetricRepository.insert(normalized);
    }

    public boolean update(ChatMetric metric) {
        if (metric == null || metric.getId() == null) {
            throw new IllegalArgumentException("更新指标必须提供 id");
        }
        ChatMetric existing = chatMetricRepository.findById(metric.getId())
                .orElseThrow(() -> new IllegalArgumentException("指标不存在: " + metric.getId()));
        ChatMetric normalized = normalize(metric);
        if (!normalized.getMetricCode().equalsIgnoreCase(existing.getMetricCode())
                && chatMetricRepository.findByCode(normalized.getMetricCode()).isPresent()) {
            throw new IllegalArgumentException("metricCode 已存在: " + normalized.getMetricCode());
        }
        requireModel(normalized.getModelCode());
        normalized.setStatus(normalized.getStatus() == null ? existing.getStatus() : normalized.getStatus());
        return chatMetricRepository.update(normalized);
    }

    public boolean delete(Long id) {
        if (id == null) {
            throw new IllegalArgumentException("删除指标必须提供 id");
        }
        if (chatMetricRepository.findById(id).isEmpty()) {
            throw new IllegalArgumentException("指标不存在: " + id);
        }
        return chatMetricRepository.deleteById(id);
    }

    private ChatMetric normalize(ChatMetric metric) {
        if (metric == null) {
            throw new IllegalArgumentException("指标内容不能为空");
        }
        ChatMetric normalized = new ChatMetric();
        normalized.setId(metric.getId());
        normalized.setMetricCode(StringUtils.trim(metric.getMetricCode()));
        normalized.setDisplayName(StringUtils.trim(metric.getDisplayName()));
        normalized.setSynonyms(StringUtils.trimToNull(metric.getSynonyms()));
        normalized.setModelCode(StringUtils.trim(metric.getModelCode()));
        normalized.setFormula(StringUtils.trim(metric.getFormula()));
        normalized.setAggregation(normalizeAggregation(metric.getAggregation()));
        normalized.setUnit(StringUtils.trimToNull(metric.getUnit()));
        normalized.setTimeColumn(StringUtils.trimToNull(metric.getTimeColumn()));
        normalized.setDefaultFilter(StringUtils.trimToNull(metric.getDefaultFilter()));
        normalized.setDescription(StringUtils.trimToNull(metric.getDescription()));
        normalized.setStatus(normalizeStatus(metric.getStatus()));

        if (StringUtils.isBlank(normalized.getMetricCode())
                || !METRIC_CODE.matcher(normalized.getMetricCode()).matches()) {
            throw new IllegalArgumentException(
                    "metricCode 必须以字母开头，只含字母/数字/下划线，长度 2～64");
        }
        if (StringUtils.isBlank(normalized.getDisplayName())) {
            throw new IllegalArgumentException("displayName 不能为空");
        }
        if (StringUtils.isBlank(normalized.getModelCode())) {
            throw new IllegalArgumentException("modelCode 不能为空");
        }
        if (StringUtils.isBlank(normalized.getFormula())) {
            throw new IllegalArgumentException("formula 不能为空");
        }
        return normalized;
    }

    private String normalizeAggregation(String aggregation) {
        String value = StringUtils.trimToNull(aggregation);
        if (value == null) {
            return null;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        if (!AGGREGATIONS.contains(lower)) {
            throw new IllegalArgumentException("aggregation 只支持 " + AGGREGATIONS);
        }
        return lower;
    }

    private Integer normalizeStatus(Integer status) {
        if (status == null) {
            return null;
        }
        if (status != 0 && status != 1) {
            throw new IllegalArgumentException("status 只支持 0/1");
        }
        return status;
    }

    private void requireModel(String modelCode) {
        List<ChatModelInfo> models = chatModelMetadataRepository.listDistinctModels(List.of(modelCode));
        if (models == null || models.isEmpty()) {
            throw new IllegalArgumentException("未登记的模型: " + modelCode);
        }
    }
}
