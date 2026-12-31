package org.wwz.ai.infrastructure.memory;

import org.springframework.beans.factory.ObjectProvider;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.memory.file.MemoryIndexPort;
import org.wwz.ai.domain.agent.memory.ltm.LtmOwner;
import org.wwz.ai.domain.agent.memory.ltm.LtmOwnerType;
import org.wwz.ai.domain.agent.memory.ltm.MemoryProvider;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 内置记忆 Provider（spec 034 第 4 批）：system 块来自 Home 核心层 MEMORY.md
 * （40000 字符上限），文件为源、索引只作搜索。非 external。
 * 按调用方 owner 读取，禁止单例缓存 owner 串用户。
 */
public class BuiltinMemoryProvider implements MemoryProvider {

    private final ObjectProvider<MemoryIndexPort> memoryIndexPortProvider;
    private final ObjectProvider<HomeFileClient> homeFileClientProvider;
    private final AtomicReference<LtmOwner> ownerRef = new AtomicReference<>();

    public BuiltinMemoryProvider(ObjectProvider<MemoryIndexPort> memoryIndexPortProvider,
                                 ObjectProvider<HomeFileClient> homeFileClientProvider) {
        this.memoryIndexPortProvider = memoryIndexPortProvider;
        this.homeFileClientProvider = homeFileClientProvider;
    }

    @Override
    public String name() {
        return "builtin";
    }

    @Override
    public boolean isExternal() {
        return false;
    }

    @Override
    public void initialize(String sessionId, LtmOwner owner, Map<String, Object> context) {
        if (owner != null) {
            ownerRef.set(owner);
        }
    }

    @Override
    public String systemPromptBlock() {
        return systemPromptBlock(ownerRef.get());
    }

    @Override
    public String systemPromptBlock(LtmOwner owner) {
        MemoryIndexPort port = memoryIndexPortProvider == null
                ? null : memoryIndexPortProvider.getIfAvailable();
        if (owner == null || port == null || owner.getType() != LtmOwnerType.USER) {
            return "";
        }
        String core = port.readCore(owner.getId());
        return core == null ? "" : core;
    }
}
