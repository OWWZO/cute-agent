package org.wwz.ai.domain.agent.runtime.tool.common;


import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.adapter.port.RemoteStreamListener;
import org.wwz.ai.domain.agent.adapter.port.RemoteStreamRequest;

import org.wwz.ai.domain.agent.runtime.dto.CodeInterpreterRequest;
import org.wwz.ai.domain.agent.runtime.dto.CodeInterpreterResponse;
import org.wwz.ai.domain.agent.runtime.dto.File;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import lombok.extern.slf4j.Slf4j;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.util.StringUtil;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.CodeInterpreterToolOutput;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.ToolFileRefMapper;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 代码解释器工具。
 * <p>
 * 将 Python 源码提交到受控执行服务，消费流式结果并把新生成文件转换为稳定 artifact 引用。
 */
@Slf4j
public class CodeInterpreterTool implements BaseTool {

    private static final String DESCRIPTION = """
            这是一个Code interpreter工具，可以写Python代码

            - 严禁用此工具进行处理从非表格文件中提取表格、抽取数据、抽取指标等任务。

            - 严禁处理纯文本文件，例如 .txt, .md , .html 等文件的直接处理。如果需要对这些文件分析，则应该先通过读取这些文件内容，保存成 .csv 文件格式的数据表后再进行处理。

            - 如果上下文中有.xlsx 、.csv 等Excel表格文件需要处理分析，可以直接使用此工具读取 .xlsx 、.csv 等Excel表格文件进行分析处理

            """;

    private static final String PARAMS = """
            {"type":"object","properties":{"task":{"description":"任务的描述，不仅包括提供任务目标、任务的相关要求，还包括详细的完成任务需要的细节信息。详细是指不仅包含上下文中提及的所有与任务的相关内容，同时，包括：用户提供的业务名词、业务背景、数据等相关内容，确保这是一个易于理解、步骤明确、且能完成完整任务的描述。完整任务的定义是所有依赖项都在这里写清楚，明确无歧义，信息无丢失，基于上下文已有的数据进行。禁止编造数据，写出来的程序是基于上下文已有的数据进行。","type":"string"},"fileName":{"description":"最终代码解释器报告文件名称，必填且不超过20个字符（含扩展名），例如：销售趋势分析报告.md","type":"string","maxLength":20}},"required":["task","fileName"]}
            """;

    @Override
    public String getName() {
        return "code_interpreter";
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.mutating(ToolSideEffectScope.SYSTEM, true, false, false);
    }

    @Override
    public String getDescription() {
        return DESCRIPTION;
    }

    @Override
    public Map<String, Object> toParams() {
        return JSON.parseObject(PARAMS);
    }

    @Override
    public Object execute(Object input, AgentContext ctx) {
        if (ctx == null) {
            return buildFailurePayload("code_interpreter 执行失败：缺少 AgentContext");
        }
        try {
            Map<String, Object> params = (Map<String, Object>) input;
            String task = (String) params.get("task");
            String requestedFileName = params.get("fileName") == null
                    ? null
                    : String.valueOf(params.get("fileName"));
            String reportFileName = DeepSearchFileNamePolicy.resolveReportFileName(
                    requestedFileName, "代码解释器输出.md");
            List<String> fileNames = listWorkspaceTopLevelFileNames(ctx);
            CodeInterpreterRequest request = CodeInterpreterRequest.builder()
                    .requestId(ctx.fileScopeId()) // 产物按主会话作用域登记
                    .query(ctx.getQuery())
                    .task(task)
                    .fileName(reportFileName)
                    .fileNames(fileNames)
                    .stream(true)
                    .build();
            ToolArtifactSource artifactSource = ctx.requireCurrentToolArtifactSource(getName());

            // 调用流式 API；execute 等待完整 ToolResult，但中间过程由 listener 实时推送到前端。
            Future<ToolResultPayload> future = callCodeAgentStream(ctx, request, artifactSource);
            return future.get();
        } catch (Exception e) {
            log.error("{} code agent error", ctx.getRequestId(), e);
            return buildFailurePayload("code_interpreter 执行失败：" + e.getMessage());
        }
    }

