package org.wwz.ai.trigger.http.admin;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.agent.dataquery.ChatMetricAdminApplicationService;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatMetric;
import org.wwz.ai.trigger.http.admin.vo.ChatMetricRespVO;
import org.wwz.ai.trigger.http.admin.vo.ChatMetricUpsertReqVO;
import org.wwz.ai.types.enums.ResponseCode;

import jakarta.annotation.Resource;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 指标字典管理 HTTP 适配器。
 *
 * <p>只负责 VO 与领域对象互转；编码格式、模型归属、聚合方式与唯一性校验
 * 由 {@link ChatMetricAdminApplicationService} 负责。取数工具每次直接读库，
 * 写入后无需额外刷新缓存。</p>
 */
@RestController
@RequestMapping("/api/v1/admin/chat-metrics")
public class ChatMetricAdminController {

    @Resource
    private ChatMetricAdminApplicationService chatMetricAdminApplicationService;

    @GetMapping("/query-list")
    public Response<List<ChatMetricRespVO>> queryList(
            @RequestParam(value = "modelCode", required = false) String modelCode,
            @RequestParam(value = "keyword", required = false) String keyword) {
        List<ChatMetric> list = chatMetricAdminApplicationService.list(modelCode, keyword);
        List<ChatMetricRespVO> data = list == null
                ? List.of()
                : list.stream().map(this::toRespVO).collect(Collectors.toList());
        return success(data);
    }

    @PostMapping("/create")
    public Response<Boolean> create(@RequestBody ChatMetricUpsertReqVO request) {
        try {
            return success(chatMetricAdminApplicationService.create(toDomain(request)));
        } catch (IllegalArgumentException ex) {
            return fail(ex.getMessage());
        }
    }

    @PutMapping("/update")
    public Response<Boolean> update(@RequestBody ChatMetricUpsertReqVO request) {
        try {
            return success(chatMetricAdminApplicationService.update(toDomain(request)));
        } catch (IllegalArgumentException ex) {
            return fail(ex.getMessage());
        }
    }

    @DeleteMapping("/{id}")
    public Response<Boolean> delete(@PathVariable("id") Long id) {
        try {
            return success(chatMetricAdminApplicationService.delete(id));
        } catch (IllegalArgumentException ex) {
            return fail(ex.getMessage());
        }
    }

    private ChatMetric toDomain(ChatMetricUpsertReqVO request) {
        if (request == null) {
            return null;
        }
        ChatMetric metric = new ChatMetric();
        metric.setId(request.getId());
        metric.setMetricCode(request.getMetricCode());
        metric.setDisplayName(request.getDisplayName());
        metric.setSynonyms(request.getSynonyms());
        metric.setModelCode(request.getModelCode());
        metric.setFormula(request.getFormula());
        metric.setAggregation(request.getAggregation());
        metric.setUnit(request.getUnit());
        metric.setTimeColumn(request.getTimeColumn());
        metric.setDefaultFilter(request.getDefaultFilter());
        metric.setDescription(request.getDescription());
        metric.setStatus(request.getStatus());
        return metric;
    }

    private ChatMetricRespVO toRespVO(ChatMetric metric) {
        ChatMetricRespVO vo = new ChatMetricRespVO();
        vo.setId(metric.getId());
        vo.setMetricCode(metric.getMetricCode());
        vo.setDisplayName(metric.getDisplayName());
        vo.setSynonyms(metric.getSynonyms());
        vo.setModelCode(metric.getModelCode());
        vo.setFormula(metric.getFormula());
        vo.setAggregation(metric.getAggregation());
        vo.setUnit(metric.getUnit());
        vo.setTimeColumn(metric.getTimeColumn());
        vo.setDefaultFilter(metric.getDefaultFilter());
        vo.setDescription(metric.getDescription());
        vo.setStatus(metric.getStatus());
        return vo;
    }

    private static <T> Response<T> success(T data) {
        return Response.<T>builder()
                .code(ResponseCode.SUCCESS.getCode())
                .info(ResponseCode.SUCCESS.getInfo())
                .data(data)
                .build();
    }

    private static <T> Response<T> fail(String info) {
        return Response.<T>builder()
                .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                .info(info == null ? ResponseCode.ILLEGAL_PARAMETER.getInfo() : info)
                .build();
    }
}
