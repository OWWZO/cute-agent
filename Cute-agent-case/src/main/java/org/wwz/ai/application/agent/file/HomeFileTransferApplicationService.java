package org.wwz.ai.application.agent.file;

import com.alibaba.fastjson.JSON;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.TaskScheduler;
import jakarta.annotation.PostConstruct;
import java.time.Duration;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.adapter.port.FileRecordPort;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.adapter.port.HomeTransferTicket;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRegistry;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 文件直连传输应用服务（阶段3，5.8）：控制过 Java、字节直连 Python。
 * 申请票建 runtime_resources(pending) 并签票；前端直传后调确认，Java 经
 * Home API 核实哈希才标 ready（不做 Python 回调）；关页面未确认的
 * pending 由定时对账补状态，查无此文件标 expired 并清 staging 孤儿。
 */
@Slf4j
@Service
public class HomeFileTransferApplicationService {

    private final FileRecordPort fileRecordPort;
    private final HomeFileClient homeFileClient;
    private final CuteConfig cuteConfig;
    private final String sharedSecret;
    private final String transferBaseUrl;
    private final TaskScheduler taskScheduler;
    private final ObjectProvider<SkillRegistry> skillRegistryProvider;

    @Autowired
    public HomeFileTransferApplicationService(
            FileRecordPort fileRecordPort,
            HomeFileClient homeFileClient,
            CuteConfig cuteConfig,
            @Value("${cute.tool.shared-secret:}") String sharedSecret,
            @Value("${cute.events.internal-secret:}") String internalSecret,
            @Value("${cute.home.transfer-base-url:}") String transferBaseUrl,
            TaskScheduler taskScheduler,
            ObjectProvider<SkillRegistry> skillRegistryProvider) {
        this.fileRecordPort = fileRecordPort;
        this.homeFileClient = homeFileClient;
        this.cuteConfig = cuteConfig;
        this.sharedSecret = StringUtils.defaultIfBlank(sharedSecret, internalSecret);
        this.transferBaseUrl = transferBaseUrl;
        this.taskScheduler = taskScheduler;
        this.skillRegistryProvider = skillRegistryProvider;
    }

    /** 测试/旧装配构造：无注册表刷新。 */
    public HomeFileTransferApplicationService(
            FileRecordPort fileRecordPort, HomeFileClient homeFileClient,
            CuteConfig cuteConfig, String sharedSecret, String internalSecret,
            String transferBaseUrl, TaskScheduler taskScheduler) {
        this(fileRecordPort, homeFileClient, cuteConfig, sharedSecret, internalSecret,
                transferBaseUrl, taskScheduler, null);
    }

    /** Skill ready 后刷新注册表，新技能免重启可用；失败不挡 ready。 */
    private void refreshSkillRegistry() {
        try {
            SkillRegistry registry = skillRegistryProvider == null
                    ? null : skillRegistryProvider.getIfAvailable();
            if (registry != null) {
                registry.refresh();
            }
        } catch (RuntimeException e) {
            log.warn("skill registry refresh failed", e);
        }
    }

    @PostConstruct
    void scheduleReconcile() {
        if (taskScheduler != null) {
            taskScheduler.scheduleWithFixedDelay(this::reconcilePending,
                    Duration.ofMinutes(5));
        }
    }

