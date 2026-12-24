package org.wwz.ai.hotspot.provider;

import com.alibaba.fastjson.JSON;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.admin.HotspotModelSettingService;
import org.wwz.ai.application.hotspot.provider.HotspotReceiptService;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.model.Receipt;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;
import org.wwz.ai.infrastructure.hotspot.provider.HotspotModelGateway;
import org.wwz.ai.infrastructure.hotspot.provider.ProviderFailureClassifier;
import org.wwz.ai.types.hotspot.enums.ReceiptStatus;
import org.wwz.ai.types.hotspot.exception.HotspotFailureKind;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 热点模型调用：复用 Cute-agent 模型目录，同时套上热点专用回执与预算账本。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotModelAdapter implements HotspotModelPort {

    private static final String MODEL_REF = "default";

    private final HotspotModelGateway gateway;
    private final HotspotReceiptService receipts;
    private final HotspotModelSettingService modelSettings;

    public HotspotModelAdapter(HotspotModelGateway gateway, HotspotReceiptService receipts) {
        this(gateway, receipts, null);
    }

    @Autowired
    public HotspotModelAdapter(HotspotModelGateway gateway, HotspotReceiptService receipts,
                               HotspotModelSettingService modelSettings) {
        this.gateway = gateway;
        this.receipts = receipts;
        this.modelSettings = modelSettings;
    }

    @Override
    public ModelCompletion complete(ModelRequest request) {
        String system = request.getSystemPrompt() == null ? "" : request.getSystemPrompt();
        String user = request.getUserPrompt() == null ? "" : request.getUserPrompt();
        String logicalKey = request.getLogicalKey();
        if (logicalKey == null || logicalKey.isBlank()) {
            logicalKey = "llm:" + request.getPurpose() + ":" + request.getSubject() + ":"
                    + HotspotJson.sha256(String.valueOf(request.getPromptVersion()) + "|"
                    + system + "|" + user + "|" + request.getTemperature());
        }
        String modelRef = modelSettings == null ? MODEL_REF
                : modelSettings.resolveModelRef(HotspotModelSettingService.capabilityOfPurpose(request.getPurpose()));
        String modelName = gateway.resolveModelName(modelRef);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("promptVersion", request.getPromptVersion());
        summary.put("systemHash", HotspotJson.sha256(system));
        summary.put("userHash", HotspotJson.sha256(user));
        summary.put("userChars", user.length());
        summary.put("temperature", request.getTemperature());
        HotspotReceiptService.AttemptHandle handle = receipts.begin(
                HotspotReceiptService.ReceiptRequest.builder()
                        .logicalKey(logicalKey)
                        .service("llm")
                        .model(modelName)
                        .purpose(request.getPurpose())
                        .subject(request.getSubject())
                        .request(summary)
                        .build());
        if (handle.isReplayed()) {
            ModelCompletion replayed = completionOf(handle.getReceipt());
            if (handle.getReceipt().getStatus() == ReceiptStatus.RECEIVED) {
                receipts.markCompleted(handle.getReceipt());
            }
            return replayed;
        }
        try {
            HotspotModelGateway.ModelResult result = gateway.complete(
                    String.valueOf(handle.getReceipt().getId()), modelRef,
                    request.getPromptVersion(), system, user, request.getTemperature());
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("content", result.getContent());
            response.put("model", result.getModel());
            response.put("finishReason", result.getFinishReason());
            response.put("usage", result.getUsage());
            Receipt received = receipts.markReceived(handle, response, result.getUsage(), null, null, null);
            receipts.markCompleted(received);
            return ModelCompletion.builder()
                    .receiptId(received.getId())
                    .model(received.getModel())
                    .content(result.getContent())
                    .finishReason(result.getFinishReason())
                    .usage(result.getUsage())
                    .build();
        } catch (RuntimeException e) {
            HotspotFailureKind kind = ProviderFailureClassifier.classify("llm", e);
            if (kind == HotspotFailureKind.UNKNOWN) {
                receipts.markUnknown(handle, HotspotPaidCallAdapter.truncate(e));
            } else {
                receipts.fail(handle, HotspotPaidCallAdapter.truncate(e), kind);
            }
            throw e;
        }
    }

    private static ModelCompletion completionOf(Receipt receipt) {
        Map<?, ?> response = receipt.getResponse() instanceof Map<?, ?> map
                ? map : Map.of();
        Object content = response.get("content");
        Object model = response.get("model");
        Object finishReason = response.get("finishReason");
        return ModelCompletion.builder()
                .receiptId(receipt.getId())
                .model(model == null ? receipt.getModel() : String.valueOf(model))
                .content(content == null ? null : content instanceof String text ? text : JSON.toJSONString(content))
                .finishReason(finishReason == null ? null : String.valueOf(finishReason))
                .usage(response.get("usage"))
                .build();
    }
}
