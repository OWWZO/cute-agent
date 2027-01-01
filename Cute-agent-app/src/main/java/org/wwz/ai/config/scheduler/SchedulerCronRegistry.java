package org.wwz.ai.config.scheduler;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.wwz.ai.config.hotspot.HotspotWorkerSchedule;
import org.wwz.ai.domain.agent.runtime.scheduler.SchedulerPort;

import java.util.ArrayList;
import java.util.List;

/**
 * 系统 cron 定义登记（spec 034 第 9 批）：启动时把现行 {@code @Scheduled} cron
 * 同步进 scheduler_jobs，变更由 SchedulerPort 写 scheduler_cron_mutations 审计。
 * 执行仍由 Spring 调度，本登记只做统一视图与变更留痕；注解改动后下次启动自动记 update。
 */
@Slf4j
@Component
public class SchedulerCronRegistry {

    private record CronDefinition(String jobName, String cronExpr, String timezone, String source) {
    }

    private final ObjectProvider<SchedulerPort> schedulerPortProvider;
    private final ObjectProvider<HotspotWorkerSchedule> hotspotScheduleProvider;
    private final Environment environment;

    public SchedulerCronRegistry(ObjectProvider<SchedulerPort> schedulerPortProvider,
                                 ObjectProvider<HotspotWorkerSchedule> hotspotScheduleProvider,
                                 Environment environment) {
        this.schedulerPortProvider = schedulerPortProvider;
        this.hotspotScheduleProvider = hotspotScheduleProvider;
        this.environment = environment;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void registerSystemCronJobs() {
        SchedulerPort port = schedulerPortProvider.getIfAvailable();
        if (port == null) {
            return;
        }
        for (CronDefinition definition : definitions()) {
            try {
                port.registerCronJob(null, definition.jobName(), definition.cronExpr(),
                        definition.timezone(),
                        "{\"source\":\"" + definition.source() + "\"}");
            } catch (RuntimeException e) {
                log.warn("scheduler cron register failed job={}: {}",
                        definition.jobName(), e.getMessage());
            }
        }
    }

    private List<CronDefinition> definitions() {
        List<CronDefinition> definitions = new ArrayList<>();
        definitions.add(new CronDefinition("memory-distill-nightly",
                "0 30 3 * * *", "Asia/Shanghai", "MemoryDistillScheduler.nightly"));
        definitions.add(new CronDefinition("derived-retention-cleanup",
                "0 45 3 * * *", "Asia/Shanghai", "DerivedRetentionCleanupJob.nightlyCleanup"));
        if (hotspotScheduleProvider.getIfAvailable() != null) {
            String zone = "Asia/Shanghai";
            String source = "HotspotWorkerSchedule";
            definitions.add(new CronDefinition("hotspot-enqueue-due-sources", "0 * * * * *", zone, source));
            definitions.add(new CronDefinition("hotspot-adapt-source-intervals", "0 25 4 * * *", zone, source));
            definitions.add(new CronDefinition("hotspot-refresh-heat-ranking", "0 */10 * * * *", zone, source));
            definitions.add(new CronDefinition("hotspot-compose-due-reports", "0 */30 * * * *", zone, source));
            definitions.add(new CronDefinition("hotspot-push-due-reports", "0 */5 * * * *", zone, source));
            definitions.add(new CronDefinition("hotspot-prerender-public-pages", "0 15 * * * *", zone, source));
            definitions.add(new CronDefinition("hotspot-sweep-ungrouped", "0 */5 * * * *", zone, source));
            definitions.add(new CronDefinition("hotspot-reconcile-related-stories", "0 12 * * * *", zone, source));
            definitions.add(new CronDefinition("hotspot-translate-pending", "0 */5 * * * *", zone, source));
            definitions.add(new CronDefinition("hotspot-push-discovery-indexnow", "0 50 * * * *", zone, source));
            definitions.add(new CronDefinition("hotspot-push-discovery-baidu", "0 55 * * * *", zone, source));
            definitions.add(new CronDefinition("hotspot-send-ops-digest", "0 0 9 * * *", zone, source));
            definitions.add(new CronDefinition("hotspot-forward-pending-feedback", "0 */10 * * * *", zone, source));
            definitions.add(new CronDefinition("hotspot-source-health-weekly", "0 0 9 * * MON", zone, source));
            definitions.add(new CronDefinition("hotspot-sync-x-account-renames", "0 55 4 * * MON", zone, source));
            definitions.add(new CronDefinition("hotspot-translate-english-copy", "0 2/5 * * * *", zone, source));
            definitions.add(new CronDefinition("hotspot-cleanup",
                    environment.getProperty("hotspot.cleanup.cron", "0 15 3 * * *"),
                    zone, "HotspotCleanupService"));
            definitions.add(new CronDefinition("hotspot-backup",
                    environment.getProperty("hotspot.backup.cron", "0 30 3 * * *"),
                    zone, "HotspotBackupJob"));
        }
        return definitions;
    }
}
