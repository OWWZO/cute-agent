package org.wwz.ai.test.domain;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import org.junit.Assert;
import org.junit.Test;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/**
 * 最终 DDD 静态守卫。
 * <p>
 * 锁定当前已成立的边界规则，防止后续批次回流。已明确登记为延期的规则不在此断言：
 * <ul>
 *     <li>Ledger DAO 仍直接返回 domain ledger entity（PO 分离未完成，R7 延期项）；</li>
 *     <li>Case 仍引用 {@code domain.agent.cute.config.CuteConfig}（过渡态共享配置，R3 延期项）。</li>
 * </ul>
 * <p>
 * 架构降熵 P0 批次4（2026-12-24）新增三条「存量白名单、只许减少」规则：
 * trigger 不得 import domain、case 不得 import api（含热点 DTO）、domain 不得
 * import Spring。存量违规逐文件登记在下方白名单（路径为仓库相对路径），
 * 规则只禁新增；白名单中的文件若已无违规，测试会报错要求删掉对应条目，
 * 防止白名单只增不减。清理路径：
 * <ul>
 *     <li>trigger→domain（41 文件）：控制器/mapper 改经 case 应用服务与
 *     api/types DTO 中转，domain 类型不再穿透到 HTTP 层；热点 5 文件随
 *     热点独立模块（P3）一并消失。</li>
 *     <li>case→api（10 文件，全为热点 DTO）：热点 DTO 下沉 types 或随热点
 *     独立模块（P3）迁出，case 只产出自己的应用层模型、由 trigger 映射。</li>
 *     <li>domain→Spring（73 文件）：@Service/@Component 等装配注解迁出
 *     domain、改由 app 显式注册 bean，事务/工具类依赖改构造器注入的端口；
 *     rag/dataquery 隔离（P3）后其中 13 个文件随模块迁出。</li>
 * </ul>
 */
public class DddArchitectureGuardTest {

    private static final Path DOMAIN = BoundaryTestPaths.moduleMainJava("Cute-agent-domain");
    private static final Path CASE = BoundaryTestPaths.moduleMainJava("Cute-agent-case");
    private static final Path TRIGGER = BoundaryTestPaths.moduleMainJava("Cute-agent-trigger");
    private static final Path INFRA = BoundaryTestPaths.moduleMainJava("Cute-agent-infrastructure");

    private static final String[] DOMAIN_FORBIDDEN_IMPORTS = {
            "import org.apache.ibatis",
            "import com.baomidou",
            "import org.elasticsearch",
            "import io.qdrant",
            "import okhttp3",
            "import org.springframework.ai",
            "import io.modelcontextprotocol",
            "import org.springframework.web.reactive",
            "import reactor.core.publisher",
            "import org.springframework.jdbc",
            "import jakarta.servlet"
    };

    // 存量白名单（2026-12-24 实查 41 文件）：trigger 直接 import domain。
    // trigger pom 未声明 domain 依赖、靠 case 传递依赖偷渡；新增文件不得加入，
    // 清理一个删一个（见类注释清理路径）。
    private static final Set<String> TRIGGER_DOMAIN_IMPORT_WHITELIST = Set.of(
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/ChatMetricAdminController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/FeaturedConversationAdminController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/McpPromptAdminController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/SkillAdminController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/SubAgentDefinitionAdminController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/mapper/ApiConfigMapper.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/mapper/McpConfigMapper.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/mapper/ModelConfigMapper.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentBrowserController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentCommandController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationProjectionController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentFaviconController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentFeaturedConversationController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentFileController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionCapabilityController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionQueryController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentWorkspaceController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/OpenUiRepairController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/mapper/ConversationRunReplayVoMapper.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/mapper/GptQueryRequestMapper.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/ConversationRunReplayRespVO.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/ConversationRunSummaryRespVO.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/BrowserPairingController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/BrowserRelayFrameMapper.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/BrowserRelayHub.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/BrowserRelayRpcMapper.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/InternalBrowserRpcController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/bsk/BskConnectionRegistry.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/catalog/mapper/CatalogResponseMapper.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/channel/ChannelBindingController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/events/ExternalEventAdapter.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/events/ExternalWebhookController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/events/GenericWebhookAdapter.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/events/GitHubWebhookAdapter.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/events/InternalEventController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/admin/HotspotAdminEvaluationController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/admin/HotspotAdminFeedbackController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/media/HotspotImageProxyController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/media/HotspotOgController.java",
            "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/support/HotspotPublicResponder.java"
    );

