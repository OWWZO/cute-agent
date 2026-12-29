package org.wwz.ai.trigger.http.agent;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.types.enums.ResponseCode;

import java.util.Map;

/**
 * 对话附件入口（阶段3）：旧 multipart 经 Java 上传已下线，
 * 附件走 {@code /api/agent/file/transfer} 申请票 → 浏览器直传
 * Python → 确认核实，文件字节不经 Java。
 */
@RestController
@RequestMapping("/api/agent/file")
public class AgentFileController {

    @PostMapping("/upload")
    public Response<Map<String, Object>> upload() {
        return Response.<Map<String, Object>>builder()
                .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                .info("附件上传已改直连：请走 /api/agent/file/transfer/apply 申请票后直传")
                .data(Map.of("transferApply", "/api/agent/file/transfer/apply",
                        "transferConfirm", "/api/agent/file/transfer/confirm"))
                .build();
    }
}
