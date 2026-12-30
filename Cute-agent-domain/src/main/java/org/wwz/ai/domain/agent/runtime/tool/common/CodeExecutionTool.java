package org.wwz.ai.domain.agent.runtime.tool.common;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpRequest;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.dto.CodeInterpreterResponse;
import org.wwz.ai.domain.agent.runtime.dto.File;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCallIntentSchema;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolCancellationPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolTimeoutPolicy;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** 调用侧 Agent 直接执行 Python 源码，复用受控 code_execution Runner。 */
@Slf4j
public class CodeExecutionTool implements BaseTool {

    private static final Pattern WINDOWS_DRIVE = Pattern.compile("^[A-Za-z]:.*");

    private SkillVirtualPaths skillVirtualPaths;

    /** 与 exec_command 共用 skill 库；由工厂注入，缺省时退化为不推送 skill。 */
    public void setSkillVirtualPaths(SkillVirtualPaths skillVirtualPaths) {
        this.skillVirtualPaths = skillVirtualPaths;
    }

    @Override public String getName() { return "code_execution"; }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.mutating(ToolSideEffectScope.SYSTEM, true, false, null).toBuilder()
                .timeout(ToolTimeoutPolicy.timed(120_000L, 600_000L, true))
                .cancellation(ToolCancellationPolicy.supported(
                        ToolCancellationPolicy.Cleanup.BEST_EFFORT, "代码执行已取消"))
                .build();
    }

    @Override public String getDescription() {
        return "直接在受控 Python 沙箱执行源码。用于计算、数据处理、图表及用户可下载文件生成。\n"
                + "沙箱 cwd 为 Home 根目录（与 exec_command 相同）；相对路径是 Home 相对路径，如 Path('workspace/chart.png')，不要写 workspace/workspace/...；skills/ 在 Home 根下。"
                + "用 Path / open / savefig 等相对路径读写即可，"
                + "例如 Path('chinagt-shanghai-fire-report/index.html').read_text(encoding='utf-8')；"
                + "plt.savefig('chart_上海火灾.png')；df.to_excel('结果_上海火灾.xlsx')。\n"
                + "生成文件不要反复使用 chart.png、结果.xlsx 这类通用名：同名文件会覆盖前一次产物，"
                + "请按任务内容取唯一文件名（如 chart_月度销售.png）。\n"
                + "用 matplotlib/seaborn 生成图表时必须遵守图表质量规范：fig, ax = plt.subplots(figsize=(8, 5))（类别多时加宽），"
                + "savefig 用 dpi=150 且 bbox_inches='tight'，保存前 fig.tight_layout()，标题与轴标签齐全。\n"
                + "柱状图/折线图的数值轴禁止手写小于数据最大值的上限（柱顶会被裁切贴顶）："
                + "ax.set_ylim(0, max(values) * 1.15) 留至少 15% 顶部留白，有负值时下限同理不高于 min(values) * 1.15；"
                + "横向条形图对 xlim 同理。柱顶必须标数值：bars = ax.bar(...); ax.bar_label(bars, padding=3)，"
                + "折线图关键点用 annotate 标数值；类别标签长时旋转（如 rotation=30, ha='right'）或改横向条形，标签不得与轴线/刻度重叠或被裁切。\n"
                + "保存前在脚本里自检：assert ax.get_ylim()[1] >= max(values) * 1.1（横向查 get_xlim），断言不过先修图再保存，不要把裁切的图交付。\n"
                + "本次新增或修改的工作区文件会自动采集上传，前端可预览/下载。\n"
                + "同一会话会复用同一个 Jupyter 沙箱，短间隔内上一次的变量、import 通常会保留，但不保证："
                + "空闲约 20 分钟、沙箱回收或会话切换都会丢内存。"
                + "跨轮使用时，不确定就重新 pd.read_csv(...)；确定要复用就加 try/except NameError 兜底。"
                + "文件改动会同步回工作区。\n"
                + "使用 skill 脚本时，在源码里写 skills/<name>/ 字面量路径（例如 "
                + "sys.path.insert(0, 'skills/data-analysis/scripts')），系统会把该 skill 推到沙箱；"
                + "必须写死字面量，禁止用 f-string 等方式动态拼接 skill 路径。"
                + "不要把每个诊断脚本当成干净进程；重复配置 Django settings 会触发 RuntimeError: Settings already configured。"
                + "需要隔离时，在该次脚本里显式清理变量、重新 import，或用 subprocess 启动独立子进程。\n"
                + "输入数据确定后，多个图表/表格复用同一批输入时，应在一次脚本中生成全部派生列和最终结构，"
                + "并做一次关键断言；探索源数据或修复失败脚本允许必要迭代。"
                + "禁止用 print(\"ok\")、echo 或重复打印同一数据结构来试探语法。\n"
                + "禁止写死宿主绝对路径。"
                + ToolCallIntentSchema.descriptionSuffix();
    }

    @Override public Map<String, Object> toParams() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(ToolCallIntentSchema.FIELD, ToolCallIntentSchema.property());
        properties.put("source", Map.of(
                "type", "string",
                "description", "完整 Python 源码。cwd 为 Home 根；生成文件用 Home 相对路径，例如 Path('workspace/chart_月度销售.png')、"
                        + "plt.savefig('chart_月度销售.png')。同名文件会覆盖前一次产物，不要反复用 chart.png、结果.xlsx 这类通用名。"
                        + "禁止硬编码盘符绝对路径。"
                        + "诊断脚本不要假设是干净 Python 进程；Jupyter 会话会保留上一次执行的变量和 import，"
                        + "重复 settings.configure(...) 会失败，需要干净进程时请在脚本内部用 subprocess。"
                        + "与 workspaceFile 二选一：至少提供一个。"
        ));
        properties.put("timeoutSeconds", Map.of("type", "integer", "minimum", 1, "maximum", 600));
        properties.put("workspaceFile", Map.of("type", "string", "description", "工作区内已有 Python 源码文件，提供时优先执行它"));
        return Map.of(
                "type", "object",
                "properties", properties,
                "required", List.of(ToolCallIntentSchema.FIELD)
        );
    }

    @Override @SuppressWarnings("unchecked")
    public Object execute(Object input, AgentContext context) {
        try {
            Map<String, Object> params = input instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
            String source = params.get("source") == null ? "" : StringUtils.trimToEmpty(String.valueOf(params.get("source")));
            String workspaceFileArg = stringValue(params.get("workspaceFile"));
            if (source.isBlank() && StringUtils.isBlank(workspaceFileArg)) {
                return ToolResultPayload.failure(
                        "source 与 workspaceFile 必须提供一个",
                        "source 与 workspaceFile 必须提供一个",
                        null,
                        "missing source");
            }
            ToolArtifactSource artifactSource = context.requireCurrentToolArtifactSource(getName());
            CuteConfig config = context.getRuntimeDependencies().requireCuteConfig();
            String ownerKey = SandboxOwnerResolver.resolve(context);
            if (ownerKey == null) {
                return ToolResultPayload.failureFrom("缺少用户身份，无法执行代码", null);
            }
            String fileScopeId = context.fileScopeId();
            Path workspaceRoot = context.homePhysicalRoot();
            if (workspaceRoot == null) {
                return ToolResultPayload.failureFrom("缺少用户 Home，无法执行代码", null);
            }
            // 显式白名单：模型参数里的其它键（skillLibraryRoot / fileNames / importTier 等）
            // 一律不进远端请求体，避免夹带服务端专属字段。
            Map<String, Object> request = new LinkedHashMap<>();
            request.put("requestId", fileScopeId);
            request.put("sessionId", fileScopeId);
            request.put("ownerKey", ownerKey);
            request.put("workspaceRoot", workspaceRoot.toString());
            request.put("permissionProfile", "workspace");
            request.put("disabledSkillNames", context.getDisabledSkillNames() == null
                    ? List.of()
                    : new ArrayList<>(context.getDisabledSkillNames()));
            Object timeoutSeconds = params.get("timeoutSeconds");
            if (timeoutSeconds instanceof Number) {
                request.put("timeoutSeconds", timeoutSeconds);
            }
            String workspaceFile = validateWorkspaceFile(workspaceFileArg);
            if (workspaceFile != null) {
                request.put("workspaceFile", workspaceFile);
            }
            String skillLibraryRoot = null;
            if (skillVirtualPaths != null && skillVirtualPaths.isEnabled()) {
                try {
                    skillLibraryRoot = skillVirtualPaths.requireLibraryRoot().toString();
                } catch (Exception e) {
                    log.warn("{} skill library root unavailable: {}",
                            context.getRequestId(), e.getMessage());
                }
            }
            if (skillLibraryRoot != null) {
                request.put("skillLibraryRoot", skillLibraryRoot);
            }
            if (source.isBlank()) {
                // 远端 source 必填；workspaceFile 模式传不会被执行的合法占位源码。
                request.put("source", "pass");
            } else {
                request.put("source", source);
            }
            // 远端执行统一绑定当前会话工作区；返回文件再登记到当前 tool artifact source，形成可回放的产物链。
            String endpoint = SandboxRemoteEndpoint.toolUrl(
                    config.getCodeInterpreterUrl(), "/v1/tool/code_execution");
            String body = context.getRuntimeDependencies().requireRemoteHttpPort().execute(RemoteHttpRequest.builder()
                    .method("POST").url(endpoint)
                    .headers(Map.of("Content-Type", "application/json")).body(JSON.toJSONString(request))
                    .connectTimeoutSeconds(60L).readTimeoutSeconds(660L).writeTimeoutSeconds(60L).callTimeoutSeconds(660L).build());
            JSONObject response = JSON.parseObject(body);
            List<CodeInterpreterResponse.FileInfo> fileInfo = JSON.parseArray(response.getString("fileInfo"), CodeInterpreterResponse.FileInfo.class);
            if (fileInfo == null) fileInfo = List.of();
            for (CodeInterpreterResponse.FileInfo info : fileInfo) {
                // 只登记执行服务明确返回的文件，不扫描整个工作区，避免把历史产物误归入本次调用。
                String relativePath = StringUtils.firstNonBlank(
                        info.getRelativePath(), info.getFileName());
                context.registerGeneratedArtifact(artifactSource, File.builder().fileName(info.getFileName())
                        .ossUrl(info.getOssUrl()).domainUrl(info.getDomainUrl()).fileSize(info.getFileSize())
                        .relativePath(relativePath)
                        .description(relativePath).isInternalFile(false).build());
            }
            if (!fileInfo.isEmpty() && context.getPrinter() != null) {
                Map<String, Object> event = new LinkedHashMap<>();
                event.put("command", "Python 代码执行产物"); event.put("toolCallId", artifactSource.getToolCallId());
                event.put("toolName", artifactSource.getToolName());
                // 代码执行产物属于执行细节，只同步文件树，不再另起文件卡。
                event.put("fileListOnly", true);
                event.put("requestId", fileScopeId);
                event.put("sessionId", fileScopeId);
                event.put("fileInfo", fileInfo);
                context.getPrinter().send("file", event, null);
            }
            String status = response.getString("status");
            String errorType = StringUtils.defaultIfBlank(
                    response.getString("error_type"), response.getString("errorType"));
            Integer exitCode = response.getInteger("exit_code");
            if (exitCode == null) {
                exitCode = response.getInteger("returncode");
            }
            // 业务结果：代码真的跑了、只是非零退出（断言/运行时异常/语法错误）。
            // 与 shell 同口径，ok 表示执行通道成功，不记工具失败、不爆红；
            // 退出码与 stdout/stderr 交给模型判断。旧边车无 error_type 时，
            // status=error + 已知退出码同样按业务结果结算。
            boolean businessResult = "ok".equals(status)
                    || ("error".equals(status)
                            && ("runtime".equals(errorType) || "syntax".equals(errorType)
                                    || (StringUtils.isBlank(errorType) && exitCode != null)));
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("tool", "code_execution");
            data.put("status", status);
            data.put("stdout", StringUtils.defaultString(response.getString("stdout")));
            String stderr = StringUtils.defaultString(response.getString("stderr"));
            if (businessResult && !"ok".equals(status) && StringUtils.isBlank(stderr)) {
                // 语法错误等场景边车只给 error 文案；并入 stderr 保证详情与
                // 模型上下文都有输出，业务 payload 不再带 error 键触发爆红扫描。
                stderr = StringUtils.defaultString(response.getString("error"));
            }
            data.put("stderr", stderr);
            if (exitCode != null) {
                data.put("exit_code", exitCode);
            }
            if (StringUtils.isNotBlank(errorType)) {
                data.put("error_type", errorType);
            }
            if (response.get("workspaceSync") != null) {
                data.put("workspace_sync", response.get("workspaceSync"));
            }
            if (response.get("deletedFiles") != null) {
                data.put("deleted_files", response.get("deletedFiles"));
            }
            if (response.get("result") != null) {
                data.put("result", response.get("result"));
            }
            if (!businessResult && StringUtils.isNotBlank(response.getString("error"))) {
                data.put("error", response.getString("error"));
            }
            if (!fileInfo.isEmpty()) {
                List<Map<String, Object>> files = new java.util.ArrayList<>();
                for (CodeInterpreterResponse.FileInfo info : fileInfo) {
                    if (info == null) {
                        continue;
                    }
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("file_name", info.getFileName());
                    row.put("relative_path", StringUtils.firstNonBlank(
                            info.getRelativePath(), info.getFileName()));
                    String url = StringUtils.firstNonBlank(info.getDomainUrl(), info.getOssUrl());
                    if (StringUtils.isNotBlank(url)) {
                        row.put("url", url);
                    }
                    if (info.getFileSize() != null) {
                        row.put("file_size", info.getFileSize());
                    }
                    files.add(row);
                }
                data.put("produced_files", files);
            }
            if (!businessResult) {
                // 通道失败才爆红：超时、权限拒绝、技能不存在、工作区同步冲突、
                // 边车内部错误、参数/绑定错误（status 缺失、带 code/message）。
                // stdout/stderr/result 仍保留在失败 payload 中，模型需要这些上下文才能决定是否重试。
                data.put("ok", Boolean.FALSE);
                String failureMessage = StringUtils.firstNonBlank(
                        response.getString("error"),
                        response.getString("message"),
                        "timeout".equals(status) ? "code_execution timed out" : null,
                        "code_execution failed");
                return ToolResultPayload.failureFrom(failureMessage, data);
            }
            data.put("ok", Boolean.TRUE);
            return ToolResultPayload.fromData(data);
        } catch (Exception e) {
            log.error("{} code_execution failed", context == null ? "unknown" : context.getRequestId(), e);
            return ToolResultPayload.failureFrom("code_execution 执行失败：" + e.getMessage(), null);
        }
    }

    /** workspaceFile 必须是工作区内相对路径，拒绝绝对路径、盘符与 {@code ..} 穿越。 */
    static String validateWorkspaceFile(String raw) {
        if (StringUtils.isBlank(raw)) {
            return null;
        }
        return validateWorkspacePath(raw.trim());
    }

    private static String validateWorkspacePath(String raw) {
        String normalized = raw.replace('\\', '/').trim();
        if (normalized.isEmpty() || normalized.startsWith("/") || normalized.startsWith("~")
                || WINDOWS_DRIVE.matcher(normalized).matches()) {
            throw new IllegalArgumentException("不允许工作区外绝对路径: " + raw);
        }
        Path relative = Path.of(normalized).normalize();
        if (relative.isAbsolute() || relative.startsWith("..")) {
            throw new IllegalArgumentException("路径不能逃逸会话工作区: " + raw);
        }
        return relative.toString().replace('\\', '/');
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