    /** 申请上传票：校验 500MB 上限，落点按 purpose 定。 */
    public Map<String, Object> applyUpload(String ownerId, String purpose, String name,
                                           Long size, String sessionId) {
        if (StringUtils.isAnyBlank(ownerId, purpose, name)) {
            throw new IllegalArgumentException("ownerId/purpose/name 不能为空");
        }
        if (size != null && size > HomeTransferTicket.MAX_UPLOAD_BYTES) {
            throw new IllegalArgumentException("单文件上传上限 500MB");
        }
        String fileId = UUID.randomUUID().toString();
        String safeName = name.replace('\\', '/');
        safeName = safeName.substring(safeName.lastIndexOf('/') + 1);
        // Skill 申请时落预期 homePath（包名猜 skill 名）+ 已装快照：
        // 关页面未 confirm 时对账能按名核实 Python 是否真装上，
        // 且不会把申请前就存在的同名技能误报 ready。
        String expectedSkillName = "skill".equals(purpose)
                ? guessSkillName(safeName) : null;
        String homePath = switch (purpose) {
            case "attachment" -> "workspace/uploads/" + fileId + "-" + safeName;
            case "skill" -> expectedSkillName == null ? ""
                    : "skills/" + expectedSkillName + "/SKILL.md";
            case "skill-parse" -> "";
            case "avatar" -> "workspace/avatars/" + fileId + "-" + safeName;
            default -> "workspace/uploads/" + fileId + "-" + safeName;
        };
        String applyMetaJson = "skill".equals(purpose)
                ? skillApplySnapshot(ownerId, expectedSkillName, homePath) : null;
        if (!fileRecordPort.insert(FileRecordPort.FileRecord.builder()
                .id(fileId).ownerId(ownerId).purpose(purpose).sessionId(sessionId)
                .name(safeName).homePath(homePath).size(size).status("pending")
                .metaJson(applyMetaJson)
                .build())) {
            throw new IllegalStateException("runtime_resources 插入冲突，申请上传票失败");
        }
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("kind", "upload");
        claims.put("ownerId", ownerId);
        claims.put("purpose", purpose);
        claims.put("fileId", fileId);
        claims.put("name", safeName);
        claims.put("homePath", homePath);
        if (size != null) {
            claims.put("size", size);
        }
        if (StringUtils.isNotBlank(sessionId)) {
            claims.put("sessionId", sessionId);
        }
        String ticket = HomeTransferTicket.mint(claims, sharedSecret);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("fileId", fileId);
        result.put("homePath", homePath);
        result.put("uploadUrl", baseUrl() + "/v1/home/transfer/upload?ticket=" + ticket);
        result.put("method", "PUT");
        result.put("maxBytes", HomeTransferTicket.MAX_UPLOAD_BYTES);
        return result;
    }

    private static String guessSkillName(String safeName) {
        String base = safeName;
        for (String ext : new String[]{".zip", ".tar.gz", ".tgz", ".tar"}) {
            if (base.toLowerCase().endsWith(ext)) {
                base = base.substring(0, base.length() - ext.length());
                break;
            }
        }
        return base.matches("[A-Za-z0-9][A-Za-z0-9._-]*") ? base : null;
    }

