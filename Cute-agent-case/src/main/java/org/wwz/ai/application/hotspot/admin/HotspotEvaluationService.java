package org.wwz.ai.application.hotspot.admin;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SelectBench 后台：导入评测运行结果、查看运行列表与逐案例结果。
 */
@Service
public class HotspotEvaluationService {

    private static final Set<String> GOLD_VALUES = Set.of("select", "reject", "either");

    private final HotspotAdminRepository adminRepository;
    private final HotspotAuditService auditService;

    public HotspotEvaluationService(HotspotAdminRepository adminRepository,
                                    HotspotAuditService auditService) {
        this.adminRepository = adminRepository;
        this.auditService = auditService;
    }

    public List<HotspotAdminRepository.SelectBenchRun> listRuns() {
        return adminRepository.listSelectbenchRuns();
    }

    public Map<String, Object> getRun(long id) {
        HotspotAdminRepository.SelectBenchRun run = adminRepository.findSelectbenchRun(id)
                .orElseThrow(() -> new HotspotException(HotspotErrorCode.NOT_FOUND, "评测运行不存在：" + id));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("run", run);
        out.put("results", adminRepository.listSelectbenchResults(id));
        return out;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> importRun(Map<String, Object> body, String actor, String requestId) {
        if (body != null && body.get("models") instanceof Map<?, ?>
                && !(body.get("results") instanceof List<?>)) {
            String label = HotspotAdminParams.text(body, "label", "report");
            return importReport(body, label, actor, requestId);
        }
        String label = HotspotAdminParams.text(body, "label");
        String split = HotspotAdminParams.text(body, "split");
        Integer sampleSize = HotspotAdminParams.integer(body, "sampleSize");
        Long seed = HotspotAdminParams.longValue(body, "seed");
        String promptVersion = HotspotAdminParams.text(body, "promptVersion");
        Object models = body.get("models");
        Object summary = body.get("summary");
        Object rawResults = body.get("results");
        if (!(rawResults instanceof List<?> resultList)) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "results 必须是数组");
        }
        if (resultList.size() > 5000) {
            throw new HotspotException(HotspotErrorCode.PAYLOAD_TOO_LARGE, "一次最多导入 5000 条结果");
        }
        List<HotspotAdminRepository.SelectBenchResult> results = new ArrayList<>();
        for (Object item : resultList) {
            if (!(item instanceof Map<?, ?> map)) {
                throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "results 元素必须是对象");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> row = (Map<String, Object>) map;
            String model = HotspotAdminParams.requireText(row, "model");
            String caseId = HotspotAdminParams.requireText(row, "caseId");
            String gold = HotspotAdminParams.requireText(row, "gold").toLowerCase();
            if (!GOLD_VALUES.contains(gold)) {
                throw new HotspotException(HotspotErrorCode.INVALID_REQUEST,
                        "gold 只能是 select/reject/either：" + gold);
            }
            BigDecimal score = decimal(row.get("score"));
            results.add(new HotspotAdminRepository.SelectBenchResult(
                    model, caseId, HotspotAdminParams.text(row, "title"),
                    HotspotAdminParams.text(row, "stratum"), gold,
                    HotspotAdminParams.text(row, "decision"), score,
                    HotspotAdminParams.text(row, "relevance"),
                    HotspotAdminParams.text(row, "category"),
                    HotspotAdminParams.text(row, "reason"),
                    HotspotAdminParams.longValue(row, "receiptId"),
                    HotspotAdminParams.text(row, "error")));
        }
        long runId = adminRepository.insertSelectbenchRun(label, split, sampleSize, seed,
                promptVersion, models, summary, actor);
        adminRepository.insertSelectbenchResults(runId, results);
        auditService.record(actor, "evaluation.import", "evaluation:" + runId,
                HotspotAdminParams.text(body, "reason", "import selection benchmark"),
                null, Map.of("runId", runId, "results", results.size()), requestId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runId", runId);
        out.put("results", results.size());
        return out;
    }

