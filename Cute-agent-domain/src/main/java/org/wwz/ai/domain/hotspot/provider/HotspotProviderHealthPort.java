package org.wwz.ai.domain.hotspot.provider;

import java.time.Instant;

/**
 * 服务商健康与暂停状态端口：熔断状态落在持久设置中，跨重启和同进程线程共享。
 */
public interface HotspotProviderHealthPort {

    Permit enter(String service);

    void recordHealth(String service, Permit permit, boolean unavailable);

    void assertNotStopped(String service, String model);

    void stopForRefusal(String service, String model);

    void clearStopAfterSuccess(String service, String model, Instant attemptStartedAt);

    record Permit(String probe, boolean dirty) {
        public static Permit none() {
            return new Permit(null, false);
        }
    }
}
