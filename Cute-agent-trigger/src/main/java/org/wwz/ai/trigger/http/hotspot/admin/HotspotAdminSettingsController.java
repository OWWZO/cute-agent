package org.wwz.ai.trigger.http.hotspot.admin;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.hotspot.admin.HotspotAdminSettingsService;

import java.io.IOException;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping({"/api/hotspot/admin", "/api/feed/admin"})
public class HotspotAdminSettingsController {

    private final HotspotAdminSettingsService service;

    public HotspotAdminSettingsController(HotspotAdminSettingsService service) {
        this.service = service;
    }

    @GetMapping("/settings")
    public ResponseEntity<Response<Map<String, Object>>> settings() {
        return HotspotAdminSupport.ok(service.overview());
    }

    @GetMapping("/budgets")
    public ResponseEntity<Response<List<Map<String, Object>>>> budgets() {
        return HotspotAdminSupport.ok(service.budgets());
    }

    @PatchMapping("/budgets/{service}")
    public ResponseEntity<Response<Map<String, Object>>> patchBudget(
            @PathVariable String service,
            @RequestBody Map<String, Object> body,
            HttpServletRequest request) {
        return HotspotAdminSupport.ok(this.service.patchBudget(service, body,
                HotspotAdminSupport.actor(request), HotspotAdminSupport.requestId(request)));
    }

    @GetMapping("/notifications/targets")
    public ResponseEntity<Response<List<Map<String, Object>>>> notifyTargets() {
        return HotspotAdminSupport.ok(service.notifyTargets());
    }

    @PatchMapping("/notifications/targets/{key}")
    public ResponseEntity<Response<Map<String, Object>>> patchNotifyTarget(
            @PathVariable String key,
            @RequestBody Map<String, Object> body,
            HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.patchNotifyTarget(key, body,
                HotspotAdminSupport.actor(request), HotspotAdminSupport.requestId(request)));
    }

    @PutMapping("/settings/contact/{slot}")
    public ResponseEntity<Response<Map<String, Object>>> uploadContact(
            @PathVariable String slot,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "reason", required = false) String reason,
            HttpServletRequest request) throws IOException {
        return HotspotAdminSupport.ok(service.uploadContact(slot, file.getBytes(),
                file.getContentType(), HotspotAdminSupport.actor(request),
                HotspotAdminSupport.requestId(request), reason));
    }
}