    /**
     * 导入 AIHOT 评测脚本产出的报告：{meta, models: {name: {summary, cases}}}。
     */
    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> importReport(Map<String, Object> report, String label,
                                            String actor, String requestId) {
        Map<?, ?> models = report.get("models") instanceof Map<?, ?> map ? map : Map.of();
        List<String> names = new ArrayList<>();
        for (Map.Entry<?, ?> entry : models.entrySet()) {
            if (entry.getValue() instanceof Map<?, ?> model
                    && model.get("summary") instanceof Map<?, ?>) {
                names.add(String.valueOf(entry.getKey()));
            }
        }
        if (names.isEmpty()) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "report has no model summaries");
        }
        Map<String, String> goldByCase = new HashMap<>();
        Map<String, Object> summary = new LinkedHashMap<>();
        List<HotspotAdminRepository.SelectBenchResult> results = new ArrayList<>();
        int sampleSize = 0;
        for (String name : names) {
            Map<?, ?> model = (Map<?, ?>) models.get(name);
            Map<?, ?> modelSummary = (Map<?, ?>) model.get("summary");
            summary.put(name, modelSummary);
            Integer n = intValue(modelSummary.get("n"));
            if (n != null && n > sampleSize) {
                sampleSize = n;
            }
            Object rawCases = model.get("cases");
            if (rawCases == null) {
                continue;
            }
            if (!(rawCases instanceof List<?> cases)) {
                throw new HotspotException(HotspotErrorCode.INVALID_REQUEST,
                        name + ": cases must be an array");
            }
            Set<String> ids = new HashSet<>();
            for (Object raw : cases) {
                if (!(raw instanceof Map<?, ?> row)) {
                    throw new HotspotException(HotspotErrorCode.INVALID_REQUEST,
                            name + ": case must be an object");
                }
                String caseId = text(row.get("caseId"));
                if (caseId == null || caseId.isBlank()) {
                    throw new HotspotException(HotspotErrorCode.INVALID_REQUEST,
                            name + ": caseId must be a non-empty string");
                }
                if (!ids.add(caseId)) {
                    throw new HotspotException(HotspotErrorCode.INVALID_REQUEST,
                            name + ": duplicate caseId " + caseId);
                }
                String gold = text(row.get("gold"));
                gold = gold == null ? null : gold.toLowerCase();
                if (!GOLD_VALUES.contains(gold)) {
                    throw new HotspotException(HotspotErrorCode.INVALID_REQUEST,
                            name + ": " + caseId + ": invalid gold decision");
                }
                String previousGold = goldByCase.putIfAbsent(caseId, gold);
                if (previousGold != null && !previousGold.equals(gold)) {
                    throw new HotspotException(HotspotErrorCode.INVALID_REQUEST,
                            name + ": " + caseId + ": conflicting gold decision across models");
                }
                results.add(new HotspotAdminRepository.SelectBenchResult(
                        name, caseId, text(row.get("title")), text(row.get("stratum")), gold,
                        text(row.get("decision")), decimal(row.get("score")),
                        text(row.get("relevance")), text(row.get("category")),
                        text(row.get("reason")), longValue(row.get("receiptId")),
                        text(row.get("error"))));
            }
        }
        Map<?, ?> meta = report.get("meta") instanceof Map<?, ?> map ? map : Map.of();
        Integer metaN = intValue(meta.get("n"));
        if (metaN != null && metaN > 0) {
            sampleSize = metaN;
        }
        long runId = adminRepository.insertSelectbenchRun(label, text(meta.get("split")),
                sampleSize > 0 ? sampleSize : null, longValue(meta.get("seed")),
                text(meta.get("promptVersion")), names, summary, actor);
        adminRepository.insertSelectbenchResults(runId, results);
        auditService.record(actor, "evaluation.import", "evaluation:" + runId,
                HotspotAdminParams.text(report, "reason", "import evaluation report"),
                null, Map.of("runId", runId, "results", results.size(), "models", names),
                requestId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runId", runId);
        out.put("results", results.size());
        out.put("models", names);
        return out;
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static Integer intValue(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Long longValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static BigDecimal decimal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        try {
            return new BigDecimal(String.valueOf(value));
        } catch (NumberFormatException e) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "score 必须是数字");
        }
    }
}
