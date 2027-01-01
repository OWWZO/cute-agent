package org.wwz.ai.trigger.http.hotspot.admin;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.hotspot.admin.HotspotAdminModelService;

import java.util.Map;

@RestController
@RequestMapping({"/api/hotspot/admin/models", "/api/feed/admin/models"})
public class HotspotAdminModelController {

    private final HotspotAdminModelService service;

    public HotspotAdminModelController(HotspotAdminModelService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<Response<Map<String, Object>>> overview(
            @RequestParam(value = "days", defaultValue = "7") int days) {
        return HotspotAdminSupport.ok(service.overview(days));
    }

    @PatchMapping("/{capability}")
    public ResponseEntity<Response<Map<String, Object>>> switchModel(
            @PathVariable String capability,
            @RequestBody Map<String, Object> body,
            HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.switchModel(capability, body,
                HotspotAdminSupport.actor(request), HotspotAdminSupport.requestId(request)));
    }
}
