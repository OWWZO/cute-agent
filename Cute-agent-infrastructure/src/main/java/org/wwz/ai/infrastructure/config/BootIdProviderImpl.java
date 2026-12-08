package org.wwz.ai.infrastructure.config;

import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.ledger.BootIdProvider;

import java.util.UUID;

/**
 * 每个 JVM 启动生成一次；同进程内所有 run 共享。
 */
@Component
public class BootIdProviderImpl implements BootIdProvider {

    private final String bootId = UUID.randomUUID().toString();

    @Override
    public String currentBootId() {
        return bootId;
    }
}
