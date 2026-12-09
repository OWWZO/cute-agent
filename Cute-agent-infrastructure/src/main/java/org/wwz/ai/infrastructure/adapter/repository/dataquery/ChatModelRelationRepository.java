package org.wwz.ai.infrastructure.adapter.repository.dataquery;

import lombok.RequiredArgsConstructor;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Repository;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelRelation;
import org.wwz.ai.domain.agent.rag.port.IChatModelRelationRepository;
import org.wwz.ai.infrastructure.dao.cute.chatmodel.ChatModelRelationMapper;
import org.wwz.ai.infrastructure.dao.po.cute.chatmodel.ChatModelRelationPO;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 问数模型关系仓储实现。
 */
@Repository
@RequiredArgsConstructor
public class ChatModelRelationRepository implements IChatModelRelationRepository {

    private final ChatModelRelationMapper chatModelRelationMapper;

    @Override
    public List<ChatModelRelation> listEnabledByModels(Collection<String> modelCodes) {
        Set<String> codes = normalizedCodes(modelCodes);
        if (codes.isEmpty()) {
            return List.of();
        }
        List<ChatModelRelationPO> rows = chatModelRelationMapper.selectEnabledByModels(codes);
        if (CollectionUtils.isEmpty(rows)) {
            return List.of();
        }
        List<ChatModelRelation> result = new ArrayList<>(rows.size());
        for (ChatModelRelationPO row : rows) {
            result.add(toDomain(row));
        }
        return result;
    }

    private Set<String> normalizedCodes(Collection<String> modelCodes) {
        Set<String> codes = new LinkedHashSet<>();
        if (modelCodes == null) {
            return codes;
        }
        for (String modelCode : modelCodes) {
            if (StringUtils.isNotBlank(modelCode)) {
                codes.add(modelCode.trim());
            }
        }
        return codes;
    }

    private ChatModelRelation toDomain(ChatModelRelationPO po) {
        ChatModelRelation relation = new ChatModelRelation();
        relation.setId(po.getId());
        relation.setFromModel(po.getFromModel());
        relation.setFromColumn(po.getFromColumn());
        relation.setToModel(po.getToModel());
        relation.setToColumn(po.getToColumn());
        relation.setJoinType(po.getJoinType());
        relation.setDescription(po.getDescription());
        return relation;
    }
}
