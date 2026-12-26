package org.wwz.ai.hotspot;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.wwz.ai.application.hotspot.admin.HotspotAuditService;
import org.wwz.ai.application.hotspot.admin.HotspotEvaluationService;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public class HotspotEvaluationImportTest {

    @Test
    public void importsAiHotReportFormatIntoSelectBench() {
        HotspotAdminRepository repository = Mockito.mock(HotspotAdminRepository.class);
        HotspotAuditService audit = Mockito.mock(HotspotAuditService.class);
        Mockito.when(repository.insertSelectbenchRun(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(42L);
        HotspotEvaluationService service = new HotspotEvaluationService(repository, audit);
        Map<String, Object> report = Map.of(
                "meta", Map.of("split", "test", "n", 2, "seed", 7, "promptVersion", "v1"),
                "models", Map.of("group/hy", Map.of(
                        "summary", Map.of("model", "group/hy", "n", 2, "errors", 0),
                        "cases", List.of(
                                Map.of("caseId", "c1", "title", "OpenAI", "gold", "select",
                                        "decision", "select", "score", 88.5),
                                Map.of("caseId", "c2", "title", "Other", "gold", "reject",
                                        "decision", "reject", "error", "timeout")))));

        Map<String, Object> result = service.importRun(report, "tester", "req-1");

        Assert.assertEquals(42L, result.get("runId"));
        Assert.assertEquals(2, result.get("results"));
        Assert.assertEquals(List.of("group/hy"), result.get("models"));
        ArgumentCaptor<Object> modelsCaptor = ArgumentCaptor.forClass(Object.class);
        ArgumentCaptor<Object> summaryCaptor = ArgumentCaptor.forClass(Object.class);
        Mockito.verify(repository).insertSelectbenchRun(
                Mockito.eq("report"), Mockito.eq("test"), Mockito.eq(2), Mockito.eq(7L),
                Mockito.eq("v1"), modelsCaptor.capture(), summaryCaptor.capture(),
                Mockito.eq("tester"));
        Assert.assertEquals(List.of("group/hy"), modelsCaptor.getValue());
        Assert.assertTrue(summaryCaptor.getValue() instanceof Map<?, ?>);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<HotspotAdminRepository.SelectBenchResult>> resultsCaptor =
                ArgumentCaptor.forClass(List.class);
        Mockito.verify(repository).insertSelectbenchResults(Mockito.eq(42L), resultsCaptor.capture());
        List<HotspotAdminRepository.SelectBenchResult> rows = resultsCaptor.getValue();
        Assert.assertEquals(2, rows.size());
        Assert.assertEquals(new BigDecimal("88.5"), rows.get(0).score());
        Assert.assertEquals("timeout", rows.get(1).error());
        Mockito.verify(audit).record(Mockito.eq("tester"), Mockito.eq("evaluation.import"),
                Mockito.eq("evaluation:42"), Mockito.anyString(), Mockito.isNull(),
                Mockito.any(), Mockito.eq("req-1"));
    }

    @Test
    public void rejectsConflictingGoldAcrossModels() {
        HotspotAdminRepository repository = Mockito.mock(HotspotAdminRepository.class);
        HotspotEvaluationService service = new HotspotEvaluationService(
                repository, Mockito.mock(HotspotAuditService.class));
        Map<String, Object> report = Map.of("models", Map.of(
                "m1", Map.of("summary", Map.of("n", 1),
                        "cases", List.of(Map.of("caseId", "c1", "gold", "select"))),
                "m2", Map.of("summary", Map.of("n", 1),
                        "cases", List.of(Map.of("caseId", "c1", "gold", "reject")))));

        try {
            service.importRun(report, "tester", null);
            Assert.fail("conflicting gold must be rejected");
        } catch (HotspotException expected) {
            Assert.assertTrue(expected.getMessage().contains("conflicting gold"));
        }
        Mockito.verifyNoInteractions(repository);
    }
}
