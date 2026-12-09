package org.wwz.ai.infrastructure.dao.cute.chatmodel;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.wwz.ai.infrastructure.dao.po.cute.chatmodel.ChatModelCatalogPO;
import org.wwz.ai.infrastructure.dao.po.cute.chatmodel.ChatModelInfoPO;

import java.util.List;

/**
 * 问数模型信息 DAO。
 */
@Mapper
public interface ChatModelInfoMapper extends BaseMapper<ChatModelInfoPO> {

    /**
     * 目录分页查询：每个 code 只取最新一条，并带上字段数。
     * <p>过滤条件下推到 SQL，避免为了分页把整表模型和 schema 读进内存。</p>
     */
    @Select({
            "<script>",
            "SELECT i.code AS modelCode, i.name AS modelName, i.type AS type,",
            " LEFT(i.use_prompt, 200) AS description,",
            " (SELECT COUNT(DISTINCT s.column_id) FROM chat_model_schema s",
            "  WHERE s.model_code = i.code AND s.yn = 1) AS columnCount",
            "FROM chat_model_info i",
            "JOIN (SELECT MAX(id) AS max_id FROM chat_model_info WHERE yn = 1 GROUP BY code) latest",
            "  ON latest.max_id = i.id",
            "WHERE i.yn = 1",
            "<if test=\"query != null and query != ''\">",
            "  AND (i.code LIKE CONCAT('%', #{query}, '%')",
            "   OR i.name LIKE CONCAT('%', #{query}, '%')",
            "   OR i.use_prompt LIKE CONCAT('%', #{query}, '%'))",
            "</if>",
            "ORDER BY i.id DESC",
            "LIMIT #{limit} OFFSET #{offset}",
            "</script>"
    })
    List<ChatModelCatalogPO> selectCatalogPage(@Param("query") String query,
                                               @Param("offset") int offset,
                                               @Param("limit") int limit);

    /** 目录总数，与 {@link #selectCatalogPage} 使用同一套过滤条件。 */
    @Select({
            "<script>",
            "SELECT COUNT(*) FROM (",
            "  SELECT 1 FROM chat_model_info i WHERE i.yn = 1",
            "  <if test=\"query != null and query != ''\">",
            "    AND (i.code LIKE CONCAT('%', #{query}, '%')",
            "     OR i.name LIKE CONCAT('%', #{query}, '%')",
            "     OR i.use_prompt LIKE CONCAT('%', #{query}, '%'))",
            "  </if>",
            "  GROUP BY i.code",
            ") t",
            "</script>"
    })
    long countCatalog(@Param("query") String query);

    /**
     * DataAgent force-refresh 需要真正清空旧版本元数据，避免逻辑删除历史越积越多。
     *
     * <p>这是绕过 {@code @TableLogic} 的不可逆物理删除：会删除该 code 的全部版本。
     * 调用方应与 schema 清理处于同一事务，并核对返回的影响行数。</p>
     */
    @Delete("DELETE FROM chat_model_info WHERE code = #{modelCode}")
    int deletePhysicalByCode(@Param("modelCode") String modelCode);
}