    /**
     * 列出 Home 根顶层文件名，供 Python 侧感知可用的输入文件。
     * 经 Home API list（Java 直读 Home 迁移第一批，不再本地
     * Files.list Home 根）；无 Home 身份/服务不可用时返回空列表
     * （降级，不抛异常，与旧口径一致）。黑名单条目由 Python
     * 面板口径过滤，不进名单。
     */
    private List<String> listWorkspaceTopLevelFileNames(AgentContext ctx) {
        if (ctx == null || StringUtils.isBlank(ctx.getUserId())
                || ctx.getRuntimeDependencies() == null) {
            return List.of();
        }
        var homeFileClient = ctx.getRuntimeDependencies()
                .getOptionalHomeFileClient();
        if (homeFileClient == null || !homeFileClient.isAvailable()) {
            return List.of();
        }
        try {
            List<String> names = new ArrayList<>();
            String cursor = null;
            // list 单页上限 1000；cursor 翻完为止，页数设防呆上限。
            for (int page = 0; page < 20; page++) {
                var list = homeFileClient.list(
                        ctx.getUserId(), "", "", cursor, 1000);
                for (var entry : list.entries()) {
                    if (!entry.isDir()) {
                        names.add(entry.name());
                    }
                }
                cursor = list.nextCursor();
                if (StringUtils.isBlank(cursor)) {
                    break;
                }
            }
            names.sort(String::compareTo);
            return names;
        } catch (Exception e) {
            log.warn("{} list workspace file names failed", ctx.getRequestId(), e);
            return List.of();
        }
    }

