package org.wwz.ai.infrastructure.hotspot.prerender;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.publication.HotspotPrerenderPort;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryArchiveRow;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 使用 Playwright Java 预渲染公开页面。浏览器不可用或单页失败时只记录失败，
 * 不删除既有快照，由 Nginx 回退到 SPA index.html。
 */
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotPrerenderService implements HotspotPrerenderPort {

    private final HotspotProperties properties;
    private final HotspotPublicQueryRepository repository;
    private final HotspotTopicCatalog catalog;

    public HotspotPrerenderService(HotspotProperties properties,
                                   HotspotPublicQueryRepository repository,
                                   HotspotTopicCatalog catalog) {
        this.properties = properties;
        this.repository = repository;
        this.catalog = catalog == null ? HotspotTopicCatalog.empty() : catalog;
    }

    @Override
    public PrerenderResult prerender() {
        if (!properties.getPrerender().isEnabled()) {
            return new PrerenderResult(false, 0, 0, "disabled");
        }
        List<String> paths = routes();
        if (paths.isEmpty()) {
            return new PrerenderResult(true, 0, 0, "no routes");
        }
        Path outputRoot = Path.of(properties.getPrerender().getOutputDir())
                .toAbsolutePath().normalize();
        int timeoutMs = Math.max(5, properties.getPrerender().getTimeoutSeconds()) * 1000;
        int rendered = 0;
        int failed = 0;
        String note = "ok";
        try (Playwright playwright = Playwright.create()) {
            Browser browser = playwright.chromium().launch(
                    new BrowserType.LaunchOptions().setHeadless(true));
            try {
                Page page = browser.newPage();
                page.setDefaultTimeout(timeoutMs);
                for (String path : paths) {
                    try {
                        page.navigate(properties.getSiteUrl() + path,
                                new Page.NavigateOptions().setTimeout(timeoutMs));
                        try {
                            page.waitForLoadState(
                                    com.microsoft.playwright.options.LoadState.NETWORKIDLE,
                                    new Page.WaitForLoadStateOptions().setTimeout(timeoutMs));
                        } catch (RuntimeException ignored) {
                            // SPA 长连接或慢接口不应阻塞快照，按当前 DOM 落盘。
                        }
                        String html = page.content();
                        if (html == null || html.isBlank()) {
                            failed++;
                            continue;
                        }
                        writeSnapshot(outputRoot, path, html);
                        rendered++;
                    } catch (RuntimeException e) {
                        failed++;
                    }
                }
                page.close();
            } finally {
                browser.close();
            }
        } catch (Throwable e) {
            note = "browser unavailable: " + e.getClass().getSimpleName();
            return new PrerenderResult(true, rendered, paths.size() - rendered, note);
        }
        writeManifest(outputRoot, rendered, failed, note);
        return new PrerenderResult(true, rendered, failed, note);
    }

    private List<String> routes() {
        Set<String> paths = new LinkedHashSet<>();
        JSONObject root = readRoutes();
        if (root != null) {
            for (Object raw : root.getJSONArray("routes") == null
                    ? List.of() : root.getJSONArray("routes")) {
                if (raw != null) {
                    paths.add(String.valueOf(raw));
                }
            }
        }
        int limit = Math.max(1, properties.getPrerender().getMaxDynamicPerKind());
        try {
            for (PublicItem item : repository.listIndexableItems(limit)) {
                paths.add("/hotspot/items/" + item.getArticleId());
            }
            for (StoryArchiveRow story : repository.listPublicStories(limit, 0)) {
                if (story.sourceCount() >= 2) {
                    paths.add("/hotspot/story/" + story.publicId());
                }
            }
            for (HotspotTopicCatalog.Topic topic : catalog.getTopics()) {
                paths.add("/hotspot/topics/" + topic.getSlug());
            }
            for (ReportKind kind : ReportKind.values()) {
                for (var report : repository.listReports(kind, limit)) {
                    paths.add("/hotspot/" + kind.value() + "/" + report.getKey());
                }
            }
        } catch (RuntimeException ignored) {
            // 数据库暂不可用时仍保留静态路由快照，不阻断任务。
        }
        return List.copyOf(paths);
    }

    private static JSONObject readRoutes() {
        ClassPathResource resource = new ClassPathResource("hotspot/prerender-routes.json");
        try (InputStream input = resource.getInputStream()) {
            return JSON.parseObject(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeSnapshot(Path outputRoot, String path, String html) {
        Path target = outputRoot.resolve(path.replaceFirst("^/+", ""))
                .resolve("index.html").normalize();
        if (!target.startsWith(outputRoot)) {
            return;
        }
        try {
            Files.createDirectories(target.getParent());
            Path temp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.writeString(temp, html, StandardCharsets.UTF_8);
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new IllegalStateException("failed to write snapshot " + path, e);
        }
    }

    private static void writeManifest(Path outputRoot, int rendered, int failed, String note) {
        JSONObject manifest = new JSONObject(true);
        manifest.put("generatedAt", Instant.now().toString());
        manifest.put("rendered", rendered);
        manifest.put("failed", failed);
        manifest.put("note", note);
        manifest.put("spaFallback", "index.html");
        try {
            Files.createDirectories(outputRoot);
            Files.writeString(outputRoot.resolve("manifest.json"),
                    manifest.toJSONString(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // 清单写入失败不影响已有快照与 SPA 回退。
        }
    }
}