    /** 申请时快照：已装技能名 + 预期落点现有哈希（重装变更判定）。 */
    private String skillApplySnapshot(String ownerId, String expectedSkillName,
                                      String homePath) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("expectedSkillName", expectedSkillName);
        java.util.List<String> existing = new java.util.ArrayList<>();
        String hashBefore = null;
        try {
            for (Map<String, Object> skill : homeFileClient.listSkills(ownerId)) {
                if ("home".equals(skill.get("source")) && skill.get("name") != null) {
                    existing.add(String.valueOf(skill.get("name")));
                }
            }
            if (StringUtils.isNotBlank(homePath)) {
                var verify = homeFileClient.verify(ownerId, homePath, null);
                if (verify.exists()) {
                    hashBefore = verify.hash();
                }
            }
        } catch (RuntimeException e) {
            log.warn("skill apply snapshot failed, ownerId={}", ownerId, e);
        }
        meta.put("existingSkillNames", existing);
        meta.put("expectedHashBefore", hashBefore);
        return JSON.toJSONString(meta);
    }

    /**
     * 前端确认传完：Java 不信前端 homePath，按 record 的 owner/purpose/
     * 预期落点去 Python 核实，路径不符直接拒绝并标 failed。
     * <p>
     * attachment/avatar 的预期落点在申请票时已按 fileId 定死
     * （record.homePath），前端回报只能与之相同或为空；skill 的落点
     * 安装后才定，只接受 {@code skills/<name>/SKILL.md} 形态。
     * 状态迁移全走 pending 的 CAS：ready 重放幂等返回，
     * failed/expired 终态不可再 confirm 转 ready。
     */
    public Map<String, Object> confirmUpload(String ownerId, String fileId,
                                             String reportedHomePath, String reportedHash) {
        FileRecordPort.FileRecord record = requireOwned(ownerId, fileId);
        if ("ready".equals(record.getStatus())) {
            return recordMap(record);
        }
        if (!"pending".equals(record.getStatus())) {
            throw new IllegalStateException(
                    "runtime_resources 已是终态 " + record.getStatus() + "，不能再 confirm");
        }
        String homePath = expectedLanding(record, reportedHomePath);
        HomeFileClient.HomeVerify verify = homeFileClient.verify(ownerId, homePath, reportedHash);
        if (!verify.exists()) {
            transitionOrThrow(fileId, "expired", homePath, null, null,
                    "{\"reason\":\"not found in home\"}");
            throw new IllegalStateException("Python Home 中查无此文件，已标 expired");
        }
        if (!verify.verified()) {
            transitionOrThrow(fileId, "failed", homePath, verify.size(),
                    verify.hash(), "{\"reason\":\"hash/index mismatch\"}");
            throw new IllegalStateException("文件核实未通过（哈希/索引不一致）");
        }
        String metaJson = verify.meta() == null ? null : JSON.toJSONString(verify.meta());
        if (!fileRecordPort.transitionStatus(fileId, "pending", "ready",
                homePath, verify.size(), verify.hash(), metaJson)) {
            // 并发 confirm/对账已先迁走：ready 才算幂等成功，其余如实报错。
            FileRecordPort.FileRecord current = fileRecordPort.findById(fileId);
            if (current != null && "ready".equals(current.getStatus())) {
                return recordMap(current);
            }
            throw new IllegalStateException("runtime_resources 状态已被并发迁移，不能 confirm");
        }
        if ("skill".equals(record.getPurpose())) {
            refreshSkillRegistry();
        }
        return recordMap(fileRecordPort.findById(fileId));
    }

    /** 按 record 定预期落点；与前端回报不符时标 failed 并拒绝。 */
    private String expectedLanding(FileRecordPort.FileRecord record,
                                   String reportedHomePath) {
        String reported = normalizePath(reportedHomePath);
        if ("skill".equals(record.getPurpose())) {
            String candidate = reported;
            if (StringUtils.isNotBlank(candidate) && !candidate.endsWith("/SKILL.md")) {
                candidate = candidate + "/SKILL.md";
            }
            if (candidate == null || !SKILL_LANDING.matcher(candidate).matches()) {
                rejectConfirm(record, "skill landing mismatch");
            }
            return candidate;
        }
        if ("skill-parse".equals(record.getPurpose())) {
            // 解析预览不落正式位置，没有可核实的落点，不接受 confirm。
            rejectConfirm(record, "skill-parse has no landing");
        }
        String expected = normalizePath(record.getHomePath());
        if (StringUtils.isBlank(expected)) {
            rejectConfirm(record, "missing expected homePath");
        }
        if (StringUtils.isNotBlank(reported) && !expected.equals(reported)) {
            rejectConfirm(record, "reported homePath mismatch");
        }
        return expected;
    }

    private void rejectConfirm(FileRecordPort.FileRecord record, String reason) {
        fileRecordPort.transitionStatus(record.getId(), "pending", "failed",
                null, null, null, "{\"reason\":\"" + reason + "\"}");
        throw new IllegalStateException("confirm 落点与 runtime_resources 不符，已拒绝：" + reason);
    }

    private void transitionOrThrow(String fileId, String status, String homePath,
                                   Long size, String hash, String metaJson) {
        if (!fileRecordPort.transitionStatus(fileId, "pending", status,
                homePath, size, hash, metaJson)) {
            throw new IllegalStateException("runtime_resources 状态已被并发迁移，不能 confirm");
        }
    }

    private static String normalizePath(String path) {
        if (StringUtils.isBlank(path)) {
            return null;
        }
        String normalized = path.trim().replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private static final java.util.regex.Pattern SKILL_LANDING =
            java.util.regex.Pattern.compile("skills/[A-Za-z0-9][A-Za-z0-9._-]*/SKILL\\.md");

    /** 服务端生成物登记：直接 ready（5.7/5.8），不走上传状态机。 */
    public Map<String, Object> registerArtifactRecord(String ownerId, String purpose,
                                                      String sessionId, String name,
                                                      String homePath, Long size, String hash) {
        String fileId = UUID.randomUUID().toString();
        if (!fileRecordPort.insert(FileRecordPort.FileRecord.builder()
                .id(fileId).ownerId(ownerId).purpose(purpose).sessionId(sessionId)
                .name(name).homePath(homePath).size(size).hash(hash).status("ready")
                .build())) {
            throw new IllegalStateException("runtime_resources 插入冲突，生成物登记失败");
        }
        return recordMap(fileRecordPort.findById(fileId));
    }

    /** 签名预览 URL（随数据下发，预览票不过期）。 */
    public String signedPreviewUrl(String ownerId, String homePath) {
        return signedPreviewUrl(ownerId, homePath, null);
    }

    /**
     * 带文件版本的签名预览 URL（阶段5）：版本进 URL 作缓存键，
     * 文件改了面板重渲染拿到新 URL 不会命中旧缓存；Python 侧
     * 再以内容哈希 ETag + no-cache 复核，双保险防旧版。
     */
    /** preview ticket alone, for data-carried content URLs (img tags cannot send Authorization). */
    public String previewTicket(String ownerId, String homePath) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("kind", "preview");
        claims.put("ownerId", ownerId);
        claims.put("homePath", homePath);
        return HomeTransferTicket.mint(claims, sharedSecret);
    }

    public String signedPreviewUrl(String ownerId, String homePath, String version) {
        String ticket = previewTicket(ownerId, homePath);
        String url = baseUrl() + "/v1/home/transfer/preview?ticket=" + ticket;
        return StringUtils.isBlank(version)
                ? url
                : url + "&v=" + java.net.URLEncoder.encode(
                        version, java.nio.charset.StandardCharsets.UTF_8);
    }

    /** 带票据的预览入口直达 Python（票据由 Python 验，Java 不解析）。 */
    public String previewUrlWithTicket(String ticket) {
        return baseUrl() + "/v1/home/transfer/preview?ticket=" + ticket;
    }

    /** 关页面未确认对账：超时 pending 去 Python 核实补状态。 */
    public void reconcilePending() {
        // staging 孤儿清理与 pending 对账同周期；失败不挡对账。
        try {
            java.util.Set<String> owners = new java.util.HashSet<>();
            for (FileRecordPort.FileRecord r
                    : fileRecordPort.listPendingBefore(LocalDateTime.now(), 100)) {
                owners.add(r.getOwnerId());
            }
            for (String owner : owners) {
                homeFileClient.cleanupStaging(owner);
            }
        } catch (RuntimeException e) {
            log.warn("staging cleanup failed", e);
        }
        LocalDateTime before = LocalDateTime.now().minusMinutes(10);
        for (FileRecordPort.FileRecord record
                : fileRecordPort.listPendingBefore(before, 100)) {
            try {
                if ("skill".equals(record.getPurpose())) {
                    reconcileSkill(record);
                    continue;
                }
                if (StringUtils.isBlank(record.getHomePath())) {
                    if (record.getCreatedAt() != null
                            && record.getCreatedAt().isBefore(LocalDateTime.now().minusHours(1))) {
                        fileRecordPort.transitionStatus(record.getId(), "pending", "expired",
                                null, null, null, "{\"reason\":\"pending timeout\"}");
                    }
                    continue;
                }
                HomeFileClient.HomeVerify verify = homeFileClient.verify(
                        record.getOwnerId(), record.getHomePath(), record.getHash());
                if (verify.verified()) {
                    fileRecordPort.transitionStatus(record.getId(), "pending", "ready",
                            record.getHomePath(), verify.size(), verify.hash(),
                            verify.meta() == null ? null : JSON.toJSONString(verify.meta()));
                } else if (!verify.exists()) {
                    fileRecordPort.transitionStatus(record.getId(), "pending", "expired",
                            record.getHomePath(), null, null,
                            "{\"reason\":\"not found in home\"}");
                }
            } catch (RuntimeException e) {
                log.warn("runtime_resources pending reconcile failed, id={}", record.getId(), e);
            }
        }
    }

    /**
     * Skill 关页面对账：按申请快照核实 Python 已安装才 ready。
     * 判定：预期名新出现、或有新技能名出现、或预期落点哈希与
     * 申请前不同（重装）；申请前已存在的同名技能不误报。
     * 未装上且未超 1 小时保持 pending，超时 expired。
     */
    private void reconcileSkill(FileRecordPort.FileRecord record) {
        com.alibaba.fastjson.JSONObject meta = null;
        try {
            meta = StringUtils.isBlank(record.getMetaJson()) ? null
                    : JSON.parseObject(record.getMetaJson());
        } catch (RuntimeException ignored) {
            // 旧记录无快照：退化为按预期落点核实。
        }
        String expectedName = meta == null ? guessSkillName(
                StringUtils.defaultString(record.getName()))
                : meta.getString("expectedSkillName");
        java.util.Set<String> existing = new java.util.HashSet<>();
        if (meta != null && meta.getJSONArray("existingSkillNames") != null) {
            meta.getJSONArray("existingSkillNames")
                    .forEach(n -> existing.add(String.valueOf(n)));
        }
        String hashBefore = meta == null ? null : meta.getString("expectedHashBefore");

        Map<String, Object> installed = null;
        for (Map<String, Object> skill : homeFileClient.listSkills(record.getOwnerId())) {
            if (!"home".equals(skill.get("source")) || skill.get("name") == null) {
                continue;
            }
            String name = String.valueOf(skill.get("name"));
            if (name.equals(expectedName) && !existing.contains(name)) {
                installed = skill;
                break;
            }
            if (!existing.contains(name) && installed == null) {
                installed = skill;
            }
        }
        if (installed == null && StringUtils.isNotBlank(record.getHomePath())
                && hashBefore != null) {
            var verify = homeFileClient.verify(
                    record.getOwnerId(), record.getHomePath(), null);
            if (verify.verified() && !hashBefore.equals(verify.hash())) {
                installed = Map.of("name", StringUtils.defaultString(expectedName),
                        "homePath", record.getHomePath());
            }
        }
        if (installed != null) {
            String homePath = String.valueOf(installed.get("homePath"));
            var verify = homeFileClient.verify(record.getOwnerId(), homePath, null);
            if (verify.verified()) {
                Map<String, Object> readyMeta = new LinkedHashMap<>();
                readyMeta.put("skillName", installed.get("name"));
                readyMeta.put("reconciled", true);
                if (fileRecordPort.transitionStatus(record.getId(), "pending", "ready",
                        homePath, verify.size(), verify.hash(),
                        JSON.toJSONString(readyMeta))) {
                    refreshSkillRegistry();
                }
                return;
            }
        }
        if (record.getCreatedAt() != null
                && record.getCreatedAt().isBefore(LocalDateTime.now().minusHours(1))) {
            fileRecordPort.transitionStatus(record.getId(), "pending", "expired",
                    record.getHomePath(), null, null,
                    "{\"reason\":\"skill not installed before timeout\"}");
        }
    }

    private FileRecordPort.FileRecord requireOwned(String ownerId, String fileId) {
        FileRecordPort.FileRecord record = fileRecordPort.findById(fileId);
        if (record == null || !StringUtils.equals(record.getOwnerId(), ownerId)) {
            throw new IllegalArgumentException("fileId 不存在或不属于当前用户");
        }
        return record;
    }

    private Map<String, Object> recordMap(FileRecordPort.FileRecord record) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (record == null) {
            return result;
        }
        result.put("fileId", record.getId());
        result.put("purpose", record.getPurpose());
        result.put("sessionId", record.getSessionId());
        result.put("name", record.getName());
        result.put("homePath", record.getHomePath());
        result.put("size", record.getSize());
        result.put("hash", record.getHash());
        result.put("status", record.getStatus());
        if (StringUtils.isNotBlank(record.getHomePath())
                && "ready".equals(record.getStatus())) {
            result.put("previewUrl", signedPreviewUrl(record.getOwnerId(), record.getHomePath()));
            result.put("downloadUrl", result.get("previewUrl"));
        }
        return result;
    }

    private String baseUrl() {
        String base = StringUtils.defaultIfBlank(transferBaseUrl,
                cuteConfig == null ? null : cuteConfig.getCuteToolUrl());
        base = StringUtils.trimToEmpty(base);
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base;
    }
}
