package org.wwz.ai.hotspot.provider;

import com.alibaba.fastjson.JSON;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.provider.HotspotReceiptService;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.model.Receipt;
import org.wwz.ai.domain.hotspot.provider.HotspotPaidCallPort;
import org.wwz.ai.infrastructure.hotspot.provider.ProviderFailureClassifier;
import org.wwz.ai.types.hotspot.enums.ReceiptStatus;
import org.wwz.ai.types.hotspot.exception.HotspotFailureKind;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 付费外部请求统一经过回执账本：调用前写 attempt 占预算，结果先落回执再返回业务。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotPaidCallAdapter implements HotspotPaidCallPort {

    private final HotspotReceiptService receipts;

    public HotspotPaidCallAdapter(HotspotReceiptService receipts) {
        this.receipts = receipts;
    }

    @Override
    public PaidCallResult execute(PaidCallRequest request, Supplier<String> call) {
        String logicalKey = request.getLogicalKey();
        if (logicalKey == null || logicalKey.isBlank()) {
            logicalKey = request.getService() + ":" + request.getPurpose() + ":"
                    + HotspotJson.sha256(String.valueOf(request.getSubject()) + "|"
                    + JSON.toJSONString(request.getRequest()));
        }
        HotspotReceiptService.AttemptHandle handle = receipts.begin(
                HotspotReceiptService.ReceiptRequest.builder()
                        .logicalKey(logicalKey)
                        .service(request.getService())
                        .model(request.getModel())
                        .purpose(request.getPurpose())
                        .subject(request.getSubject())
                        .request(request.getRequest())
                        .build());
        if (handle.isReplayed()) {
            String content = contentOf(handle.getReceipt());
            if (handle.getReceipt().getStatus() == ReceiptStatus.RECEIVED) {
                receipts.markCompleted(handle.getReceipt());
            }
            return PaidCallResult.builder()
                    .content(content)
                    .receiptId(handle.getReceipt().getId())
                    .replayed(true)
                    .build();
        }
        try {
            String content = call.get();
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("content", content);
            Receipt received = receipts.markReceived(handle, response, null, null, null, null);
            receipts.markCompleted(received);
            return PaidCallResult.builder()
                    .content(content)
                    .receiptId(received.getId())
                    .replayed(false)
                    .build();
        } catch (RuntimeException e) {
            HotspotFailureKind kind = ProviderFailureClassifier.classify(request.getService(), e);
            if (kind == HotspotFailureKind.UNKNOWN) {
                receipts.markUnknown(handle, truncate(e));
            } else {
                receipts.fail(handle, truncate(e), kind);
            }
            throw e;
        }
    }

    public static String contentOf(Receipt receipt) {
        if (receipt == null || receipt.getResponse() == null) {
            return null;
        }
        if (receipt.getResponse() instanceof Map<?, ?> map) {
            Object content = map.get("content");
            if (content == null) {
                return null;
            }
            return content instanceof String text ? text : JSON.toJSONString(content);
        }
        if (receipt.getResponse() instanceof String text) {
            return text;
        }
        return JSON.toJSONString(receipt.getResponse());
    }

    public static boolean unknownOutcome(Throwable error) {
        return ProviderFailureClassifier.isUnknown(error);
    }

    public static String truncate(Throwable error) {
        if (error == null) {
            return "unknown error";
        }
        String message = error.getMessage();
        return HotspotJson.truncate(message == null || message.isBlank()
                ? error.getClass().getSimpleName() : message, 2000);
    }
}
