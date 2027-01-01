package org.wwz.ai.test.domain.planmode;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.SessionStatePort;
import org.wwz.ai.domain.agent.runtime.planmode.PlanArtifactStore;

import java.util.HashMap;
import java.util.Map;

/** 计划迁 agent_restart_checkpoints：以 DB 为准、不落磁盘，软链覆写面随之消失。 */
public class PlanArtifactStoreSecurityTest {

    private PlanArtifactStore store() {
        Map<String, String> data = new HashMap<>();
        return new PlanArtifactStore(new SessionStatePort() {
            public Map<String, String> loadAll(String s) { return Map.of(); }
            public String load(String s, String kind) { return data.get(s + "|" + kind); }
            public void upsert(String s, String kind, String json) { data.put(s + "|" + kind, json); }
            public void delete(String s, String kind) { data.remove(s + "|" + kind); }
        });
    }

    @Test
    public void writesAndReadsPlanFromSessionState() {
        PlanArtifactStore store = store();
        Assert.assertEquals(PlanArtifactStore.RELATIVE_PLAN_PATH,
                store.writePlan("sess-1", "# plan").orElse(null));
        Assert.assertEquals("# plan", store.readPlan("sess-1").orElse(null));
        Assert.assertFalse(store.readPlan("sess-2").isPresent());
    }

    @Test
    public void withoutPortPlanUnavailable() {
        PlanArtifactStore store = new PlanArtifactStore();
        Assert.assertFalse(store.writePlan("sess-1", "# plan").isPresent());
        Assert.assertNull(store.resolvePlanPath("sess-1"));
    }
}
