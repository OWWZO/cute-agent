package org.wwz.ai.config.hotspot;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.TypeReference;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.admin.HotspotEvaluationService;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 启动时导入指定的评测报告文件或目录（AIHOT {meta, models} 格式）。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "hotspot.evaluation", name = "import-report")
public class HotspotEvaluationImportRunner implements ApplicationRunner {

    private final HotspotProperties properties;
    private final HotspotEvaluationService evaluationService;

    public HotspotEvaluationImportRunner(HotspotProperties properties,
                                         HotspotEvaluationService evaluationService) {
        this.properties = properties;
        this.evaluationService = evaluationService;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        String configured = properties.getEvaluation().getImportReport();
        if (configured == null || configured.isBlank()) {
            return;
        }
        Path path = Path.of(configured.trim());
        List<Path> files = new ArrayList<>();
        if (Files.isDirectory(path)) {
            try (var stream = Files.list(path)) {
                stream.filter(file -> file.getFileName().toString().endsWith(".json"))
                        .sorted(Comparator.comparing(file -> file.getFileName().toString()))
                        .forEach(files::add);
            }
        } else if (Files.isRegularFile(path)) {
            files.add(path);
        } else {
            throw new IllegalStateException("hotspot.evaluation.import-report not found: " + path);
        }
        String actor = properties.getEvaluation().getImportActor();
        for (Path file : files) {
            Map<String, Object> report = JSON.parseObject(
                    Files.readString(file, StandardCharsets.UTF_8),
                    new TypeReference<Map<String, Object>>() {
                    });
            if (report == null) {
                continue;
            }
            String label = file.getFileName().toString().replaceFirst("\\.json$", "");
            Map<String, Object> result = evaluationService.importReport(report, label,
                    actor == null || actor.isBlank() ? "config:import" : actor, null);
            log.info("Hotspot evaluation report imported file={}, runId={}, results={}",
                    file.getFileName(), result.get("runId"), result.get("results"));
        }
    }
}
