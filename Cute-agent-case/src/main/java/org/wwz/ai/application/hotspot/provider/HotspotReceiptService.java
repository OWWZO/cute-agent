package org.wwz.ai.application.hotspot.provider;

import lombok.Builder;
import lombok.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.hotspot.model.Receipt;
import org.wwz.ai.domain.hotspot.model.ReceiptAttempt;
import org.wwz.ai.domain.hotspot.provider.HotspotProviderFailurePolicy;
import org.wwz.ai.domain.hotspot.provider.HotspotProviderHealthPort;
import org.wwz.ai.domain.hotspot.provider.HotspotProviderHealthPort.Permit;
import org.wwz.ai.domain.hotspot.receipt.port.HotspotReceiptPort;
import org.wwz.ai.types.hotspot.enums.CostBasis;
import org.wwz.ai.types.hotspot.enums.ReceiptAttemptOrigin;
import org.wwz.ai.types.hotspot.enums.ReceiptAttemptStatus;
import org.wwz.ai.types.hotspot.enums.ReceiptStatus;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;
import org.wwz.ai.types.hotspot.exception.HotspotFailureKind;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 两层回执与尝试账本：真正发送前先写 attempt 占预算，结果先落回执再写业务。
 */
@Service
public class HotspotReceiptService {

    public static final Duration UNKNOWN_AUTO_RELEASE_AFTER = Duration.ofMinutes(30);
    public static final Duration PENDING_STALE_AFTER = Duration.ofMinutes(10);
    public static final String AUTO_RELEASE_ERROR = "自动放行：结果未知超过 30 分钟，未核对是否计费";

    private final HotspotReceiptPort receiptPort;
    private final HotspotBudgetService budgetService;
    private final HotspotProviderHealthPort providerHealth;