    /**
     * 调用 CodeAgent：细粒度 SSE（任务/过程/步骤思考/代码/执行输出/结论）对齐 data_analysis 累加推送。
     */
    public CompletableFuture<ToolResultPayload> callCodeAgentStream(AgentContext ctx,
                                                                    CodeInterpreterRequest codeRequest,
                                                                    ToolArtifactSource artifactSource) {
        CompletableFuture<ToolResultPayload> future = new CompletableFuture<>();
        try {
            CuteConfig cuteConfig = ctx.requireRuntimeDependencies().requireCuteConfig();
            String url = cuteConfig.getCodeInterpreterUrl() + "/v1/tool/code_interpreter";
            log.info("{} code_interpreter request {}", ctx.getRequestId(), JSONObject.toJSONString(codeRequest));
            String digitalEmployee = ctx.getToolCollection().getDigitalEmployee(getName());
            String messageId = StringUtil.getUUID();
            String toolCallId = artifactSource == null ? null : artifactSource.getToolCallId();
            StringBuilder fullContentBuilder = new StringBuilder();
            List<CodeInterpreterResponse.FileInfo> finalFileInfo = new ArrayList<>();
            AtomicReference<CodeInterpreterResponse> latestResponseRef =
                    new AtomicReference<>(CodeInterpreterResponse.builder()
                            .codeOutput("code_interpreter执行失败")
                            .build());

            ctx.requireRuntimeDependencies().requireRemoteStreamPort().openStream(RemoteStreamRequest.builder()
                    .method("POST")
                    .url(url)
                    .headers(Map.of("Content-Type", "application/json"))
                    .body(JSONObject.toJSONString(codeRequest))
                    .connectTimeoutSeconds(6000L)
                    .readTimeoutSeconds(300000L)
                    .writeTimeoutSeconds(30000L)
                    .callTimeoutSeconds(300000L)
                    .build(), new RemoteStreamListener() {
                @Override
                public void onOpen() {
                    log.info("{} code_interpreter stream opened", ctx.getRequestId());
                }

                @Override
                public void onLine(String line) {
                    if (!line.startsWith("data:")) {
                        return;
                    }
                    String data = line.substring(5).trim();
                    if ("[DONE]".equals(data) || data.startsWith("heartbeat")) {
                        return;
                    }
                    log.info("{} code_interpreter recv data: {}", ctx.getRequestId(), data);
                    CodeInterpreterResponse codeResponse = JSONObject.parseObject(data, CodeInterpreterResponse.class);
                    if (codeResponse == null) {
                        return;
                    }
                    latestResponseRef.set(codeResponse);

                    // 过程区只累加 data（Python 侧已写入任务/思考/代码/输出 Markdown）；
                    // 纯 code 事件只用于产物 fileInfo，避免与 data 中的代码块重复。
                    String chunkText = codeResponse.getData() == null
                            ? ""
                            : String.valueOf(codeResponse.getData());
                    if (StringUtils.isNotBlank(chunkText)) {
                        fullContentBuilder.append(chunkText);
                        if (!chunkText.endsWith("\n")) {
                            fullContentBuilder.append("\n");
                        }
                    }

                    if (Objects.nonNull(codeResponse.getFileInfo()) && !codeResponse.getFileInfo().isEmpty()) {
                        // SSE 可能多次携带 fileInfo，先用最新批次覆盖再逐个登记，避免旧文件混入最终结果。
                        finalFileInfo.clear();
                        finalFileInfo.addAll(codeResponse.getFileInfo());
                        for (CodeInterpreterResponse.FileInfo fileInfo : codeResponse.getFileInfo()) {
                            File file = File.builder()
                                    .fileName(fileInfo.getFileName())
                                    .ossUrl(fileInfo.getOssUrl())
                                    .domainUrl(fileInfo.getDomainUrl())
                                    .fileSize(fileInfo.getFileSize())
                                    .description(fileInfo.getFileName())
                                    .isInternalFile(false)
                                    .build();
                            ctx.registerGeneratedArtifact(artifactSource, file);
                        }
                    }

                    codeResponse.setToolCallId(toolCallId);
                    if (Boolean.TRUE.equals(codeResponse.getIsFinal())) {
                        // final 事件补齐结论和累计正文，确保 UI 与 LLM 看到的是完整而非最后一个 chunk。
                        String conclusion = StringUtils.firstNonBlank(
                                codeResponse.getCodeOutput(),
                                codeResponse.getContent(),
                                chunkText);
                        if (StringUtils.isNotBlank(conclusion)
                                && fullContentBuilder.indexOf(conclusion) < 0) {
                            fullContentBuilder.append("\n").append(conclusion).append("\n");
                        }
                        String full = fullContentBuilder.toString();
                        codeResponse.setData(full);
                        if (StringUtils.isBlank(codeResponse.getCodeOutput())) {
                            codeResponse.setCodeOutput(full);
                        }
                        if (!finalFileInfo.isEmpty()) {
                            codeResponse.setFileInfo(finalFileInfo);
                        }
                        ctx.getPrinter().send(messageId, "code",
                                codeResponse, digitalEmployee, true);
                    } else if (StringUtils.isNotBlank(chunkText)) {
                        // 中间过程统一用 data 推 Markdown 增量；无 data 的 code/file 事件不刷 UI
                        CodeInterpreterResponse progress = CodeInterpreterResponse.builder()
                                .requestsId(codeResponse.getRequestsId())
                                .data(chunkText)
                                .code(codeResponse.getCode())
                                .fileInfo(codeResponse.getFileInfo())
                                .isFinal(false)
                                .toolCallId(toolCallId)
                                .build();
                        ctx.getPrinter().send(messageId, "code",
                                progress, digitalEmployee, false);
                    }
                }

                @Override
                public void onClosed() {
                    // 上游可能在没有 isFinal 标记的情况下直接断流，这里用已累计内容生成一次兜底终态。
                    CodeInterpreterResponse codeResponse = latestResponseRef.get();
                    if (codeResponse.getFileInfo() == null && !finalFileInfo.isEmpty()) {
                        codeResponse.setFileInfo(finalFileInfo);
                    }
                    String full = fullContentBuilder.toString();
                    if (StringUtils.isBlank(full)) {
                        full = StringUtils.defaultString(codeResponse.getCodeOutput());
                    }
                    String display = appendArtifactUrls(full, codeResponse.getFileInfo());
                    if (StringUtils.isNotBlank(display) && !Boolean.TRUE.equals(codeResponse.getIsFinal())) {
                        codeResponse.setData(display);
                        codeResponse.setCodeOutput(StringUtils.firstNonBlank(codeResponse.getCodeOutput(), display));
                        codeResponse.setIsFinal(true);
                        codeResponse.setToolCallId(toolCallId);
                        ctx.getPrinter().send(messageId, "code",
                                codeResponse, digitalEmployee, true);
                    }
                    if (!future.isDone()) {
                        future.complete(buildSuccessPayload(codeResponse, display));
                    }
                }

                @Override
                public void onFailure(Throwable throwable, Integer statusCode, String responseBody) {
                    log.error("{} code_interpreter on failure, statusCode={}, body={}",
                            ctx.getRequestId(), statusCode, responseBody, throwable);
                    if (!future.isDone()) {
                        if (statusCode != null) {
                            future.complete(buildFailurePayload("code_interpreter 执行失败：上游服务返回异常状态 " + statusCode + "。"));
                        } else {
                            future.complete(buildFailurePayload("code_interpreter 执行失败：" + throwable.getMessage()));
                        }
                    }
                }
            });
        } catch (Exception e) {
            log.error("{} code_interpreter request error", ctx.getRequestId(), e);
            future.complete(buildFailurePayload("code_interpreter 执行失败：" + e.getMessage()));
        }

        return future;
    }

