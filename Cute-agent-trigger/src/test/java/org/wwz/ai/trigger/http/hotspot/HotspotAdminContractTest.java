package org.wwz.ai.trigger.http.hotspot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.wwz.ai.application.auth.JwtTokenService;
import org.wwz.ai.application.hotspot.admin.HotspotAdminContentService;
import org.wwz.ai.application.hotspot.admin.HotspotAdminFeedbackService;
import org.wwz.ai.application.hotspot.admin.HotspotAdminModelService;
import org.wwz.ai.application.hotspot.admin.HotspotAdminRunsService;
import org.wwz.ai.application.hotspot.admin.HotspotAdminSettingsService;
import org.wwz.ai.application.hotspot.admin.HotspotAdminSourceService;
import org.wwz.ai.application.hotspot.admin.HotspotEvaluationService;
import org.wwz.ai.application.hotspot.admin.HotspotGroupingCorrectionService;
import org.wwz.ai.trigger.http.auth.AuthenticationFilter;
import org.wwz.ai.trigger.http.hotspot.admin.HotspotAdminContentController;
import org.wwz.ai.trigger.http.hotspot.admin.HotspotAdminExceptionHandler;
import org.wwz.ai.trigger.http.hotspot.admin.HotspotAdminGroupingController;
import org.wwz.ai.trigger.http.hotspot.admin.HotspotAdminRunsController;
import org.wwz.ai.trigger.http.hotspot.admin.HotspotAdminSettingsController;
import org.wwz.ai.trigger.http.hotspot.admin.HotspotAdminSourceController;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;
import org.wwz.ai.trigger.http.hotspot.admin.HotspotAdminModelController;
import org.wwz.ai.trigger.http.hotspot.admin.HotspotAdminEvaluationController;
import org.wwz.ai.trigger.http.hotspot.admin.HotspotAdminFeedbackController;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public class HotspotAdminContractTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private HotspotAdminSourceService sourceService;
    private HotspotAdminRunsService runsService;
    private HotspotAdminContentService contentService;
    private HotspotGroupingCorrectionService groupingService;
    private HotspotAdminSettingsService settingsService;
    private HotspotAdminModelService modelService;
    private HotspotEvaluationService evaluationService;
    private HotspotAdminFeedbackService feedbackService;
    private MockMvc mockMvc;

    @Before
    public void setUp() {
        sourceService = Mockito.mock(HotspotAdminSourceService.class);
        runsService = Mockito.mock(HotspotAdminRunsService.class);
        contentService = Mockito.mock(HotspotAdminContentService.class);
        groupingService = Mockito.mock(HotspotGroupingCorrectionService.class);
        settingsService = Mockito.mock(HotspotAdminSettingsService.class);
        modelService = Mockito.mock(HotspotAdminModelService.class);
        evaluationService = Mockito.mock(HotspotEvaluationService.class);
        feedbackService = Mockito.mock(HotspotAdminFeedbackService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new HotspotAdminSourceController(sourceService),
                        new HotspotAdminRunsController(runsService),
                        new HotspotAdminContentController(contentService),
                        new HotspotAdminGroupingController(groupingService),
                        new HotspotAdminSettingsController(settingsService),
                        new HotspotAdminModelController(modelService),
                        new HotspotAdminEvaluationController(evaluationService),
                        new HotspotAdminFeedbackController(feedbackService))
                .setControllerAdvice(new HotspotAdminExceptionHandler())
                .build();
    }

    @Test
    public void sourceListWrapsResponseAndPagination() throws Exception {
        Mockito.when(sourceService.list(Mockito.anyMap())).thenReturn(Map.of(
                "page", 2, "pageSize", 10, "total", 12L, "rows", List.of(),
                "stats", Map.of("total", 12, "enabled", 8, "degraded", 1, "failing", 1),
                "useLabels", List.of("editorial")));
        var result = mockMvc.perform(MockMvcRequestBuilders.get("/api/hotspot/admin/sources")
                        .param("page", "2").param("pageSize", "10"))
                .andReturn().getResponse();
        Assert.assertEquals(200, result.getStatus());
        Assert.assertEquals("no-store", result.getHeader("Cache-Control"));
        JsonNode body = mapper.readTree(result.getContentAsString(StandardCharsets.UTF_8));
        Assert.assertEquals("0000", body.get("code").asText());
        Assert.assertEquals(2, body.get("data").get("page").asInt());
        Assert.assertEquals(12, body.get("data").get("total").asLong());
    }

    @Test
    public void versionConflictReturns409WithStableCode() throws Exception {
        Mockito.when(contentService.override(Mockito.eq("a1"), Mockito.anyMap(),
                        Mockito.anyString(), Mockito.anyString()))
                .thenThrow(new HotspotException(HotspotErrorCode.VERSION_CONFLICT, "版本冲突"));
        var result = mockMvc.perform(MockMvcRequestBuilders.post("/api/hotspot/admin/content/a1/override")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Request-Id", "req-1")
                        .content("{\"version\":0,\"fields\":{\"title\":\"x\"},\"reason\":\"更正\"}")
                        .requestAttr(AuthenticationFilter.AUTHENTICATION_ATTRIBUTE, admin()))
                .andReturn().getResponse();
        Assert.assertEquals(409, result.getStatus());
        JsonNode body = mapper.readTree(result.getContentAsString(StandardCharsets.UTF_8));
        Assert.assertEquals("hotspot_version_conflict", body.get("code").asText());
        Assert.assertEquals("版本冲突", body.get("info").asText());
    }

    @Test
    public void invalidRequestUsesResponseWrapper() throws Exception {
        Mockito.when(sourceService.create(Mockito.anyMap(), Mockito.anyString(), Mockito.anyString()))
                .thenThrow(new HotspotException(HotspotErrorCode.INVALID_REQUEST, "配置不合法"));
        var result = mockMvc.perform(MockMvcRequestBuilders.post("/api/hotspot/admin/sources")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":\"x\"}")
                        .requestAttr(AuthenticationFilter.AUTHENTICATION_ATTRIBUTE, admin()))
                .andReturn().getResponse();
        Assert.assertEquals(400, result.getStatus());
        JsonNode body = mapper.readTree(result.getContentAsString(StandardCharsets.UTF_8));
        Assert.assertEquals("hotspot_invalid_request", body.get("code").asText());
        Assert.assertEquals("配置不合法", body.get("info").asText());
    }

    @Test
    public void retryJobPassesActorAndRequestId() throws Exception {
        Mockito.when(runsService.retry(Mockito.eq(7L), Mockito.anyMap(),
                        Mockito.eq("admin-1"), Mockito.eq("req-retry")))
                .thenReturn(org.wwz.ai.domain.hotspot.model.Job.builder()
                        .id(7L).queue("content.analyze").status(
                                org.wwz.ai.types.hotspot.enums.JobStatus.PENDING).build());
        var result = mockMvc.perform(MockMvcRequestBuilders.post("/api/hotspot/admin/jobs/7/retry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Request-Id", "req-retry")
                        .content("{\"reason\":\"模型恢复\"}")
                        .requestAttr(AuthenticationFilter.AUTHENTICATION_ATTRIBUTE, admin()))
                .andReturn().getResponse();
        Assert.assertEquals(200, result.getStatus());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(runsService).retry(Mockito.eq(7L), captor.capture(),
                Mockito.eq("admin-1"), Mockito.eq("req-retry"));
        Assert.assertEquals("模型恢复", captor.getValue().get("reason"));
    }

    @Test
    public void jobsEndpointReturnsPagination() throws Exception {
        Mockito.when(runsService.listJobs(Mockito.anyMap())).thenReturn(Map.of(
                "page", 1, "pageSize", 20, "total", 3L, "rows", List.of()));
        var result = mockMvc.perform(MockMvcRequestBuilders.get("/api/hotspot/admin/jobs")
                        .param("queue", "content.analyze").param("status", "failed"))
                .andReturn().getResponse();
        Assert.assertEquals(200, result.getStatus());
        JsonNode body = mapper.readTree(result.getContentAsString(StandardCharsets.UTF_8));
        Assert.assertEquals(3, body.get("data").get("total").asLong());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> captor = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(runsService).listJobs(captor.capture());
        Assert.assertEquals("content.analyze", captor.getValue().get("queue"));
    }

    @Test
    public void budgetPatchPassesBodyAndActor() throws Exception {
        Mockito.when(settingsService.patchBudget(Mockito.eq("llm"), Mockito.anyMap(),
                        Mockito.eq("admin-1"), Mockito.anyString()))
                .thenReturn(Map.of("service", "llm", "perMinute", 5));
        var result = mockMvc.perform(MockMvcRequestBuilders.patch("/api/hotspot/admin/budgets/llm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"perMinute\":5,\"perHour\":50,\"perDay\":500,\"reason\":\"降预算\"}")
                        .requestAttr(AuthenticationFilter.AUTHENTICATION_ATTRIBUTE, admin()))
                .andReturn().getResponse();
        Assert.assertEquals(200, result.getStatus());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(settingsService).patchBudget(Mockito.eq("llm"), captor.capture(),
                Mockito.eq("admin-1"), Mockito.anyString());
        Assert.assertEquals(500, ((Number) captor.getValue().get("perDay")).intValue());
    }

    @Test
    public void modelSwitchReturnsPreviousAndCurrent() throws Exception {
        Mockito.when(modelService.switchModel(Mockito.eq("analysis"), Mockito.anyMap(),
                        Mockito.anyString(), Mockito.anyString()))
                .thenReturn(Map.of("capability", "analysis", "model", "gpt-4o", "previous", "default"));
        var result = mockMvc.perform(MockMvcRequestBuilders.patch("/api/hotspot/admin/models/analysis")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"model\":\"gpt-4o\",\"reason\":\"切模型\"}")
                        .requestAttr(AuthenticationFilter.AUTHENTICATION_ATTRIBUTE, admin()))
                .andReturn().getResponse();
        Assert.assertEquals(200, result.getStatus());
        JsonNode body = mapper.readTree(result.getContentAsString(StandardCharsets.UTF_8));
        Assert.assertEquals("gpt-4o", body.get("data").get("model").asText());
    }

    private static JwtTokenService.AuthenticatedAccount admin() {
        Instant now = Instant.now();
        return new JwtTokenService.AuthenticatedAccount("admin-1", "session-1", "ADMIN", now, now.plusSeconds(60));
    }
}
