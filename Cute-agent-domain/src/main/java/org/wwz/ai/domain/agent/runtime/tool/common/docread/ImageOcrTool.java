package org.wwz.ai.domain.agent.runtime.tool.common.docread;

import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolCancellationPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolTimeoutPolicy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 图片云端 OCR 工具。
 * <p>后端 OCR 类型由 cute-tool 配置选择，领域侧只传递工作区文件和 OCR 参数。</p>
 */
public class ImageOcrTool extends AbstractDocReadTool {

    public static final String TOOL_NAME = "image_ocr";

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        long timeoutMs = timeoutSeconds() * 1000L;
        return ToolContracts.readOnly(ToolSideEffectScope.NETWORK, true, true).toBuilder()
                .timeout(ToolTimeoutPolicy.timed(timeoutMs, timeoutMs, false))
                .cancellation(ToolCancellationPolicy.supported(
                        ToolCancellationPolicy.Cleanup.BEST_EFFORT, "图片识别已取消"))
                .build();
    }

    @Override
    protected String endpointPath() {
        return "/v1/tool/image_ocr";
    }

    @Override
    protected long timeoutSeconds() {
        return 320L;
    }

    @Override
    protected String defaultDescription() {
        return "Extract text from an image (PNG/JPG/WEBP/...) via cloud OCR. "
                + "Pass workspace file_path. Optional lang=ch|en|ch_en or custom prompt. "
                + "Backend selected by cute-tool OCR_TYPE (vlm-ocr / deepseek-ocr / paddleocr-vl).";
    }

    @Override
    protected Map<String, Object> defaultParams() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("file_path", stringProp("Image path under workspace (png/jpg/jpeg/bmp/webp/tiff/gif)"));
        properties.put("lang", stringProp("Optional language hint: ch | en | ch_en"));
        properties.put("prompt", stringProp("Optional custom OCR instruction (VLM backends)"));
        return objectSchema(properties, List.of("file_path"));
    }
}