    @Autowired
    public HotspotReceiptService(HotspotReceiptPort receiptPort, HotspotBudgetService budgetService,
                                 HotspotProviderHealthPort providerHealth) {
        this.receiptPort = receiptPort;
        this.budgetService = budgetService;
        this.providerHealth = providerHealth;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public AttemptHandle begin(ReceiptRequest request) {
        Optional<Receipt> existing = receiptPort.findByLogicalKeyForUpdate(request.getLogicalKey());
        if (existing.isPresent()) {
            Receipt receipt = existing.get();
            if ((receipt.getStatus() == ReceiptStatus.COMPLETED
                    || receipt.getStatus() == ReceiptStatus.RECEIVED)
                    && receipt.getResponse() != null) {
                return new AttemptHandle(receipt, null, true);
            }
            if (receipt.getStatus() == ReceiptStatus.UNKNOWN) {
                throw unknownReceipt(receipt);
            }
            if (receipt.getStatus() == ReceiptStatus.PENDING) {
                Instant staleBefore = Instant.now().minus(PENDING_STALE_AFTER);
                if (receipt.getUpdatedAt() != null && !receipt.getUpdatedAt().isBefore(staleBefore)) {
                    throw new HotspotException(HotspotErrorCode.UPSTREAM_UNAVAILABLE,
                            "receipt is still in flight: " + receipt.getLogicalKey());
                }
                Receipt unknown = copyReceipt(receipt)
                        .status(ReceiptStatus.UNKNOWN)
                        .error("placeholder went stale without a recorded result")
                        .updatedAt(Instant.now())
                        .build();
                receiptPort.updateReceipt(unknown);
                throw unknownReceipt(unknown);
            }
        }
        if (providerHealth != null) {
            providerHealth.assertNotStopped(request.getService(), request.getModel());
        }
        budgetService.checkAvailable(request.getService());
        Permit permit = providerHealth == null ? null : providerHealth.enter(request.getService());

        Instant now = Instant.now();
        Receipt receipt = existing.orElseGet(() -> receiptPort.insertReceipt(Receipt.builder()
                .logicalKey(request.getLogicalKey())
                .service(request.getService())
                .model(request.getModel())
                .purpose(request.getPurpose())
                .subject(request.getSubject())
                .status(ReceiptStatus.PENDING)
                .request(request.getRequest())
                .attempts(0)
                .createdAt(now)
                .updatedAt(now)
                .build()));
        int nextAttempt = receipt.getAttempts() + 1;
        Receipt pending = Receipt.builder()
                .id(receipt.getId())
                .logicalKey(receipt.getLogicalKey())
                .service(receipt.getService())
                .model(receipt.getModel())
                .purpose(receipt.getPurpose())
                .subject(receipt.getSubject())
                .status(ReceiptStatus.PENDING)
                .request(receipt.getRequest())
                .response(receipt.getResponse())
                .requestId(receipt.getRequestId())
                .usage(receipt.getUsage())
                .cost(receipt.getCost())
                .currency(receipt.getCurrency())
                .costBasis(receipt.getCostBasis())
                .error(null)
                .attempts(nextAttempt)
                .createdAt(receipt.getCreatedAt())
                .receivedAt(receipt.getReceivedAt())
                .completedAt(receipt.getCompletedAt())
                .updatedAt(now)
                .build();
        receiptPort.updateReceipt(pending);

        ReceiptAttempt attempt = receiptPort.insertAttempt(ReceiptAttempt.builder()
                .receiptId(receipt.getId())
                .attempt(nextAttempt)
                .service(request.getService())
                .model(request.getModel())
                .origin(ReceiptAttemptOrigin.LIVE)
                .status(ReceiptAttemptStatus.PENDING)
                .startedAt(now)
                .autoReleased(false)
                .build());
        return new AttemptHandle(pending, attempt, false, permit);
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Receipt markReceived(AttemptHandle handle, Object response, Object usage,
                                BigDecimal cost, String currency, CostBasis costBasis) {
        Instant now = Instant.now();
        if (handle.getAttempt() != null) {
            ReceiptAttempt received = ReceiptAttempt.builder()
                    .id(handle.getAttempt().getId())
                    .receiptId(handle.getAttempt().getReceiptId())
                    .attempt(handle.getAttempt().getAttempt())
                    .service(handle.getAttempt().getService())
                    .model(handle.getAttempt().getModel())
                    .origin(handle.getAttempt().getOrigin())
                    .status(ReceiptAttemptStatus.RECEIVED)
                    .requestId(handle.getAttempt().getRequestId())
                    .usage(usage)
                    .cost(cost)
                    .currency(currency)
                    .costBasis(costBasis)
                    .latencyMs((int) Duration.between(handle.getAttempt().getStartedAt(), now).toMillis())
                    .startedAt(handle.getAttempt().getStartedAt())
                    .finishedAt(now)
                    .autoReleased(false)
                    .build();
            receiptPort.updateAttempt(received);
        }
        Receipt receipt = Receipt.builder()
                .id(handle.getReceipt().getId())
                .logicalKey(handle.getReceipt().getLogicalKey())
                .service(handle.getReceipt().getService())
                .model(handle.getReceipt().getModel())
                .purpose(handle.getReceipt().getPurpose())
                .subject(handle.getReceipt().getSubject())
                .status(ReceiptStatus.RECEIVED)
                .request(handle.getReceipt().getRequest())
                .response(response)
                .usage(usage)
                .cost(cost)
                .currency(currency)
                .costBasis(costBasis)
                .attempts(handle.getReceipt().getAttempts())
                .createdAt(handle.getReceipt().getCreatedAt())
                .receivedAt(now)
                .updatedAt(now)
                .build();
        receiptPort.updateReceipt(receipt);
        recordProviderSuccess(handle);
        return receipt;
    }

    public void markCompleted(Receipt receipt) {
        Instant now = Instant.now();
        receiptPort.updateReceipt(Receipt.builder()
                .id(receipt.getId())
                .logicalKey(receipt.getLogicalKey())
                .service(receipt.getService())
                .model(receipt.getModel())
                .purpose(receipt.getPurpose())
                .subject(receipt.getSubject())
                .status(ReceiptStatus.COMPLETED)
                .request(receipt.getRequest())
                .response(receipt.getResponse())
                .requestId(receipt.getRequestId())
                .usage(receipt.getUsage())
                .cost(receipt.getCost())
                .currency(receipt.getCurrency())
                .costBasis(receipt.getCostBasis())
                .attempts(receipt.getAttempts())
                .createdAt(receipt.getCreatedAt())
                .receivedAt(receipt.getReceivedAt())
                .completedAt(now)
                .updatedAt(now)
                .build());
    }

    public void fail(AttemptHandle handle, String error) {
        fail(handle, error, HotspotFailureKind.OTHER);
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public void fail(AttemptHandle handle, String error, HotspotFailureKind kind) {
        Instant now = Instant.now();
        if (handle.getAttempt() != null) {
            receiptPort.updateAttempt(ReceiptAttempt.builder()
                    .id(handle.getAttempt().getId())
                    .receiptId(handle.getAttempt().getReceiptId())
                    .attempt(handle.getAttempt().getAttempt())
                    .service(handle.getAttempt().getService())
                    .model(handle.getAttempt().getModel())
                    .origin(handle.getAttempt().getOrigin())
                    .status(ReceiptAttemptStatus.FAILED)
                    .error(error)
                    .startedAt(handle.getAttempt().getStartedAt())
                    .finishedAt(now)
                    .autoReleased(false)
                    .build());
        }
        receiptPort.updateReceipt(Receipt.builder()
                .id(handle.getReceipt().getId())
                .logicalKey(handle.getReceipt().getLogicalKey())
                .service(handle.getReceipt().getService())
                .model(handle.getReceipt().getModel())
                .purpose(handle.getReceipt().getPurpose())
                .subject(handle.getReceipt().getSubject())
                .status(ReceiptStatus.FAILED)
                .error(error)
                .attempts(handle.getReceipt().getAttempts())
                .createdAt(handle.getReceipt().getCreatedAt())
                .updatedAt(now)
                .build());
        recordProviderFailure(handle, kind, error);
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public void markUnknown(AttemptHandle handle, String error) {
        Instant now = Instant.now();
        if (handle.getAttempt() != null) {
            receiptPort.updateAttempt(ReceiptAttempt.builder()
                    .id(handle.getAttempt().getId())
                    .receiptId(handle.getAttempt().getReceiptId())
                    .attempt(handle.getAttempt().getAttempt())
                    .service(handle.getAttempt().getService())
                    .model(handle.getAttempt().getModel())
                    .origin(handle.getAttempt().getOrigin())
                    .status(ReceiptAttemptStatus.UNKNOWN)
                    .error(error)
                    .startedAt(handle.getAttempt().getStartedAt())
                    .finishedAt(now)
                    .autoReleased(false)
                    .build());
        }
        receiptPort.updateReceipt(Receipt.builder()
                .id(handle.getReceipt().getId())
                .logicalKey(handle.getReceipt().getLogicalKey())
                .service(handle.getReceipt().getService())
                .model(handle.getReceipt().getModel())
                .purpose(handle.getReceipt().getPurpose())
                .subject(handle.getReceipt().getSubject())
                .status(ReceiptStatus.UNKNOWN)
                .error(error)
                .attempts(handle.getReceipt().getAttempts())
                .createdAt(handle.getReceipt().getCreatedAt())
                .updatedAt(now)
                .build());
        recordProviderFailure(handle, HotspotFailureKind.UNKNOWN, error);
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public int markStalePending() {
        List<Receipt> stale = receiptPort.findStalePending(
                Instant.now().minus(PENDING_STALE_AFTER), 200);
        int marked = 0;
        for (Receipt receipt : stale) {
            if (receiptPort.markPendingReceiptUnknown(receipt.getId(),
                    "placeholder went stale without a recorded result") > 0) {
                receiptPort.markPendingAttemptsUnknown(receipt.getId(),
                        "placeholder went stale without a recorded result");
                marked++;
            }
        }
        return marked;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public int autoReleaseUnknown() {
        List<ReceiptAttempt> unknown = receiptPort.findUnknownBefore(
                Instant.now().minus(UNKNOWN_AUTO_RELEASE_AFTER), 200);
        int released = 0;
        for (ReceiptAttempt attempt : unknown) {
            if (receiptPort.autoReleaseAttempt(attempt.getId(), AUTO_RELEASE_ERROR) > 0) {
                receiptPort.markReceiptFailedIfUnknown(attempt.getReceiptId(), AUTO_RELEASE_ERROR);
                released++;
            }
        }
        return released;
    }

    private void recordProviderSuccess(AttemptHandle handle) {
        if (providerHealth == null || handle.getPermit() == null) {
            return;
        }
        Receipt receipt = handle.getReceipt();
        providerHealth.recordHealth(receipt.getService(), handle.getPermit(), false);
        if (handle.getAttempt() != null && handle.getAttempt().getStartedAt() != null) {
            providerHealth.clearStopAfterSuccess(receipt.getService(), receipt.getModel(),
                    handle.getAttempt().getStartedAt());
        }
    }

    private void recordProviderFailure(AttemptHandle handle, HotspotFailureKind kind, String error) {
        if (providerHealth == null || handle.getPermit() == null) {
            return;
        }
        Receipt receipt = handle.getReceipt();
        providerHealth.recordHealth(receipt.getService(), handle.getPermit(),
                kind != HotspotFailureKind.REFUSED);
        if (kind == HotspotFailureKind.REFUSED
                && HotspotProviderFailurePolicy.providerSpendingRefused(receipt.getService(), error)) {
            providerHealth.stopForRefusal(receipt.getService(), receipt.getModel());
        }
    }

    @Value
    @Builder
    public static class ReceiptRequest {
        String logicalKey;
        String service;
        String model;
        String purpose;
        String subject;
        Object request;
    }

    public static class AttemptHandle {
        private final Receipt receipt;
        private final ReceiptAttempt attempt;
        private final boolean replayed;
        private final Permit permit;

        public AttemptHandle(Receipt receipt, ReceiptAttempt attempt, boolean replayed) {
            this(receipt, attempt, replayed, null);
        }

        public AttemptHandle(Receipt receipt, ReceiptAttempt attempt, boolean replayed, Permit permit) {
            this.receipt = receipt;
            this.attempt = attempt;
            this.replayed = replayed;
            this.permit = permit;
        }

        public Receipt getReceipt() {
            return receipt;
        }

        public ReceiptAttempt getAttempt() {
            return attempt;
        }

        public boolean isReplayed() {
            return replayed;
        }

        public Permit getPermit() {
            return permit;
        }
    }

    private static HotspotException unknownReceipt(Receipt receipt) {
        return new HotspotException(HotspotErrorCode.UPSTREAM_UNAVAILABLE,
                "receipt outcome unknown; wait for release or admin: " + receipt.getLogicalKey());
    }

    private static Receipt.ReceiptBuilder copyReceipt(Receipt receipt) {
        return Receipt.builder()
                .id(receipt.getId())
                .logicalKey(receipt.getLogicalKey())
                .service(receipt.getService())
                .model(receipt.getModel())
                .purpose(receipt.getPurpose())
                .subject(receipt.getSubject())
                .status(receipt.getStatus())
                .request(receipt.getRequest())
                .response(receipt.getResponse())
                .requestId(receipt.getRequestId())
                .usage(receipt.getUsage())
                .cost(receipt.getCost())
                .currency(receipt.getCurrency())
                .costBasis(receipt.getCostBasis())
                .error(receipt.getError())
                .attempts(receipt.getAttempts())
                .createdAt(receipt.getCreatedAt())
                .receivedAt(receipt.getReceivedAt())
                .completedAt(receipt.getCompletedAt())
                .updatedAt(receipt.getUpdatedAt());
    }
}
