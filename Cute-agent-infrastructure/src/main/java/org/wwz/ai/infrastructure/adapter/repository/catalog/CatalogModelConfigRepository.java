package org.wwz.ai.infrastructure.adapter.repository.catalog;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Repository;
import org.wwz.ai.domain.agent.catalog.model.AiClientModelConfig;
import org.wwz.ai.domain.agent.catalog.port.IAiClientModelConfigRepository;
import org.wwz.ai.infrastructure.dao.catalog.IAiClientModelConfigDao;
import org.wwz.ai.infrastructure.dao.po.catalog.AiClientModelPO;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.Optional;

/** 模型配置仓储适配器。 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class CatalogModelConfigRepository implements IAiClientModelConfigRepository {
    private final IAiClientModelConfigDao dao;

    public boolean insert(AiClientModelConfig c) { return dao.insert(toPO(c)) > 0; }
    public boolean updateById(AiClientModelConfig c) { return dao.updateById(toPO(c)) > 0; }
    public boolean updateByModelId(AiClientModelConfig c) { return dao.updateByModelId(toPO(c)) > 0; }
    public boolean deleteById(Long id) { return dao.deleteById(id) > 0; }
    public boolean deleteByModelId(String id) { return dao.deleteByModelId(id) > 0; }
    public Optional<AiClientModelConfig> findById(Long id) { return Optional.ofNullable(toModel(dao.queryById(id))); }
    public Optional<AiClientModelConfig> findByModelId(String id) { return Optional.ofNullable(toModel(dao.queryByModelId(id))); }
    public List<AiClientModelConfig> findAllByModelId(String id) { return toModels(dao.queryAllByModelId(id)); }
    public List<AiClientModelConfig> findByApiId(String id) { return toModels(dao.queryByApiId(id)); }
    public List<AiClientModelConfig> findByModelType(String type) { return toModels(dao.queryByModelType(type)); }
    public List<AiClientModelConfig> findEnabled(int limit) {
        int normalized = normalizeLimit(limit);
        List<AiClientModelConfig> rows = toModels(dao.queryEnabledLimit(normalized));
        if (rows.size() >= normalized) {
            log.warn("aiClientModel.findEnabled reached limit={}；可能仍有未返回行", normalized);
        }
        return rows;
    }

    public List<AiClientModelConfig> findAll(int offset, int limit) {
        int normalized = normalizeLimit(limit);
        List<AiClientModelConfig> rows = toModels(dao.queryPage(Math.max(offset, 0), normalized));
        if (rows.size() >= normalized) {
            log.warn("aiClientModel.findAll reached limit offset={} limit={}；可能仍有未返回行",
                    Math.max(offset, 0), normalized);
        }
        return rows;
    }

    /** spec 034 第 6 批：探测执行落 runtime_work_items（probe）并写 events，失败不阻断探测结果。 */
    @Override
    public void recordProbeWorkItem(AiClientModelConfig model, boolean ok, long durationMs) {
        String workId = "probe-" + UUID.randomUUID();
        LocalDateTime now = model.getResponsesProbeAt() == null
                ? LocalDateTime.now() : model.getResponsesProbeAt();
        try {
            dao.insertProbeWorkItem(workId, model.getModelId(), model.getApiId(),
                    model.getResponsesProbeStatus(), ok ? "completed" : "failed",
                    ok ? null : model.getResponsesProbeError(), durationMs, now);
            dao.insertProbeEvent(workId, model.getModelId(), model.getApiId(),
                    model.getResponsesProbeStatus(), now);
        } catch (RuntimeException e) {
            log.warn("模型探测 work item 记录失败 modelId={}: {}", model.getModelId(), e.toString());
        }
    }

    private static int normalizeLimit(int limit) {
        return limit <= 0 ? DEFAULT_LIST_LIMIT : Math.min(limit, DEFAULT_LIST_LIMIT);
    }

    private static AiClientModelPO toPO(AiClientModelConfig c) {
        return AiClientModelPO.builder().id(c.getId()).modelId(c.getModelId()).apiId(c.getApiId()).modelName(c.getModelName())
                .modelType(c.getModelType()).modelUsage(c.getModelUsage()).supportsThinking(c.getSupportsThinking())
                .supportsImage(c.getSupportsImage())
                .responsesProbeStatus(c.getResponsesProbeStatus()).responsesProbeAt(c.getResponsesProbeAt())
                .responsesProbeError(c.getResponsesProbeError())
                .contextWindow(c.getContextWindow()).status(c.getStatus()).createTime(c.getCreateTime())
                .updateTime(c.getUpdateTime()).build();
    }

    private static AiClientModelConfig toModel(AiClientModelPO p) {
        if (p == null) return null;
        return AiClientModelConfig.builder().id(p.getId()).modelId(p.getModelId()).apiId(p.getApiId()).modelName(p.getModelName())
                .modelType(p.getModelType()).modelUsage(p.getModelUsage()).supportsThinking(p.getSupportsThinking())
                .supportsImage(p.getSupportsImage())
                .responsesProbeStatus(p.getResponsesProbeStatus()).responsesProbeAt(p.getResponsesProbeAt())
                .responsesProbeError(p.getResponsesProbeError())
                .contextWindow(p.getContextWindow()).status(p.getStatus()).createTime(p.getCreateTime())
                .updateTime(p.getUpdateTime()).build();
    }

    private static List<AiClientModelConfig> toModels(List<AiClientModelPO> rows) {
        return rows == null ? List.of() : rows.stream().map(CatalogModelConfigRepository::toModel).toList();
    }
}
