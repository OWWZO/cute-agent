package org.wwz.ai.application.hotspot.admin;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.agent.catalog.model.CatalogModel;
import org.wwz.ai.domain.agent.runtime.llm.LlmModelCatalog;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 模型与用量后台：复用 Cute-agent 模型目录，切换只写能力覆盖设置，不影响进行中的任务。
 */
@Service
public class HotspotAdminModelService {

    private final HotspotAdminRepository adminRepository;
    private final HotspotModelSettingService modelSettingService;
    private final HotspotSettingService settingService;
    private final HotspotAuditService auditService;
    private final LlmModelCatalog modelCatalog;

    public HotspotAdminModelService(HotspotAdminRepository adminRepository,
                                    HotspotModelSettingService modelSettingService,
                                    HotspotSettingService settingService,
                                    HotspotAuditService auditService,
                                    LlmModelCatalog modelCatalog) {
        this.adminRepository = adminRepository;
        this.modelSettingService = modelSettingService;
        this.settingService = settingService;
        this.auditService = auditService;
        this.modelCatalog = modelCatalog;
    }

    public Map<String, Object> overview(int days) {
        int window = Math.max(1, Math.min(90, days));
        Instant since = Instant.now().minus(Duration.ofDays(window));
        List<HotspotAdminRepository.ModelUsageRow> rows = adminRepository.modelUsageRows(since);
        Map<String, UsageAccumulator> byCapability = new LinkedHashMap<>();
        Map<String, UsageAccumulator> byModel = new LinkedHashMap<>();
        for (HotspotAdminRepository.ModelUsageRow row : rows) {
            String capability = HotspotModelSettingService.capabilityOfPurpose(row.purpose());
            byCapability.computeIfAbsent(capability, key -> new UsageAccumulator())
                    .add(row.model(), row);
            byModel.computeIfAbsent(row.model() + "|" + row.purpose(), key -> new UsageAccumulator())
                    .add(row.model(), row);
        }
        List<Map<String, Object>> capabilities = new ArrayList<>();
        for (String capability : HotspotModelSettingService.CAPABILITIES) {
            Optional<String> override = modelSettingService.override(capability);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("capability", capability);
            item.put("currentModel", override.orElse("default"));
            item.put("source", override.isPresent() ? "setting" : "default");
            item.put("fallback", "Cute-agent 模型目录默认与备用模型");
            UsageAccumulator acc = byCapability.getOrDefault(capability, new UsageAccumulator());
            item.put("usage", acc.toMap());
            capabilities.add(item);
        }
        List<Map<String, Object>> usage = new ArrayList<>();
        for (Map.Entry<String, UsageAccumulator> entry : byModel.entrySet()) {
            Map<String, Object> row = entry.getValue().toMap();
            row.put("model", entry.getKey().substring(0, entry.getKey().indexOf('|')));
            row.put("purpose", entry.getKey().substring(entry.getKey().indexOf('|') + 1));
            usage.add(row);
        }
        List<Map<String, Object>> catalog = new ArrayList<>();
        List<CatalogModel> models = modelCatalog.listUserSelectableModels();
        if (models != null) {
            for (CatalogModel model : models) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("modelId", model.getModelId());
                item.put("modelName", model.getModelName());
                item.put("modelType", model.getModelType());
                item.put("supportsImage", model.getSupportsImage());
                item.put("contextWindow", model.getContextWindow());
                catalog.add(item);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("days", window);
        out.put("generatedAt", Instant.now());
        out.put("capabilities", capabilities);
        out.put("usage", usage);
        out.put("catalog", catalog);
        out.put("history", adminRepository.listAudit("model.", 20));
        return out;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> switchModel(String capability, Map<String, Object> body,
                                           String actor, String requestId) {
        if (!HotspotModelSettingService.CAPABILITIES.contains(capability)) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "未知模型能力：" + capability);
        }
        String reason = HotspotAdminParams.requireReason(body);
        String model = HotspotAdminParams.text(body, "model");
        if (model != null && model.isBlank()) {
            model = null;
        }
        if (model != null && !"embedding".equals(capability)
                && !modelCatalog.isUserSelectableModel(model)) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "模型不在可选目录中：" + model);
        }
        if (model != null && "embedding".equals(capability) && model.length() > 128) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "embedding 模型名过长");
        }
        String before = modelSettingService.override(capability).orElse(null);
        settingService.put(HotspotModelSettingService.settingKey(capability), model, actor);
        auditService.record(actor, "model.switch", "model:" + capability, reason,
                Map.of("model", before == null ? "default" : before),
                Map.of("model", model == null ? "default" : model), requestId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("capability", capability);
        out.put("model", model == null ? "default" : model);
        out.put("previous", before == null ? "default" : before);
        return out;
    }

    private static final class UsageAccumulator {
        private long calls;
        private long succeeded;
        private long failed;
        private long unknown;
        private long promptTokens;
        private long completionTokens;
        private final List<Integer> latencies = new ArrayList<>();

        void add(String model, HotspotAdminRepository.ModelUsageRow row) {
            calls++;
            String status = row.status() == null ? "" : row.status();
            switch (status) {
                case "received" -> succeeded++;
                case "failed" -> failed++;
                case "unknown" -> unknown++;
                default -> {
                }
            }
            if (row.latencyMs() != null) {
                latencies.add(row.latencyMs());
            }
            Object usage = row.usage();
            if (usage instanceof Map<?, ?> map) {
                promptTokens += number(map.get("promptTokens"));
                completionTokens += number(map.get("completionTokens"));
            }
        }

        Map<String, Object> toMap() {
            List<Integer> sorted = new ArrayList<>(latencies);
            sorted.sort(Integer::compareTo);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("calls", calls);
            out.put("succeeded", succeeded);
            out.put("failed", failed);
            out.put("unknown", unknown);
            out.put("p50Ms", percentile(sorted, 50));
            out.put("p95Ms", percentile(sorted, 95));
            out.put("promptTokens", promptTokens);
            out.put("completionTokens", completionTokens);
            return out;
        }

        private static long number(Object value) {
            return value instanceof Number number ? number.longValue() : 0L;
        }

        private static long percentile(List<Integer> sorted, int percent) {
            if (sorted.isEmpty()) {
                return 0;
            }
            int index = (int) Math.floor((sorted.size() - 1) * percent / 100.0);
            return sorted.get(Math.max(0, Math.min(sorted.size() - 1, index)));
        }
    }
}
