package org.wwz.ai.infrastructure.hotspot;

import com.baomidou.mybatisplus.annotation.TableName;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.infrastructure.hotspot.dao.admin.HotspotAuditLogPO;
import org.wwz.ai.infrastructure.hotspot.dao.admin.HotspotJobRunPO;
import org.wwz.ai.infrastructure.hotspot.dao.admin.HotspotSettingPO;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotTranslationAttemptPO;
import org.wwz.ai.infrastructure.hotspot.dao.event.HotspotEmbeddingPO;
import org.wwz.ai.infrastructure.hotspot.dao.feedback.HotspotFeedbackBanPO;
import org.wwz.ai.infrastructure.hotspot.dao.feedback.HotspotFeedbackPO;
import org.wwz.ai.infrastructure.hotspot.dao.feedback.HotspotFeedbackSubmissionStatePO;
import org.wwz.ai.infrastructure.hotspot.dao.job.HotspotJobPO;
import org.wwz.ai.infrastructure.hotspot.dao.notify.HotspotDeliveryLeasePO;
import org.wwz.ai.infrastructure.hotspot.dao.notify.HotspotDeliveryPO;
import org.wwz.ai.infrastructure.hotspot.dao.notify.HotspotNotifyTargetPO;
import org.wwz.ai.infrastructure.hotspot.dao.operations.HotspotDiscoveryPushStatePO;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotCacheVersionPO;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotSearchDocumentPO;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotBudgetPO;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotReceiptAttemptPO;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotReceiptPO;
import org.wwz.ai.infrastructure.hotspot.dao.source.HotspotFetchRunPO;

import java.util.Map;

/** spec 034 第 7 批 T080：热点私有基础设施 PO 全部落在通用表，租约/重试/终态语义由 work item 承接。 */
public class Batch7HotspotInfraTest {

    @Test
    public void infraPosMapToGenericTables() {
        Map<Class<?>, String> expected = Map.ofEntries(
                Map.entry(HotspotJobPO.class, "runtime_work_items"),
                Map.entry(HotspotTranslationAttemptPO.class, "runtime_work_items"),
                Map.entry(HotspotReceiptAttemptPO.class, "runtime_work_items"),
                Map.entry(HotspotDeliveryLeasePO.class, "runtime_work_items"),
                Map.entry(HotspotFeedbackSubmissionStatePO.class, "runtime_work_items"),
                Map.entry(HotspotJobRunPO.class, "scheduler_job_runs"),
                Map.entry(HotspotFetchRunPO.class, "scheduler_job_runs"),
                Map.entry(HotspotDeliveryPO.class, "runtime_outbox"),
                Map.entry(HotspotReceiptPO.class, "runtime_llm_calls"),
                Map.entry(HotspotSearchDocumentPO.class, "runtime_search_documents"),
                Map.entry(HotspotEmbeddingPO.class, "memory_embeddings"),
                Map.entry(HotspotSettingPO.class, "user_preferences"),
                Map.entry(HotspotDiscoveryPushStatePO.class, "user_preferences"),
                Map.entry(HotspotAuditLogPO.class, "runtime_events"),
                Map.entry(HotspotCacheVersionPO.class, "runtime_derived_versions"),
                Map.entry(HotspotBudgetPO.class, "feed_budgets"),
                Map.entry(HotspotNotifyTargetPO.class, "scheduler_delivery_targets"),
                Map.entry(HotspotFeedbackPO.class, "feed_interactions"),
                Map.entry(HotspotFeedbackBanPO.class, "feed_interaction_restrictions"));
        expected.forEach((po, table) -> Assert.assertEquals(po.getSimpleName(), table,
                po.getAnnotation(TableName.class).value()));
    }

    @Test
    public void workItemClassesDistinguishHotspotWork() {
        Assert.assertEquals("translation", new HotspotTranslationAttemptPO().getWorkClass());
        Assert.assertEquals("receipt_attempt", new HotspotReceiptAttemptPO().getWorkClass());
        Assert.assertEquals("delivery_lease", new HotspotDeliveryLeasePO().getWorkClass());
        Assert.assertEquals("feedback_submission",
                new HotspotFeedbackSubmissionStatePO().getWorkClass());
        Assert.assertEquals("hotspot_setting", new HotspotSettingPO().getPreferenceScope());
        Assert.assertEquals("discovery_push",
                new HotspotDiscoveryPushStatePO().getPreferenceScope());
        Assert.assertEquals("audit", new HotspotAuditLogPO().getEventKind());
    }
}
