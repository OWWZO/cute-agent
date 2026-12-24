package org.wwz.ai.domain.hotspot.receipt.port;

import org.wwz.ai.domain.hotspot.model.Budget;
import org.wwz.ai.domain.hotspot.model.Receipt;
import org.wwz.ai.domain.hotspot.model.ReceiptAttempt;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface HotspotReceiptPort {

    Optional<Receipt> findByLogicalKeyForUpdate(String logicalKey);

    Receipt insertReceipt(Receipt receipt);

    void updateReceipt(Receipt receipt);

    ReceiptAttempt insertAttempt(ReceiptAttempt attempt);

    void updateAttempt(ReceiptAttempt attempt);

    int countAttemptsSince(String service, Instant since);

    List<Receipt> findStalePending(Instant before, int limit);

    int markPendingReceiptUnknown(Long receiptId, String error);

    int markPendingAttemptsUnknown(Long receiptId, String error);

    List<ReceiptAttempt> findUnknownBefore(Instant before, int limit);

    int autoReleaseAttempt(Long attemptId, String error);

    int markReceiptFailedIfUnknown(Long receiptId, String error);

    Optional<Budget> findBudget(String service);

    void lockBudget(Budget defaults);

    void upsertBudget(Budget budget);
}
