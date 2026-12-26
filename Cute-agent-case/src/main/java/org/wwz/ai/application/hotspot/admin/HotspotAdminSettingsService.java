package org.wwz.ai.application.hotspot.admin;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminPort;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;
import org.wwz.ai.domain.hotspot.model.Budget;
import org.wwz.ai.domain.hotspot.receipt.port.HotspotReceiptPort;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 设置后台：预算、通知目标启停与联系二维码上传。
 */
@Service
public class HotspotAdminSettingsService {

    private static final int MAX_PER_DAY = 1_000_000;
    private static final long MAX_QR_BYTES = 2L * 1024 * 1024;
    private static final Set<String> QR_SLOTS = Set.of("wechatQr", "feishuQr");
    private static final Set<String> IMAGE_TYPES = Set.of(
            "image/png", "image/jpeg", "image/jpg", "image/webp");
    private static final List<NotifyDefault> NOTIFY_DEFAULTS = List.of(
            new NotifyDefault("log", "alert", "log", null, "告警日志"),
            new NotifyDefault("feishu", "content", "feishu_webhook",
                    "FEISHU_PUSH_WEBHOOK_URL", "飞书内容群"),
            new NotifyDefault("dingtalk", "content", "dingtalk_webhook",
                    "DINGTALK_PUSH_WEBHOOK_URL", "钉钉内容群"),
            new NotifyDefault("feishu-reports", "report", "feishu_webhook",
                    "FEISHU_REPORT_WEBHOOK_URL", "飞书日报、周报、月报"));

    private final HotspotAdminRepository adminRepository;
    private final HotspotAdminPort adminPort;
    private final HotspotReceiptPort receiptPort;
    private final HotspotSettingService settingService;
    private final HotspotPublicationRepository publicationRepository;
    private final HotspotAuditService auditService;
    private final HotspotProperties properties;

    public HotspotAdminSettingsService(HotspotAdminRepository adminRepository,
                                       HotspotAdminPort adminPort,
                                       HotspotReceiptPort receiptPort,
                                       HotspotSettingService settingService,
                                       HotspotPublicationRepository publicationRepository,
                                       HotspotAuditService auditService,
                                       HotspotProperties properties) {
        this.adminRepository = adminRepository;
        this.adminPort = adminPort;
        this.receiptPort = receiptPort;
        this.settingService = settingService;
        this.publicationRepository = publicationRepository;
        this.auditService = auditService;
        this.properties = properties;
    }