    private ToolResultPayload buildSuccessPayload(CodeInterpreterResponse codeResponse, String displayText) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tool", "code_interpreter");
        data.put("ok", Boolean.TRUE);
        if (codeResponse != null) {
            if (StringUtils.isNotBlank(codeResponse.getCodeOutput())) {
                data.put("codeOutput", codeResponse.getCodeOutput());
            }
            if (StringUtils.isNotBlank(codeResponse.getContent())) {
                data.put("content", codeResponse.getContent());
            }
            if (StringUtils.isNotBlank(codeResponse.getExplain())) {
                data.put("explain", codeResponse.getExplain());
            }
            List<CodeInterpreterResponse.FileInfo> files = codeResponse.getFileInfo();
            if (files != null && !files.isEmpty()) {
                List<Map<String, Object>> produced = new ArrayList<>();
                for (CodeInterpreterResponse.FileInfo info : files) {
                    if (info == null) {
                        continue;
                    }
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("file_name", info.getFileName());
                    // relative_path 即 homePath（Home 相对逻辑路径），展示层按它定位。
                    if (StringUtils.isNotBlank(info.getRelativePath())) {
                        row.put("relative_path", info.getRelativePath());
                    }
                    String url = StringUtils.firstNonBlank(info.getDomainUrl(), info.getOssUrl());
                    if (StringUtils.isNotBlank(url)) {
                        row.put("url", url);
                    }
                    produced.add(row);
                }
                data.put("produced_files", produced);
            }
        }
        if (!data.containsKey("codeOutput") && StringUtils.isNotBlank(displayText)) {
            data.put("codeOutput", displayText);
        }
        return ToolResultPayload.fromData(
                data,
                CodeInterpreterToolOutput.builder()
                        .codeOutput(codeResponse == null ? null : codeResponse.getCodeOutput())
                        .content(codeResponse == null ? null : codeResponse.getContent())
                        .code(codeResponse == null ? null : codeResponse.getCode())
                        .explain(codeResponse == null ? null : codeResponse.getExplain())
                        .fileRefs(ToolFileRefMapper.fromCodeInterpreterFileInfo(codeResponse == null ? null : codeResponse.getFileInfo()))
                        .build()
        );
    }

    /**
     * 流式代码解释器在任务结束后才取得上传 URL，需写入 observation 供后续步骤引用。
     */
    private String appendArtifactUrls(String output, List<CodeInterpreterResponse.FileInfo> files) {
        if (Objects.isNull(files) || files.isEmpty()) {
            return output;
        }
        StringBuilder result = new StringBuilder(StringUtils.defaultString(output));
        boolean appended = false;
        for (CodeInterpreterResponse.FileInfo file : files) {
            if (Objects.isNull(file)) {
                continue;
            }
            String url = StringUtils.firstNonBlank(file.getDomainUrl(), file.getOssUrl());
            if (StringUtils.isBlank(url)) {
                continue;
            }
            if (!appended) {
                result.append("\n后续步骤可引用的产物：");
                appended = true;
            }
            result.append("\n- fileName:").append(StringUtils.defaultString(file.getFileName()))
                    .append(" url:").append(url);
        }
        return result.toString();
    }

    private ToolResultPayload buildFailurePayload(String message) {
        return ToolResultPayload.failure(
                message,
                message,
                CodeInterpreterToolOutput.builder()
                        .codeOutput(message)
                        .build(),
                message
        );
    }

}
