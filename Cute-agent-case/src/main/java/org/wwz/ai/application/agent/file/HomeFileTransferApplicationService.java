package org.wwz.ai.application.agent.file;

import com.alibaba.fastjson.JSON;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.TaskScheduler;
import jakarta.annotation.PostConstruct;
import java.time.Duration;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.adapter.port.FileRecordPort;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.adapter.port.HomeTransferTicket;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 文件直连传输应用服务（阶段3，5.8）：控制过 Java、字节直连 Python。
 * 申请票建 file_record(pending) 并签票；前端直传后调确认，Java 经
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

    public HomeFileTransferApplicationService(
            FileRecordPort fileRecordPort,
            HomeFileClient homeFileClient,
            CuteConfig cuteConfig,
            @Value("${cute.tool.shared-secret:}") String sharedSecret,
            @Value("${cute.events.internal-secret:}") String internalSecret,
            @Value("${cute.home.transfer-base-url:}") String transferBaseUrl,
            TaskScheduler taskScheduler) {
        this.fileRecordPort = fileRecordPort;
        this.homeFileClient = homeFileClient;
        this.cuteConfig = cuteConfig;
        this.sharedSecret = StringUtils.defaultIfBlank(sharedSecret, internalSecret);
        this.transferBaseUrl = transferBaseUrl;
        this.taskScheduler = taskScheduler;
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
        String homePath = switch (purpose) {
            case "attachment" -> "workspace/uploads/" + fileId + "-" + safeName;
            case "skill", "skill-parse" -> "";
            case "avatar" -> "workspace/avatars/" + fileId + "-" + safeName;
            default -> "workspace/uploads/" + fileId + "-" + safeName;
        };
        fileRecordPort.insert(FileRecordPort.FileRecord.builder()
                .id(fileId).ownerId(ownerId).purpose(purpose).sessionId(sessionId)
                .name(safeName).homePath(homePath).size(size).status("pending")
                .build());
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

    /**
     * 前端确认传完：Java 不信前端，经 Home API 核实后才标 ready。
     * skill 的 homePath 在安装后才定（skills/<name>），确认时由前端
     * 回传安装结果的 homePath/skillName，Java 核实 SKILL.md 存在。
     */
    public Map<String, Object> confirmUpload(String ownerId, String fileId,
                                             String reportedHomePath, String reportedHash) {
        FileRecordPort.FileRecord record = requireOwned(ownerId, fileId);
        if ("ready".equals(record.getStatus())) {
            return recordMap(record);
        }
        String homePath = StringUtils.defaultIfBlank(reportedHomePath, record.getHomePath());
        if ("skill".equals(record.getPurpose())
                && StringUtils.isNotBlank(homePath) && !homePath.endsWith("SKILL.md")) {
            homePath = homePath + "/SKILL.md";
        }
        if (StringUtils.isBlank(homePath)) {
            fileRecordPort.updateStatus(fileId, "failed", null, null, null,
                    "{\"reason\":\"missing homePath\"}");
            throw new IllegalStateException("确认缺少 homePath，无法核实");
        }
        HomeFileClient.HomeVerify verify = homeFileClient.verify(ownerId, homePath, reportedHash);
        if (!verify.exists()) {
            fileRecordPort.updateStatus(fileId, "expired", homePath, null, null,
                    "{\"reason\":\"not found in home\"}");
            throw new IllegalStateException("Python Home 中查无此文件，已标 expired");
        }
        if (!verify.verified()) {
            fileRecordPort.updateStatus(fileId, "failed", homePath, verify.size(),
                    verify.hash(), "{\"reason\":\"hash/index mismatch\"}");
            throw new IllegalStateException("文件核实未通过（哈希/索引不一致）");
        }
        String metaJson = verify.meta() == null ? null : JSON.toJSONString(verify.meta());
        fileRecordPort.updateStatus(fileId, "ready", homePath, verify.size(),
                verify.hash(), metaJson);
        return recordMap(fileRecordPort.findById(fileId));
    }

    /** 服务端生成物登记：直接 ready（5.7/5.8），不走上传状态机。 */
    public Map<String, Object> registerArtifactRecord(String ownerId, String purpose,
                                                      String sessionId, String name,
                                                      String homePath, Long size, String hash) {
        String fileId = UUID.randomUUID().toString();
        fileRecordPort.insert(FileRecordPort.FileRecord.builder()
                .id(fileId).ownerId(ownerId).purpose(purpose).sessionId(sessionId)
                .name(name).homePath(homePath).size(size).hash(hash).status("ready")
                .build());
        return recordMap(fileRecordPort.findById(fileId));
    }

    /** 签名预览 URL（随数据下发，过期前端找 Java 续签）。 */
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
                if (StringUtils.isBlank(record.getHomePath())) {
                    // skill 落点未知，无法核实：超 1 小时标 expired。
                    if (record.getCreatedAt() != null
                            && record.getCreatedAt().isBefore(LocalDateTime.now().minusHours(1))) {
                        fileRecordPort.updateStatus(record.getId(), "expired",
                                null, null, null, "{\"reason\":\"pending timeout\"}");
                    }
                    continue;
                }
                HomeFileClient.HomeVerify verify = homeFileClient.verify(
                        record.getOwnerId(), record.getHomePath(), record.getHash());
                if (verify.verified()) {
                    fileRecordPort.updateStatus(record.getId(), "ready",
                            record.getHomePath(), verify.size(), verify.hash(),
                            verify.meta() == null ? null : JSON.toJSONString(verify.meta()));
                } else if (!verify.exists()) {
                    fileRecordPort.updateStatus(record.getId(), "expired",
                            record.getHomePath(), null, null,
                            "{\"reason\":\"not found in home\"}");
                }
            } catch (RuntimeException e) {
                log.warn("file_record pending reconcile failed, id={}", record.getId(), e);
            }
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
                cuteConfig == null ? null : cuteConfig.getCodeInterpreterUrl());
        base = StringUtils.trimToEmpty(base);
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base;
    }
}
