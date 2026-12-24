package org.wwz.ai.infrastructure.hotspot.provider;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;
import org.wwz.ai.types.hotspot.exception.HotspotFailureKind;

import java.net.ConnectException;
import java.net.SocketTimeoutException;

/**
 * T124：失败分类口径与 AIHOT receipts.failureKind 对齐。
 */
public class ProviderFailureClassifierTest {

    @Test
    public void readTimeoutAfterDispatchIsUnknown() {
        Assert.assertEquals(HotspotFailureKind.UNKNOWN,
                ProviderFailureClassifier.classify(new SocketTimeoutException("read timed out")));
        Assert.assertEquals(HotspotFailureKind.UNKNOWN,
                ProviderFailureClassifier.classify(new IllegalStateException("socket timeout while waiting model")));
        Assert.assertEquals(HotspotFailureKind.UNKNOWN,
                ProviderFailureClassifier.classify(new IllegalStateException("request timed out after 60s")));
    }

    @Test
    public void connectFailuresAreOutageNotUnknown() {
        Assert.assertEquals(HotspotFailureKind.OUTAGE,
                ProviderFailureClassifier.classify(new ConnectException("Connection refused")));
        Assert.assertEquals(HotspotFailureKind.OUTAGE,
                ProviderFailureClassifier.classify(new SocketTimeoutException("connect timed out")));
        Assert.assertEquals(HotspotFailureKind.OUTAGE,
                ProviderFailureClassifier.classify(new IllegalStateException("HTTP 503: upstream busy")));
        Assert.assertEquals(HotspotFailureKind.OUTAGE,
                ProviderFailureClassifier.classify(new IllegalStateException("HTTP 500: internal error")));
    }

    @Test
    public void accessAndSpendingRefusalsAreRefused() {
        Assert.assertEquals(HotspotFailureKind.REFUSED,
                ProviderFailureClassifier.classify("llm", new IllegalStateException("HTTP 401: unauthorized")));
        Assert.assertEquals(HotspotFailureKind.REFUSED,
                ProviderFailureClassifier.classify("llm", new IllegalStateException("HTTP 402: payment required")));
        Assert.assertEquals(HotspotFailureKind.REFUSED,
                ProviderFailureClassifier.classify("llm", new IllegalStateException("HTTP 403: forbidden")));
        Assert.assertEquals(HotspotFailureKind.REFUSED,
                ProviderFailureClassifier.classify("llm",
                        new IllegalStateException("HTTP 429: {\"code\":\"insufficient_quota\",\"message\":\"insufficient balance\"}")));
    }

    @Test
    public void plainRateLimitStaysOutage() {
        Assert.assertEquals(HotspotFailureKind.OUTAGE,
                ProviderFailureClassifier.classify("llm",
                        new IllegalStateException("HTTP 429: {\"code\":\"rate_limit_exceeded\",\"message\":\"too many requests\"}")));
    }

    @Test
    public void disabledAndUnusableOutputAreSeparated() {
        Assert.assertEquals(HotspotFailureKind.OFF,
                ProviderFailureClassifier.classify(new IllegalStateException("Model calls are disabled")));
        Assert.assertEquals(HotspotFailureKind.OFF,
                ProviderFailureClassifier.classify(new HotspotException(
                        HotspotErrorCode.UPSTREAM_UNAVAILABLE, "no usable model: default")));
        Assert.assertEquals(HotspotFailureKind.UNUSABLE,
                ProviderFailureClassifier.classify(new IllegalStateException("unusable output: bad json")));
        Assert.assertEquals(HotspotFailureKind.UNUSABLE,
                ProviderFailureClassifier.classify(new HotspotException(
                        HotspotErrorCode.UPSTREAM_UNAVAILABLE, "empty model response")));
    }

    @Test
    public void receiptStatesMapToBudgetBusyUnknown() {
        Assert.assertEquals(HotspotFailureKind.BUDGET,
                ProviderFailureClassifier.classify(new HotspotException(
                        HotspotErrorCode.BUDGET_EXHAUSTED, "per-minute budget exhausted: llm")));
        Assert.assertEquals(HotspotFailureKind.BUSY,
                ProviderFailureClassifier.classify(new HotspotException(
                        HotspotErrorCode.UPSTREAM_UNAVAILABLE, "receipt is still in flight: abc")));
        Assert.assertEquals(HotspotFailureKind.UNKNOWN,
                ProviderFailureClassifier.classify(new HotspotException(
                        HotspotErrorCode.UPSTREAM_UNAVAILABLE, "receipt outcome unknown; wait for release")));
    }

    @Test
    public void circuitOpenAndOtherFailures() {
        Assert.assertEquals(HotspotFailureKind.OUTAGE,
                ProviderFailureClassifier.classify(new HotspotException(
                        HotspotErrorCode.UPSTREAM_UNAVAILABLE,
                        "llm temporarily paused after repeated transport failures")));
        Assert.assertEquals(HotspotFailureKind.OTHER,
                ProviderFailureClassifier.classify(new IllegalStateException("boom")));
        Assert.assertEquals(HotspotFailureKind.OTHER, ProviderFailureClassifier.classify(null));
    }

    @Test
    public void providerRefusalPolicyMatchesOpenSourceRules() {
        Assert.assertTrue(ProviderFailureClassifier.providerSpendingRefused("llm", "HTTP 402: payment required"));
        Assert.assertFalse(ProviderFailureClassifier.providerSpendingRefused("llm",
                "HTTP 429: {\"code\":\"rate_limit_exceeded\"}"));
        // AIHOT 口径：401/402/403 一律算访问被拒；但 403 可能只是某个资源不可见，
        // 所以 "花钱被拒" 才是暂停服务商的依据，403 不暂停。
        Assert.assertTrue(ProviderFailureClassifier.providerAccessRefused("llm", "HTTP 403: private post"));
        Assert.assertFalse(ProviderFailureClassifier.providerSpendingRefused("llm", "HTTP 403: private post"));
        Assert.assertEquals("provider.stop.llm",
                ProviderFailureClassifier.stopKey("llm", null));
        Assert.assertEquals("provider.stop.dashscope:qwen-max",
                ProviderFailureClassifier.stopKey("dashscope", "qwen-max"));
    }
}
