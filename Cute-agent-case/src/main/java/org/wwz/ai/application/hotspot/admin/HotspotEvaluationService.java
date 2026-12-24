package org.wwz.ai.application.hotspot.admin;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.math.BigDecimal;
import java.util.ArrayList;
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
