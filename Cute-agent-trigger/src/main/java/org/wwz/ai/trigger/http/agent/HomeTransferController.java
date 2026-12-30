package org.wwz.ai.trigger.http.agent;

import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.application.agent.file.HomeFileTransferApplicationService;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillPackageService;
import org.wwz.ai.types.agent.user.UserRequestContext;
import org.wwz.ai.types.enums.ResponseCode;

import java.util.Map;

/**
 * 文件直连传输入口（阶段3，5.8）：前端封装 uploadFile(file, purpose)
 * 内部走申请票 → 浏览器直传 Python → 本确认核实三步。
 * 附件与 Skill 上传共用同一协议，只差 purpose 与落点。
 */
@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/agent/file/transfer")
public class HomeTransferController {

    private final HomeFileTransferApplicationService transferService;
    private final ConversationSessionAuthorizationService sessionAuthorization;
    private final SkillPackageService skillPackageService;

    @PostMapping("/apply")
    public Response<Map<String, Object>> apply(@RequestBody ApplyBody body) {
        try {
            String userId = UserRequestContext.requireUserId();
            if (body != null && body.getSessionId() != null
                    && !body.getSessionId().isBlank()) {
                sessionAuthorization.ensureSessionAccessible(
                        userId, body.getSessionId(), null);
            }
            return ok(transferService.applyUpload(userId, body.getPurpose(),
                    body.getName(), body.getSize(), body.getSessionId()));
        } catch (Exception e) {
            return fail(e);
        }
    }

    @PostMapping("/confirm")
    public Response<Map<String, Object>> confirm(@RequestBody ConfirmBody body) {
        try {
            String userId = UserRequestContext.requireUserId();
            Map<String, Object> result = transferService.confirmUpload(
                    userId, body.getFileId(), body.getHomePath(), body.getHash());
            if ("skill".equals(result.get("purpose"))) {
                // Skill 装进 Home 后刷新注册表，新会话即可用。
                skillPackageService.reload();
            }
            return ok(result);
        } catch (Exception e) {
            return fail(e);
        }
    }

    /** 签名预览 URL 签发：无票相对路径前端找 Java 换带票 URL（预览票不过期）。 */
    @PostMapping("/preview-url")
    public Response<Map<String, Object>> previewUrl(@RequestBody PreviewBody body) {
        try {
            String userId = UserRequestContext.requireUserId();
            return ok(Map.of("homePath", body.getHomePath(),
                    "previewUrl", transferService.signedPreviewUrl(userId, body.getHomePath())));
        } catch (Exception e) {
            return fail(e);
        }
    }

    private Response<Map<String, Object>> ok(Map<String, Object> data) {
        return Response.<Map<String, Object>>builder()
                .code(ResponseCode.SUCCESS.getCode())
                .info(ResponseCode.SUCCESS.getInfo()).data(data).build();
    }

    private Response<Map<String, Object>> fail(Exception e) {
        log.warn("home transfer failed: {}", e.getMessage());
        return Response.<Map<String, Object>>builder()
                .code(ResponseCode.UN_ERROR.getCode())
                .info(e.getMessage() == null ? ResponseCode.UN_ERROR.getInfo() : e.getMessage())
                .build();
    }

    @Data
    public static class ApplyBody {
        private String purpose;
        private String name;
        private Long size;
        private String sessionId;
    }

    @Data
    public static class ConfirmBody {
        private String fileId;
        private String homePath;
        private String hash;
    }

    @Data
    public static class PreviewBody {
        private String homePath;
    }
}