    // 存量白名单（2026-12-24 实查 10 文件）：case import api 热点 DTO
    // （org.wwz.ai.api.hotspot.*）。旧规则只禁 api.dto/api.response、变相豁免了
    // 热点，本批收紧为禁全部 api 包、存量逐文件登记。
    private static final Set<String> CASE_API_IMPORT_WHITELIST = Set.of(
            "Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/agent/HotspotAgentAnswerService.java",
            "Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/mcp/HotspotMcpToolService.java",
            "Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/publication/HotspotReportQueryService.java",
            "Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/publication/HotspotSelectedSyncService.java",
            "Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/publication/HotspotSiteMapper.java",
            "Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/publication/HotspotSiteQueryService.java",
            "Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/publication/HotspotStoryQueryService.java",
            "Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/publication/HotspotTopicService.java",
            "Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/publication/HotspotV1Mapper.java",
            "Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/publication/HotspotV1QueryService.java"
    );

    // 存量白名单（2026-12-24 实查 73 文件）：domain import Spring
    // （stereotype/beans/transaction 为主）。domain pom 仍依赖 spring，
    // 本规则只管 import 层；新增文件不得加入，清理一个删一个。
    private static final Set<String> DOMAIN_SPRING_IMPORT_WHITELIST = Set.of(
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/SessionTitleGenerator.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/favicon/FaviconResolver.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/cute/config/CuteConfig.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/image/service/impl/ImageGenerationBatchPersistenceServiceImpl.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/image/service/impl/ImageGenerationExecutionKernelImpl.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerRunSupport.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/ExecutionLedgerQueryServiceImpl.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/LedgerTimelineProjectionWriter.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryReplayService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/DataAgentQueryServiceImpl.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/Nl2SqlQueryService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/TableRagService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/capability/DataAgentCapabilityRecoveryService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/capability/DataAgentCapabilityRegistry.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/model/config/DataQuerySettings.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/service/ChatModelInfoService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/service/ChatModelSchemaService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/service/ColumnValueSyncService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/service/SchemaRecallService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/service/TextEmbeddingService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/service/VectorIndexService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/service/VectorService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/CuteRuntimeDependencies.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/askuser/UserQuestionYieldService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/ActiveAgentRunRegistry.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/DefaultRunCanceller.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/capability/SessionCapabilityService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/desktopcontrol/DesktopControlYieldService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/handler/CanonicalAgentStreamEventHandler.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmModelCatalog.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/openui/OpenUiAutofixService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/planmode/PendingPlanApprovalRegistry.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/planmode/PlanApprovalYieldService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/planmode/PlanArtifactStore.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/settlement/DefaultRunSettlementService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentDefinitionLoader.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRegistry.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentSessionToolScope.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/ImageGenerationTool.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/MultiModalAgent.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/openui/OpenUiCatalogLoadStateStore.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillLoader.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillMarkdownParser.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillMaterializer.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPackageService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPathGuard.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillRuntimeLayout.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillScriptDiscoverer.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillVirtualPaths.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/WorkspaceBashExecutor.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/state/SkillViewLoadStateStore.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspacePathGuard.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceReadStateStore.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceService.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceSessionFileMaterializer.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/yieldcard/AfterCommitCardSender.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/CloseTurnNode.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/FailedTurnNode.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/PrepareAgentContextNode.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/RunReactLoopNode.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/factory/DefaultPlanSolveAgentExecuteStrategyFactory.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/react/step/CloseTurnNode.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/react/step/FailedTurnNode.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/react/step/PrepareAgentContextNode.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/react/step/RunReactLoopNode.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/react/step/factory/DefaultReactAgentExecuteStrategyFactory.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/support/PrepareAgentContextAssembly.java",
            "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/support/ReactTurnCloseSupport.java"
    );

    @Test
    public void domainMustNotImportTechnicalClients() throws IOException {
        List<String> offenders = scanImports(DOMAIN, DOMAIN_FORBIDDEN_IMPORTS);
        Assert.assertTrue("domain 不得 import 技术客户端/持久化实现: " + offenders, offenders.isEmpty());
    }

