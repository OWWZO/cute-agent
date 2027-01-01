package org.wwz.ai.trigger.http.hotspot.admin;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.hotspot.admin.HotspotEvaluationService;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping({"/api/hotspot/admin/evaluations", "/api/feed/admin/evaluations"})
public class HotspotAdminEvaluationController {

    private final HotspotEvaluationService service;

    public HotspotAdminEvaluationController(HotspotEvaluationService service) {
        this.service = service;
    }

    @GetMapping("/runs")
    public ResponseEntity<Response<List<HotspotAdminRepository.SelectBenchRun>>> runs() {
        return HotspotAdminSupport.ok(service.listRuns());
    }

    @GetMapping("/runs/{id}")
    public ResponseEntity<Response<Map<String, Object>>> run(@PathVariable long id) {
        return HotspotAdminSupport.ok(service.getRun(id));
    }

    @PostMapping("/import")
    public ResponseEntity<Response<Map<String, Object>>> importRun(
            @RequestBody Map<String, Object> body, HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.importRun(body, HotspotAdminSupport.actor(request),
                HotspotAdminSupport.requestId(request)));
    }
}
