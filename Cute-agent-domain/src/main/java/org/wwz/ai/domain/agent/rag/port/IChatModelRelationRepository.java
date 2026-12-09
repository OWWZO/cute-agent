package org.wwz.ai.domain.agent.rag.port;

import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelRelation;

import java.util.Collection;
import java.util.List;

/**
 * 问数模型关系仓储端口。
 * <p>关系表同时承担两件事：为模型生成可照抄的 JOIN 提示，
 * 以及为 {@code run_sql} 提供 JOIN 白名单。</p>
 */
public interface IChatModelRelationRepository {

    /**
     * 按模型集合双向查询启用中的关系。
     * <p>空集合或空白编码返回空列表，不发 SQL。</p>
     */
    List<ChatModelRelation> listEnabledByModels(Collection<String> modelCodes);
}
