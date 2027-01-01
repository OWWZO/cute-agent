package org.wwz.ai.infrastructure.hotspot.provider;

import com.alibaba.fastjson.JSON;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.model.Budget;
import org.wwz.ai.domain.hotspot.model.Receipt;
import org.wwz.ai.domain.hotspot.model.ReceiptAttempt;
import org.wwz.ai.domain.hotspot.receipt.port.HotspotReceiptPort;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotBudgetMapper;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotBudgetPO;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotReceiptAttemptMapper;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotReceiptAttemptPO;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotReceiptMapper;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotReceiptPO;
import org.wwz.ai.types.hotspot.enums.CostBasis;
import org.wwz.ai.types.hotspot.enums.ReceiptAttemptOrigin;
import org.wwz.ai.types.hotspot.enums.ReceiptAttemptStatus;
import org.wwz.ai.types.hotspot.enums.ReceiptStatus;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotReceiptRepositoryAdapter implements HotspotReceiptPort {

    private final HotspotReceiptMapper receiptMapper;
    private final HotspotReceiptAttemptMapper attemptMapper;
    private final HotspotBudgetMapper budgetMapper;

    public HotspotReceiptRepositoryAdapter(HotspotReceiptMapper receiptMapper,
                                           HotspotReceiptAttemptMapper attemptMapper,
                                           HotspotBudgetMapper budgetMapper) {
        this.receiptMapper = receiptMapper;
        this.attemptMapper = attemptMapper;
        this.budgetMapper = budgetMapper;
    }

    @Override
    public Optional<Receipt> findByLogicalKeyForUpdate(String logicalKey) {
        return Optional.ofNullable(receiptMapper.selectByLogicalKeyForUpdate(logicalKey)).map(this::toReceipt);
    }

    @Override
    public Receipt insertReceipt(Receipt receipt) {
        HotspotReceiptPO po = toReceiptPO(receipt);
        receiptMapper.insert(po);
        return toReceipt(po);
    }

    @Override
    public void updateReceipt(Receipt receipt) {
        receiptMapper.updateById(toReceiptPO(receipt));
    }

    @Override
    public ReceiptAttempt insertAttempt(ReceiptAttempt attempt) {
        HotspotReceiptAttemptPO po = toAttemptPO(attempt);
        attemptMapper.insert(po);
        return toAttempt(po);
    }

    @Override
    public void updateAttempt(ReceiptAttempt attempt) {
        attemptMapper.updateById(toAttemptPO(attempt));
    }

    @Override
    public int countAttemptsSince(String service, Instant since) {
        return attemptMapper.countSince(service, utc(since));
    }

    @Override
    public List<Receipt> findStalePending(Instant before, int limit) {
        return receiptMapper.selectStalePending(utc(before), limit).stream()
                .map(this::toReceipt)
                .toList();
    }

    @Override
    public int markPendingReceiptUnknown(Long receiptId, String error) {
        return receiptId == null ? 0 : receiptMapper.markUnknownIfPending(receiptId, error);
    }

    @Override
    public int markPendingAttemptsUnknown(Long receiptId, String error) {
        return receiptId == null ? 0 : attemptMapper.markPendingUnknown(receiptId, error);
    }

    @Override
    public List<ReceiptAttempt> findUnknownBefore(Instant before, int limit) {
        return attemptMapper.selectUnknownOlderThan(utc(before), limit).stream()
                .map(this::toAttempt)
                .toList();
    }

    @Override
    public int autoReleaseAttempt(Long attemptId, String error) {
        return attemptMapper.autoRelease(attemptId, error);
    }

    @Override
    public int markReceiptFailedIfUnknown(Long receiptId, String error) {
        return receiptId == null ? 0 : receiptMapper.failIfUnknown(receiptId, error);
    }

    @Override
    public Optional<Budget> findBudget(String service) {
        return Optional.ofNullable(budgetMapper.selectById(service)).map(this::toBudget);
    }

    @Override
    public void lockBudget(Budget defaults) {
        budgetMapper.lockRow(toBudgetPO(defaults));
    }

    @Override
    public void upsertBudget(Budget budget) {
        HotspotBudgetPO po = toBudgetPO(budget);
        if (budgetMapper.selectById(budget.getService()) == null) {
            budgetMapper.insert(po);
        } else {
            budgetMapper.updateById(po);
        }
    }

    private HotspotReceiptPO toReceiptPO(Receipt r) {
        HotspotReceiptPO po = new HotspotReceiptPO();
        po.setId(r.getId());
        po.setLogicalKey(r.getLogicalKey());
        po.setService(r.getService());
        po.setModel(r.getModel());
        po.setCallKind(r.getPurpose());
        po.setPurpose(r.getPurpose());
        po.setSubject(r.getSubject());
        po.setStatus(r.getStatus() == null ? null : r.getStatus().value());
        po.setStatusCode(r.getStatus() == ReceiptStatus.COMPLETED ? 1 : r.getStatus() == ReceiptStatus.FAILED ? 2 : 0);
        po.setStartedAt(utc(r.getCreatedAt()));
        po.setFinishedAt(utc(r.getCompletedAt()));
        po.setRequest(r.getRequest());
        po.setResponse(r.getResponse());
        po.setRequestId(r.getRequestId());
        po.setUsage(r.getUsage());
        po.setCost(r.getCost());
        po.setCurrency(r.getCurrency());
        po.setCostBasis(r.getCostBasis() == null ? null : r.getCostBasis().value());
        po.setError(r.getError());
        po.setAttempts(r.getAttempts());
        po.setCreatedAt(utc(r.getCreatedAt()));
        po.setReceivedAt(utc(r.getReceivedAt()));
        po.setCompletedAt(utc(r.getCompletedAt()));
        po.setUpdatedAt(utc(r.getUpdatedAt()));
        return po;
    }

    private Receipt toReceipt(HotspotReceiptPO po) {
        return Receipt.builder()
                .id(po.getId())
                .logicalKey(po.getLogicalKey())
                .service(po.getService())
                .model(po.getModel())
                .purpose(po.getPurpose())
                .subject(po.getSubject())
                .status(parse(ReceiptStatus.class, po.getStatus()))
                .request(po.getRequest())
                .response(po.getResponse())
                .requestId(po.getRequestId())
                .usage(po.getUsage())
                .cost(po.getCost())
                .currency(po.getCurrency())
                .costBasis(parse(CostBasis.class, po.getCostBasis()))
                .error(po.getError())
                .attempts(po.getAttempts() == null ? 0 : po.getAttempts())
                .createdAt(toInstant(po.getCreatedAt()))
                .receivedAt(toInstant(po.getReceivedAt()))
                .completedAt(toInstant(po.getCompletedAt()))
                .updatedAt(toInstant(po.getUpdatedAt()))
                .build();
    }

    private HotspotReceiptAttemptPO toAttemptPO(ReceiptAttempt a) {
        HotspotReceiptAttemptPO po = new HotspotReceiptAttemptPO();
        po.setId(a.getId());
        po.setReceiptId(a.getReceiptId());
        po.setAttempt(a.getAttempt());
        po.setService(a.getService());
        po.setModel(a.getModel());
        po.setOrigin(a.getOrigin() == null ? null : a.getOrigin().value());
        po.setStatus(a.getStatus() == null ? null : a.getStatus().value());
        po.setRequestId(a.getRequestId());
        po.setUsage(a.getUsage());
        po.setCost(a.getCost());
        po.setCurrency(a.getCurrency());
        po.setCostBasis(a.getCostBasis() == null ? null : a.getCostBasis().value());
        po.setLatencyMs(a.getLatencyMs());
        po.setError(a.getError());
        po.setStartedAt(utc(a.getStartedAt()));
        po.setFinishedAt(utc(a.getFinishedAt()));
        po.setAutoReleased(a.isAutoReleased());
        po.setState(switch (a.getStatus() == null ? "" : a.getStatus().value()) {
            case "pending" -> "queued";
            case "unknown" -> "waiting";
            case "failed" -> "failed";
            default -> "completed";
        });
        return po;
    }

    private ReceiptAttempt toAttempt(HotspotReceiptAttemptPO po) {
        return ReceiptAttempt.builder()
                .id(po.getId())
                .receiptId(po.getReceiptId())
                .attempt(po.getAttempt() == null ? 0 : po.getAttempt())
                .service(po.getService())
                .model(po.getModel())
                .origin(parse(ReceiptAttemptOrigin.class, po.getOrigin()))
                .status(parse(ReceiptAttemptStatus.class, po.getStatus()))
                .requestId(po.getRequestId())
                .usage(po.getUsage())
                .cost(po.getCost())
                .currency(po.getCurrency())
                .costBasis(parse(CostBasis.class, po.getCostBasis()))
                .latencyMs(po.getLatencyMs())
                .error(po.getError())
                .startedAt(toInstant(po.getStartedAt()))
                .finishedAt(toInstant(po.getFinishedAt()))
                .autoReleased(Boolean.TRUE.equals(po.getAutoReleased()))
                .build();
    }

    private Budget toBudget(HotspotBudgetPO po) {
        return Budget.builder()
                .service(po.getService())
                .perMinute(po.getPerMinute() == null ? 0 : po.getPerMinute())
                .perHour(po.getPerHour() == null ? 0 : po.getPerHour())
                .perDay(po.getPerDay() == null ? 0 : po.getPerDay())
                .note(po.getNote())
                .updatedAt(toInstant(po.getUpdatedAt()))
                .build();
    }

    private HotspotBudgetPO toBudgetPO(Budget b) {
        HotspotBudgetPO po = new HotspotBudgetPO();
        po.setService(b.getService());
        po.setBudgetKey(b.getService());
        po.setPerMinute(b.getPerMinute());
        po.setPerHour(b.getPerHour());
        po.setPerDay(b.getPerDay());
        po.setNote(b.getNote());
        po.setUpdatedAt(utc(b.getUpdatedAt()));
        return po;
    }

    private static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant toInstant(LocalDateTime time) {
        return time == null ? null : time.toInstant(ZoneOffset.UTC);
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value) {
        if (value == null) {
            return null;
        }
        for (E constant : type.getEnumConstants()) {
            try {
                Object wire = constant.getClass().getMethod("value").invoke(constant);
                if (value.equals(wire)) {
                    return constant;
                }
            } catch (ReflectiveOperationException ignored) {
                // fall through to name matching
            }
            if (constant.name().equalsIgnoreCase(value)) {
                return constant;
            }
        }
        throw new IllegalArgumentException("unknown " + type.getSimpleName() + ": " + value);
    }

}
