package org.wwz.ai.application.hotspot.admin;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 反馈后台：列表、状态/类型/备注更新、封禁/解封、截图读取与无痕删除。
 */
@Service
public class HotspotAdminFeedbackService {

    private static final Set<String> STATUSES = Set.of("new", "triaged", "replied", "resolved", "spam");
    private static final Set<String> KINDS = Set.of("bug", "suggestion", "question", "other");

    private final HotspotAdminRepository adminRepository;
    private final HotspotAuditService auditService;
    private final HotspotProperties properties;

    public HotspotAdminFeedbackService(HotspotAdminRepository adminRepository,
                                       HotspotAuditService auditService,
                                       HotspotProperties properties) {
        this.adminRepository = adminRepository;
        this.auditService = auditService;
        this.properties = properties;
    }

    public Map<String, Object> list(Map<String, String> query) {
        int page = HotspotAdminParams.page(query);
        int pageSize = HotspotAdminParams.pageSize(query);
        HotspotAdminRepository.FeedbackFilter filter = new HotspotAdminRepository.FeedbackFilter(
                query.get("status"), query.get("kind"), query.get("q"),
                (page - 1) * pageSize, pageSize);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("page", page);
        out.put("pageSize", pageSize);
        out.put("total", adminRepository.countFeedback(filter));
        List<HotspotAdminRepository.FeedbackRow> rows = adminRepository.searchFeedback(filter);
        out.put("rows", rows);
        return out;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public HotspotAdminRepository.FeedbackRow patch(long id, Map<String, Object> body,
                                                    String actor, String requestId) {
        String reason = HotspotAdminParams.requireReason(body);
        HotspotAdminRepository.FeedbackRow existing = requireFeedback(id);
        Instant expected = versionOf(body);
        if (!expected.equals(existing.updatedAt())) {
            throw new HotspotException(HotspotErrorCode.VERSION_CONFLICT, "反馈已被修改，请刷新后重试");
        }
        String status = HotspotAdminParams.text(body, "status", existing.status());
        String kind = HotspotAdminParams.text(body, "kind", existing.kind());
        String note = body.containsKey("note") ? HotspotAdminParams.text(body, "note") : existing.note();
        if (!STATUSES.contains(status)) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "未知反馈状态：" + status);
        }
        if (!KINDS.contains(kind)) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "未知反馈类型：" + kind);
        }
        if (!adminRepository.updateFeedback(id, status, kind, note, existing.updatedAt())) {
            throw new HotspotException(HotspotErrorCode.VERSION_CONFLICT, "反馈已被修改，请刷新后重试");
        }
        HotspotAdminRepository.FeedbackRow updated = requireFeedback(id);
        auditService.record(actor, "feedback.update", "feedback:" + id, reason, existing, updated, requestId);
        return updated;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> banEmail(long id, Map<String, Object> body, String actor, String requestId) {
        String reason = HotspotAdminParams.requireReason(body);
        HotspotAdminRepository.FeedbackRow feedback = requireFeedback(id);
        Instant expiresAt = HotspotAdminParams.instant(body, "expiresAt");
        adminRepository.upsertBan(feedback.sourceHash(), reason, actor, expiresAt);
        auditService.record(actor, "feedback.ban", "feedback:" + id, reason,
                null, Map.of("sourceHash", feedback.sourceHash(),
                        "expiresAt", expiresAt == null ? "permanent" : expiresAt.toString()), requestId);
        return Map.of("banned", true, "sourceHash", feedback.sourceHash());
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> createBan(Map<String, Object> body, String actor, String requestId) {
        String reason = HotspotAdminParams.requireReason(body);
        String sourceHash = HotspotAdminParams.requireText(body, "sourceHash");
        Instant expiresAt = HotspotAdminParams.instant(body, "expiresAt");
        adminRepository.upsertBan(sourceHash, reason, actor, expiresAt);
        auditService.record(actor, "feedback.ban", "feedback-ban:" + sourceHash, reason,
                null, Map.of("sourceHash", sourceHash,
                        "expiresAt", expiresAt == null ? "permanent" : expiresAt.toString()), requestId);
        return Map.of("banned", true, "sourceHash", sourceHash);
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> deleteBan(String sourceHash, String actor, String requestId) {
        if (!adminRepository.deleteBan(sourceHash)) {
            throw new HotspotException(HotspotErrorCode.NOT_FOUND, "封禁记录不存在");
        }
        auditService.record(actor, "feedback.unban", "feedback-ban:" + sourceHash,
                "manual unban", null, null, requestId);
        return Map.of("unbanned", true, "sourceHash", sourceHash);
    }

    public Screenshot screenshot(long id) {
        HotspotAdminRepository.FeedbackRow feedback = requireFeedback(id);
        String key = feedback.screenshotKey();
        if (key == null || key.isBlank()) {
            throw new HotspotException(HotspotErrorCode.NOT_FOUND, "该反馈没有截图");
        }
        Path file = resolveFeedbackFile(key);
        if (!Files.isRegularFile(file)) {
            throw new HotspotException(HotspotErrorCode.NOT_FOUND, "截图文件不存在");
        }
        try {
            String name = file.getFileName().toString().toLowerCase();
            String contentType = name.endsWith(".png") ? "image/png"
                    : name.endsWith(".webp") ? "image/webp" : "image/jpeg";
            return new Screenshot(Files.readAllBytes(file), contentType);
        } catch (IOException e) {
            throw new HotspotException(HotspotErrorCode.INTERNAL_ERROR, "读取截图失败", e);
        }
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> delete(long id, Map<String, Object> body, String actor, String requestId) {
        String reason = HotspotAdminParams.requireReason(body);
        HotspotAdminRepository.FeedbackRow feedback = requireFeedback(id);
        if (feedback.screenshotKey() != null && !feedback.screenshotKey().isBlank()) {
            try {
                Files.deleteIfExists(resolveFeedbackFile(feedback.screenshotKey()));
            } catch (IOException ignored) {
                // 文件删除失败不影响无痕删除记录本身
            }
        }
        adminRepository.deleteFeedback(id);
        auditService.record(actor, "feedback.delete", "feedback:" + id, reason, feedback, null, requestId);
        return Map.of("deleted", true, "id", id);
    }

    private Path resolveFeedbackFile(String key) {
        String safeName = Path.of(key).getFileName().toString();
        return Path.of(properties.getMedia().getCacheDir(), "feedback").resolve(safeName);
    }

    private HotspotAdminRepository.FeedbackRow requireFeedback(long id) {
        return adminRepository.findFeedback(id)
                .orElseThrow(() -> new HotspotException(HotspotErrorCode.NOT_FOUND, "反馈不存在：" + id));
    }

    private static Instant versionOf(Map<String, Object> body) {
        Object raw = body.get("version");
        if (raw == null || String.valueOf(raw).isBlank()) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "version 不能为空");
        }
        try {
            return Instant.parse(String.valueOf(raw));
        } catch (RuntimeException e) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "version 格式不正确");
        }
    }

    public record Screenshot(byte[] bytes, String contentType) {
    }
}
