package org.wwz.ai.infrastructure.dao.cute.chatmodel;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.wwz.ai.infrastructure.dao.po.cute.chatmodel.ChatModelRelationPO;

import java.util.Collection;
import java.util.List;

/**
 * 问数模型关系 DAO。
 */
@Mapper
public interface ChatModelRelationMapper extends BaseMapper<ChatModelRelationPO> {

    /**
     * 按模型集合双向查询启用中的关系。
     * <p>双向是为了让 {@code get_model_schema} 从任意一侧出发都能拿到可照抄的
     * JOIN 条件，而不是只在登记方向可见。</p>
     */
    @Select({
            "<script>",
            "SELECT id, from_model, from_column, to_model, to_column, join_type, description",
            "FROM chat_model_relation",
            "WHERE enabled = 1",
            "AND (from_model IN",
            "<foreach collection='modelCodes' item='code' open='(' separator=',' close=')'>#{code}</foreach>",
            "OR to_model IN",
            "<foreach collection='modelCodes' item='code' open='(' separator=',' close=')'>#{code}</foreach>)",
            "ORDER BY from_model, to_model, id",
            "</script>"
    })
    List<ChatModelRelationPO> selectEnabledByModels(@Param("modelCodes") Collection<String> modelCodes);
}