    public Map<String, Object> overview() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("contact", contactSettings());
        out.put("budgets", budgets());
        out.put("notifyTargets", notifyTargets());
        return out;
    }

    public List<Map<String, Object>> budgets() {
        Map<String, Budget> existing = new LinkedHashMap<>();
        for (Budget budget : adminRepository.listBudgets()) {
            existing.put(budget.getService(), budget);
        }
        for (String service : List.of("llm", "embedding")) {
            existing.putIfAbsent(service, Budget.builder()
                    .service(service)
                    .perMinute(properties.getBudget().getPerMinute())
                    .perHour(properties.getBudget().getPerHour())
                    .perDay(properties.getBudget().getPerDay())
                    .note("默认值")
                    .updatedAt(null)
                    .build());
        }
        Instant now = Instant.now();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Budget budget : existing.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("service", budget.getService());
            row.put("perMinute", budget.getPerMinute());
            row.put("perHour", budget.getPerHour());
            row.put("perDay", budget.getPerDay());
            row.put("note", budget.getNote());
            row.put("updatedAt", budget.getUpdatedAt());
            row.put("usedMinute", receiptPort.countAttemptsSince(budget.getService(), now.minusSeconds(60)));
            row.put("usedHour", receiptPort.countAttemptsSince(budget.getService(), now.minusSeconds(3600)));
            row.put("usedDay", receiptPort.countAttemptsSince(budget.getService(), now.minusSeconds(86400)));
            rows.add(row);
        }
        return rows;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> patchBudget(String service, Map<String, Object> body,
                                           String actor, String requestId) {
        String reason = HotspotAdminParams.requireReason(body);
        Integer perMinute = HotspotAdminParams.integer(body, "perMinute");
        Integer perHour = HotspotAdminParams.integer(body, "perHour");
        Integer perDay = HotspotAdminParams.integer(body, "perDay");
        if (perMinute == null || perHour == null || perDay == null) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "perMinute/perHour/perDay 不能为空");
        }
        if (perMinute < 0 || perHour < 0 || perDay < 0 || perDay > MAX_PER_DAY) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "预算值必须是非负整数且 perDay 不超过 1000000");
        }
        Optional<Budget> before = receiptPort.findBudget(service);
        Budget next = Budget.builder()
                .service(service)
                .perMinute(perMinute)
                .perHour(perHour)
                .perDay(perDay)
                .note(before.map(Budget::getNote).orElse(null))
                .updatedAt(Instant.now())
                .build();
        receiptPort.upsertBudget(next);
        publicationRepository.incrementCacheVersion("settings");
        auditService.record(actor, "budget.update", "budget:" + service, reason,
                before.orElse(null), next, requestId);
        return budgets().stream().filter(row -> service.equals(row.get("service")))
                .findFirst()
                .orElseGet(() -> Map.of("service", service, "perMinute", perMinute,
                        "perHour", perHour, "perDay", perDay));
    }

    public List<Map<String, Object>> notifyTargets() {
        List<HotspotAdminRepository.NotifyTarget> rows = adminRepository.listNotifyTargets();
        Map<String, HotspotAdminRepository.NotifyTarget> byKey = new LinkedHashMap<>();
        for (HotspotAdminRepository.NotifyTarget row : rows) {
            byKey.put(row.key(), row);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (NotifyDefault def : NOTIFY_DEFAULTS) {
            HotspotAdminRepository.NotifyTarget row = byKey.get(def.key());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", def.key());
            item.put("purpose", row == null ? def.purpose() : row.purpose());
            item.put("kind", row == null ? def.kind() : row.kind());
            item.put("enabled", row != null && row.enabled());
            item.put("enabledAt", row == null ? null : row.enabledAt());
            item.put("configRef", row == null || row.configRef() == null
                    ? def.configRef() : row.configRef());
            item.put("note", row == null || row.note() == null ? def.note() : row.note());
            item.put("updatedAt", row == null ? null : row.updatedAt());
            item.put("recentDeliveries", row == null ? 0 : row.recentDeliveries());
            item.put("lastDeliveryAt", row == null ? null : row.lastDeliveryAt());
            out.add(item);
        }
        for (HotspotAdminRepository.NotifyTarget row : rows) {
            if (NOTIFY_DEFAULTS.stream().noneMatch(def -> def.key().equals(row.key()))) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("key", row.key());
                item.put("purpose", row.purpose());
                item.put("kind", row.kind());
                item.put("enabled", row.enabled());
                item.put("enabledAt", row.enabledAt());
                item.put("configRef", row.configRef());
                item.put("note", row.note());
                item.put("updatedAt", row.updatedAt());
                item.put("recentDeliveries", row.recentDeliveries());
                item.put("lastDeliveryAt", row.lastDeliveryAt());
                out.add(item);
            }
        }
        return out;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> patchNotifyTarget(String key, Map<String, Object> body,
                                                 String actor, String requestId) {
        String reason = HotspotAdminParams.requireReason(body);
        Boolean enabled = HotspotAdminParams.bool(body, "enabled");
        if (enabled == null) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "enabled 不能为空");
        }
        NotifyDefault def = NOTIFY_DEFAULTS.stream()
                .filter(item -> item.key().equals(key)).findFirst().orElse(null);
        HotspotAdminRepository.NotifyTarget existing = adminRepository.listNotifyTargets().stream()
                .filter(row -> row.key().equals(key)).findFirst().orElse(null);
        if (def == null && existing == null) {
            throw new HotspotException(HotspotErrorCode.NOT_FOUND, "通知目标不存在：" + key);
        }
        String purpose = existing != null ? existing.purpose() : def.purpose();
        String kind = existing != null ? existing.kind() : def.kind();
        String configRef = existing != null && existing.configRef() != null
                ? existing.configRef() : def == null ? null : def.configRef();
        String note = existing != null && existing.note() != null
                ? existing.note() : def == null ? null : def.note();
        Instant now = Instant.now();
        adminRepository.upsertNotifyTarget(key, purpose, kind, enabled, enabled ? now : null,
                configRef, note);
        auditService.record(actor, "notify.target." + (enabled ? "enable" : "disable"),
                "notify:" + key, reason,
                existing == null ? null : Map.of("enabled", existing.enabled()),
                Map.of("enabled", enabled), requestId);
        return Map.of("key", key, "enabled", enabled, "enabledAt", enabled ? now : null);
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> uploadContact(String slot, byte[] bytes, String contentType,
                                             String actor, String requestId, String reason) {
        if (!QR_SLOTS.contains(slot)) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "未知联系二维码槽位：" + slot);
        }
        if (reason == null || reason.isBlank()) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "reason 不能为空");
        }
        if (bytes == null || bytes.length == 0) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "图片不能为空");
        }
        if (bytes.length > MAX_QR_BYTES) {
            throw new HotspotException(HotspotErrorCode.PAYLOAD_TOO_LARGE, "图片不能超过 2MB");
        }
        String type = contentType == null ? "" : contentType.toLowerCase().split(";", 2)[0].trim();
        if (!IMAGE_TYPES.contains(type)) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "仅支持 PNG/JPEG/WebP 图片");
        }
        int[] size = imageSize(bytes, type);
        if (size[0] < 120 || size[1] < 120) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "图片至少 120×120");
        }
        String extension = switch (type) {
            case "image/png" -> "png";
            case "image/webp" -> "webp";
            default -> "jpg";
        };
        Path dir = Path.of(properties.getMedia().getCacheDir(), "contact");
        String filename = slot + "." + extension;
        try {
            Files.createDirectories(dir);
            Files.write(dir.resolve(filename), bytes);
        } catch (IOException e) {
            throw new HotspotException(HotspotErrorCode.INTERNAL_ERROR, "保存二维码失败", e);
        }
        String before = settingService.get("contact." + slot).map(String::valueOf).orElse(null);
        settingService.put("contact." + slot, filename, actor);
        auditService.record(actor, "settings.contact.upload", "settings:contact:" + slot, reason,
                before == null ? null : Map.of("file", before),
                Map.of("file", filename, "width", size[0], "height", size[1]), requestId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("slot", slot);
        out.put("file", filename);
        out.put("width", size[0]);
        out.put("height", size[1]);
        return out;
    }

    private Map<String, Object> contactSettings() {
        Map<String, Object> contact = new LinkedHashMap<>();
        for (String slot : List.of("wechatQr", "feishuQr")) {
            contact.put(slot, settingService.get("contact." + slot).map(String::valueOf).orElse(null));
        }
        return contact;
    }

    private static int[] imageSize(byte[] bytes, String contentType) {
        try {
            if ("image/webp".equals(contentType)) {
                return webpSize(bytes);
            }
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
            if (image == null) {
                throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "无法解析图片");
            }
            return new int[]{image.getWidth(), image.getHeight()};
        } catch (IOException e) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "无法解析图片", e);
        }
    }

    private static int[] webpSize(byte[] bytes) {
        if (bytes.length < 30 || bytes[0] != 'R' || bytes[1] != 'I' || bytes[2] != 'F' || bytes[3] != 'F'
                || bytes[8] != 'W' || bytes[9] != 'E' || bytes[10] != 'B' || bytes[11] != 'P') {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "无法解析 WebP 图片");
        }
        String chunk = new String(bytes, 12, 4, java.nio.charset.StandardCharsets.US_ASCII);
        if ("VP8X".equals(chunk)) {
            int width = 1 + (bytes[24] & 0xFF) + ((bytes[25] & 0xFF) << 8) + ((bytes[26] & 0xFF) << 16);
            int height = 1 + (bytes[27] & 0xFF) + ((bytes[28] & 0xFF) << 8) + ((bytes[29] & 0xFF) << 16);
            return new int[]{width, height};
        }
        if ("VP8L".equals(chunk) && bytes[20] == 0x2F) {
            int bits = (bytes[21] & 0xFF) | ((bytes[22] & 0xFF) << 8)
                    | ((bytes[23] & 0xFF) << 16) | ((bytes[24] & 0xFF) << 24);
            int width = 1 + (bits & 0x3FFF);
            int height = 1 + ((bits >> 14) & 0x3FFF);
            return new int[]{width, height};
        }
        if ("VP8 ".equals(chunk)) {
            int width = 1 + ((bytes[26] & 0xFF) | ((bytes[27] & 0x3F) << 8));
            int height = 1 + ((bytes[28] & 0xFF) | ((bytes[29] & 0x3F) << 8));
            return new int[]{width, height};
        }
        throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "无法解析 WebP 图片");
    }

    private record NotifyDefault(String key, String purpose, String kind,
                                 String configRef, String note) {
    }
}
