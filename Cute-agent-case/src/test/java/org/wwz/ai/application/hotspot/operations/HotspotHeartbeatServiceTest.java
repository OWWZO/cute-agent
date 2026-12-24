package org.wwz.ai.application.hotspot.operations;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminPort;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

public class HotspotHeartbeatServiceTest {

    private HotspotAdminPort adminPort;
    private HotspotHeartbeatService service;

    @Before
    public void setUp() {
        adminPort = mock(HotspotAdminPort.class);
        service = new HotspotHeartbeatService(adminPort);
    }

    @Test
    public void beatWritesAllSingleProcessRolesWithOneTimestamp() {
        service.beatNow();

        ArgumentCaptor<Object> values = ArgumentCaptor.forClass(Object.class);
        verify(adminPort, times(3)).saveSetting(any(String.class), values.capture(), eq("system"));
        verify(adminPort).saveSetting(eq("heartbeat.api"), any(), eq("system"));
        verify(adminPort).saveSetting(eq("heartbeat.worker"), any(), eq("system"));
        verify(adminPort).saveSetting(eq("heartbeat.scheduler"), any(), eq("system"));
        for (Object value : values.getAllValues()) {
            Instant.parse(String.valueOf(value));
        }
        Assert.assertNotNull(service.lastBeatAt());
    }

    @Test
    public void oneRoleFailureDoesNotSkipRemainingRoles() {
        doThrow(new IllegalStateException("db down"))
                .when(adminPort).saveSetting(eq("heartbeat.api"), any(), eq("system"));

        service.beatNow();

        verify(adminPort).saveSetting(eq("heartbeat.worker"), any(), eq("system"));
        verify(adminPort).saveSetting(eq("heartbeat.scheduler"), any(), eq("system"));
        Assert.assertNotNull(service.lastBeatAt());
        Assert.assertEquals(List.of("api", "worker", "scheduler"), HotspotHeartbeatService.ROLES);
    }
}
