package org.wwz.ai.infrastructure.adapter.repository;

import org.junit.Assert;
import org.junit.Test;

/**
 * spec 034 第 1 批骨架纯逻辑测试：kind/status 映射与幂等 ID 派生。
 * owner 隔离与事件水位线在开发库集成验收中核对（mapper SQL 写死 owner 条件）。
 */
public class SkeletonLedgerServiceTest {

    @Test
    public void kindMappingFailClosed() throws Exception {
        var kindOf = SkeletonLedgerService.class.getDeclaredMethod("kindOf", String.class);
        kindOf.setAccessible(true);
        Assert.assertEquals("main", kindOf.invoke(null, "conversation"));
        Assert.assertEquals("main", kindOf.invoke(null, (String) null));
        Assert.assertEquals("subagent", kindOf.invoke(null, "subagent"));
        Assert.assertEquals("unknown", kindOf.invoke(null, "subagent_v2"));
    }

    @Test
    public void statusMapping() throws Exception {
        var statusOf = SkeletonLedgerService.class.getDeclaredMethod("statusOf", int.class);
        statusOf.setAccessible(true);
        Assert.assertEquals("running", statusOf.invoke(null, 0));
        Assert.assertEquals("completed", statusOf.invoke(null, 1));
        Assert.assertEquals("failed", statusOf.invoke(null, 2));
        Assert.assertEquals("failed", statusOf.invoke(null, 3));
        Assert.assertEquals("cancelled", statusOf.invoke(null, 4));
        Assert.assertEquals("waiting", statusOf.invoke(null, 5));
    }

    @Test
    public void deterministicIdStableAndDistinct() throws Exception {
        var deterministicId = SkeletonLedgerService.class.getDeclaredMethod("deterministicId", String.class);
        deterministicId.setAccessible(true);
        Object a = deterministicId.invoke(null, "user:run-1");
        Object b = deterministicId.invoke(null, "user:run-1");
        Object c = deterministicId.invoke(null, "final:run-1");
        Assert.assertEquals(a, b);
        Assert.assertNotEquals(a, c);
    }
}