    @Test
    public void caseMustNotImportInfrastructure() throws IOException {
        List<String> offenders = scanImports(CASE, new String[]{"import org.wwz.ai.infrastructure"});
        Assert.assertTrue("case 不得 import infrastructure: " + offenders, offenders.isEmpty());
    }

    @Test
    public void triggerMustNotImportInfrastructure() throws IOException {
        List<String> offenders = scanImports(TRIGGER, new String[]{"import org.wwz.ai.infrastructure"});
        Assert.assertTrue("trigger 不得 import infrastructure: " + offenders, offenders.isEmpty());
    }

    @Test
    public void triggerMustNotImportDomainBeyondWhitelist() throws IOException {
        assertWhitelistOnlyShrinks("trigger 不得 import domain", TRIGGER,
                new String[]{"org.wwz.ai.domain"}, TRIGGER_DOMAIN_IMPORT_WHITELIST);
    }

    @Test
    public void caseMustNotImportApiBeyondWhitelist() throws IOException {
        assertWhitelistOnlyShrinks("case 不得 import api（含热点 DTO）", CASE,
                new String[]{"org.wwz.ai.api"}, CASE_API_IMPORT_WHITELIST);
    }

    @Test
    public void domainMustNotImportSpringBeyondWhitelist() throws IOException {
        assertWhitelistOnlyShrinks("domain 不得 import Spring", DOMAIN,
                new String[]{"org.springframework"}, DOMAIN_SPRING_IMPORT_WHITELIST);
    }

    @Test
    public void packageReferenceScannerFindsImportsStaticImportsAndQualifiedNames() throws IOException {
        String[] references = {
                "import org.springframework.context.ApplicationContext; class Fixture {}",
                "import static org.springframework.util.StringUtils.hasText; class Fixture {}",
                "import org /* gap */ .\n springframework . context . ApplicationContext; class Fixture {}",
                "class Fixture { boolean hasText = org .\n springframework /* gap */ . util.StringUtils.hasText(\"text\"); }"
        };

        for (String source : references) {
            Assert.assertTrue(source, containsPackageReference(source, "org.springframework"));
        }
    }

    @Test
    public void packageReferenceScannerIgnoresCommentsAndStringLiterals() throws IOException {
        String source = "// org.springframework.context.ApplicationContext\n"
                + "/* import static org.springframework.util.StringUtils.hasText; */\n"
                + "class Fixture { String name = \"org.springframework.context.ApplicationContext\"; }";
        String textBlock = "class Fixture { String name = \"\"\"\n"
                + "org.springframework.context.ApplicationContext\n\"\"\"; }";

        Assert.assertFalse(containsPackageReference(source, "org.springframework"));
        Assert.assertFalse(containsPackageReference(textBlock, "org.springframework"));
    }

    @Test
    public void packageReferenceScannerRequiresPackageBoundary() throws IOException {
        Assert.assertFalse(containsPackageReference(
                "class Fixture { String name = org.springframeworkx.context.ApplicationContext.class.getName(); }",
                "org.springframework"));
    }

