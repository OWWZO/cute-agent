package org.wwz.ai.infrastructure.dao.cute.chatmodel;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.wwz.ai.infrastructure.dao.po.cute.chatmodel.ChatMetricPO;

import java.util.Collection;
import java.util.List;

/**
 * 业务指标 DAO。
 */
@Mapper
public interface ChatMetricMapper extends BaseMapper<ChatMetricPO> {

    @Select({
            "<script>",
            "SELECT id, metric_code AS metricCode, display_name AS displayName,",
            "synonyms, model_code AS modelCode, formula, aggregation, unit,",
            "time_column AS timeColumn, default_filter AS defaultFilter, description, status",
            "FROM data_metrics",
            "WHERE status = 1",
            "AND model_code IN",
            "<foreach collection='modelCodes' item='code' open='(' separator=',' close=')'>#{code}</foreach>",
            "ORDER BY model_code, metric_code",
            "</script>"
    })
    List<ChatMetricPO> selectEnabledByModels(@Param("modelCodes") Collection<String> modelCodes);

    @Select({
            "<script>",
            "SELECT id, metric_code AS metricCode, display_name AS displayName,",
            "synonyms, model_code AS modelCode, formula, aggregation, unit,",
            "time_column AS timeColumn, default_filter AS defaultFilter, description, status",
            "FROM data_metrics",
            "WHERE status = 1",
            "AND metric_code IN",
            "<foreach collection='metricCodes' item='code' open='(' separator=',' close=')'>#{code}</foreach>",
            "ORDER BY model_code, metric_code",
            "</script>"
    })
    List<ChatMetricPO> selectEnabledByCodes(@Param("metricCodes") Collection<String> metricCodes);

    /** 管理端列表：包含停用项，可按模型精确过滤、按编码/名称/同义词模糊过滤。 */
    @Select({
            "<script>",
            "SELECT id, metric_code AS metricCode, display_name AS displayName,",
            "synonyms, model_code AS modelCode, formula, aggregation, unit,",
            "time_column AS timeColumn, default_filter AS defaultFilter, description, status",
            "FROM data_metrics",
            "<where>",
            "<if test=\"modelCode != null and modelCode != ''\">AND model_code = #{modelCode}</if>",
            "<if test=\"keyword != null and keyword != ''\">",
            "AND (metric_code LIKE CONCAT('%', #{keyword}, '%')",
            "OR display_name LIKE CONCAT('%', #{keyword}, '%')",
            "OR synonyms LIKE CONCAT('%', #{keyword}, '%'))",
            "</if>",
            "</where>",
            "ORDER BY model_code, metric_code",
            "</script>"
    })
    List<ChatMetricPO> selectAdminList(@Param("modelCode") String modelCode,
                                       @Param("keyword") String keyword);

    @Select({
            "SELECT id, metric_code AS metricCode, display_name AS displayName,",
            "synonyms, model_code AS modelCode, formula, aggregation, unit,",
            "time_column AS timeColumn, default_filter AS defaultFilter, description, status",
            "FROM data_metrics WHERE metric_code = #{metricCode} LIMIT 1"
    })
    ChatMetricPO selectByCode(@Param("metricCode") String metricCode);

    /** 全字段更新：允许把可选项显式清空（BaseMapper 默认忽略 null）。 */
    @Update({
            "UPDATE data_metrics SET metric_code = #{item.metricCode},",
            "display_name = #{item.displayName}, synonyms = #{item.synonyms},",
            "model_code = #{item.modelCode}, formula = #{item.formula},",
            "aggregation = #{item.aggregation}, unit = #{item.unit},",
            "time_column = #{item.timeColumn}, default_filter = #{item.defaultFilter},",
            "description = #{item.description}, status = #{item.status}",
            "WHERE id = #{item.id}"
    })
    int updateAllById(@Param("item") ChatMetricPO item);
}
