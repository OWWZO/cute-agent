package org.wwz.ai.infrastructure.adapter.repository;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.TypeReference;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Repository;
import org.wwz.ai.domain.agent.adapter.repository.ISubAgentDefinitionRepository;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentDefinition;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentDefinitionRecord;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentDefinitionUpsertCommand;
import org.wwz.ai.infrastructure.dao.ISubAgentDefinitionDao;
import org.wwz.ai.infrastructure.dao.po.SubAgentDefinitionPO;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 可配置子 Agent 定义仓储实现。
 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class SubAgentDefinitionRepository implements ISubAgentDefinitionRepository {

    private final ISubAgentDefinitionDao subAgentDefinitionDao;

    @Override
    public List<SubAgentDefinition> listEnabled() {
        List<SubAgentDefinitionPO> rows = subAgentDefinitionDao.queryEnabled();
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        return rows.stream()
                .map(this::toDefinition)
                .filter(def -> def != null && StringUtils.isNotBlank(def.getAgentType()))
                .collect(Collectors.toList());
    }

    @Override
    public List<SubAgentDefinitionRecord> listAll(int offset, int limit) {
        int normalizedOffset = Math.max(offset, 0);
        int normalizedLimit = limit <= 0
                ? DEFAULT_LIST_LIMIT
                : Math.min(limit, DEFAULT_LIST_LIMIT);
        List<SubAgentDefinitionPO> rows = subAgentDefinitionDao.queryPage(normalizedOffset, normalizedLimit);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        if (rows.size() >= normalizedLimit) {
            log.info("subAgentDefinition.listAll reached limit offset={} limit={}；可能仍有未返回行",
                    normalizedOffset, normalizedLimit);
        }
        return rows.stream()
                .map(this::toRecord)
                .filter(r -> r != null && StringUtils.isNotBlank(r.getAgentKey()))
                .collect(Collectors.toList());
    }

    @Override
    public Optional<SubAgentDefinitionRecord> findByAgentKey(String agentKey) {
        if (StringUtils.isBlank(agentKey)) {
            return Optional.empty();
        }
        SubAgentDefinitionPO po = subAgentDefinitionDao.queryByAgentKey(agentKey.trim());
        SubAgentDefinitionRecord record = toRecord(po);
        return record == null ? Optional.empty() : Optional.of(record);
    }

    @Override
    public boolean insert(SubAgentDefinitionUpsertCommand command) {
        if (command == null || StringUtils.isBlank(command.getAgentKey())) {
            return false;
        }
        return subAgentDefinitionDao.insert(toPo(command)) > 0;
    }

    @Override
    public boolean updateByAgentKey(SubAgentDefinitionUpsertCommand command) {
        if (command == null || StringUtils.isBlank(command.getAgentKey())) {
            return false;
        }
        return subAgentDefinitionDao.updateByAgentKey(toPo(command)) > 0;
    }

    @Override
    public boolean softDeleteByAgentKey(String agentKey) {
        if (StringUtils.isBlank(agentKey)) {
            return false;
        }
        return subAgentDefinitionDao.softDeleteByAgentKey(agentKey.trim()) > 0;
    }

    private SubAgentDefinition toDefinition(SubAgentDefinitionPO po) {
        SubAgentDefinitionRecord record = toRecord(po);
        if (record == null) {
            return null;
        }
        return SubAgentDefinition.builder()
                .agentType(record.getAgentKey())
                .whenToUse(record.getWhenToUse())
                .systemPrompt(record.getSystemPrompt())
                .allowedTools(record.getAllowedTools())
                .disallowedTools(record.getDisallowedTools())
                .toolPolicyMode(record.getToolPolicyMode())
                .deferredTools(record.getDeferredTools())
                .maxSteps(record.getMaxSteps())
                .build();
    }

    private SubAgentDefinitionRecord toRecord(SubAgentDefinitionPO po) {
        if (po == null || StringUtils.isBlank(po.getAgentKey())) {
            return null;
        }
        String whenToUse = StringUtils.defaultIfBlank(po.getWhenToUse(), po.getDisplayName());
        if (StringUtils.isBlank(whenToUse)) {
            whenToUse = po.getAgentKey();
        }
        return SubAgentDefinitionRecord.builder()
                .agentKey(po.getAgentKey().trim())
                .displayName(po.getDisplayName())
                .whenToUse(whenToUse)
                .systemPrompt(StringUtils.defaultString(po.getSystemPrompt()))
                .allowedTools(parseToolSet(po.getAllowedToolsJson()))
                .disallowedTools(parseToolSet(po.getDisallowedToolsJson()))
                .toolPolicyMode(StringUtils.defaultIfBlank(po.getToolPolicyMode(), SubAgentDefinition.TOOL_POLICY_INHERIT))
                .deferredTools(parseToolSet(po.getDeferredToolsJson()))
                .maxSteps(po.getMaxSteps())
                .status(po.getStatus())
                .build();
    }

    private static SubAgentDefinitionPO toPo(SubAgentDefinitionUpsertCommand command) {
        Integer status = command.getStatus() == null ? 1 : command.getStatus();
        return SubAgentDefinitionPO.builder()
                .agentKey(command.getAgentKey().trim())
                .displayName(command.getDisplayName())
                .whenToUse(command.getWhenToUse())
                .systemPrompt(command.getSystemPrompt())
                .allowedToolsJson(toToolJson(command.getAllowedTools()))
                .disallowedToolsJson(toToolJson(command.getDisallowedTools()))
                .toolPolicyMode(StringUtils.defaultIfBlank(command.getToolPolicyMode(), SubAgentDefinition.TOOL_POLICY_INHERIT))
                .deferredToolsJson(toToolJson(command.getDeferredTools()))
                .maxSteps(command.getMaxSteps())
                .status(status)
                .deleted(0)
                .build();
    }

    private static String toToolJson(Set<String> tools) {
        if (tools == null) {
            return null;
        }
        return JSON.toJSONString(tools);
    }

    private static Set<String> parseToolSet(String json) {
        if (StringUtils.isBlank(json)) {
            return null;
        }
        try {
            List<String> list = JSON.parseObject(json, new TypeReference<List<String>>() {
            });
            if (list == null) {
                // 非空但解析成 null（例如字面量 "null"）不是合法白名单，
                // 按空集合 fail-closed，不能退化成“允许全部”。
                return Collections.emptySet();
            }
            Set<String> set = new LinkedHashSet<>();
            for (String item : list) {
                if (StringUtils.isNotBlank(item)) {
                    set.add(item.trim());
                }
            }
            // [] 是"明确没有工具"，与"未配置（null）"必须区分：后者才代表允许全部。
            return set;
        } catch (Exception e) {
            log.warn("parse tool set json failed: {}", json, e);
            return Collections.emptySet();
        }
    }
}