    @Test
    public void triggerMustNotImplementLegacyApiAdminService() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(TRIGGER)) {
            for (Path file : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                String content = Files.readString(file, StandardCharsets.UTF_8);
                if (content.contains("implements IAiClientApiAdminService")
                        || content.contains("implements IAiClientModelAdminService")
                        || content.contains("implements IAiClientToolMcpAdminService")) {
                    offenders.add(file.toString());
                }
            }
        }
        Assert.assertTrue("trigger 不得再 implements 旧 API Admin Service: " + offenders, offenders.isEmpty());
    }

    @Test
    public void persistenceObjectsMustNotImportDomainModel() throws IOException {
        Path poDir = INFRA.resolve("org/wwz/ai/infrastructure/dao/po");
        List<String> offenders = scanImports(poDir, new String[]{"import org.wwz.ai.domain"});
        Assert.assertTrue("PO 不得引用 domain 模型: " + offenders, offenders.isEmpty());
    }

    @Test
    public void domainMustNotOwnMapperOrBaseMapper() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(DOMAIN)) {
            for (Path file : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                String content = Files.readString(file, StandardCharsets.UTF_8);
                if (content.contains("@Mapper") || content.contains("BaseMapper<")) {
                    offenders.add(file.toString());
                }
            }
        }
        Assert.assertTrue("domain 不得持有 @Mapper / BaseMapper: " + offenders, offenders.isEmpty());
    }

    /**
     * 存量白名单守卫：违规文件集合必须恰好等于白名单。
     * 多出 = 新增违规（或白名单被擅自扩大后又改回），少了 = 已清理但条目未删，
     * 两种情况都报错，逼白名单只许减少、不许过期留存。
     */
    private void assertWhitelistOnlyShrinks(String rule, Path root, String[] packagePrefixes,
                                           Set<String> whitelist) throws IOException {
        Set<String> offenders = scanImportingFiles(root, packagePrefixes);
        Set<String> added = new TreeSet<>(offenders);
        added.removeAll(whitelist);
        Set<String> stale = new TreeSet<>(whitelist);
        stale.removeAll(offenders);
        Assert.assertTrue(rule + "，新增违规文件（不得往白名单里加，先改走合规依赖方向）: " + added,
                added.isEmpty());
        Assert.assertTrue(rule + "，白名单条目已无违规、请删掉对应条目（白名单只许减少）: " + stale,
                stale.isEmpty());
    }

    private Set<String> scanImportingFiles(Path root, String[] packagePrefixes) throws IOException {
        Set<String> offenders = new TreeSet<>();
        Path projectRoot = BoundaryTestPaths.projectRoot();
        List<Path> javaFiles;
        try (Stream<Path> paths = Files.walk(root)) {
            javaFiles = paths.filter(path -> path.toString().endsWith(".java")).toList();
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            Iterable<? extends JavaFileObject> sourceFiles = fileManager.getJavaFileObjectsFromPaths(javaFiles);
            JavacTask task = (JavacTask) compiler.getTask(null, fileManager, null,
                    List.of("-proc:none"), null, sourceFiles);
            for (CompilationUnitTree unit : task.parse()) {
                Path sourceFile = Path.of(unit.getSourceFile().toUri());
                if (hasPackageReference(unit, packagePrefixes)) {
                    offenders.add(projectRoot.relativize(sourceFile).toString().replace('\\', '/'));
                }
            }
        }
        return offenders;
    }

    private boolean containsPackageReference(String source, String packagePrefix) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        JavaFileObject fixture = new SimpleJavaFileObject(URI.create("string:///Fixture.java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return source;
            }
        };
        JavacTask task = (JavacTask) compiler.getTask(null, null, null,
                List.of("-proc:none"), null, List.of(fixture));
        for (CompilationUnitTree unit : task.parse()) {
            if (hasPackageReference(unit, new String[]{packagePrefix})) {
                return true;
            }
        }
        return false;
    }

    private boolean hasPackageReference(CompilationUnitTree unit, String[] packagePrefixes) {
        Set<String> references = new TreeSet<>();
        new TreeScanner<Void, Void>() {
            @Override
            public Void visitImport(ImportTree node, Void unused) {
                addMatchingPrefix(node.getQualifiedIdentifier().toString(), packagePrefixes, references);
                return super.visitImport(node, unused);
            }

            @Override
            public Void visitMemberSelect(MemberSelectTree node, Void unused) {
                addMatchingPrefix(node.toString(), packagePrefixes, references);
                return super.visitMemberSelect(node, unused);
            }
        }.scan(unit, null);
        return !references.isEmpty();
    }

    private void addMatchingPrefix(String qualifiedName, String[] packagePrefixes, Set<String> references) {
        for (String prefix : packagePrefixes) {
            if (qualifiedName.equals(prefix) || qualifiedName.startsWith(prefix + ".")) {
                references.add(qualifiedName);
            }
        }
    }

    private List<String> scanImports(Path root, String[] prefixes) throws IOException {
        List<String> offenders = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            return offenders;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path file : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                String content = Files.readString(file, StandardCharsets.UTF_8);
                for (String prefix : prefixes) {
                    if (content.contains(prefix)) {
                        offenders.add(file + " -> " + prefix);
                        break;
                    }
                }
            }
        }
        return offenders;
    }
}
