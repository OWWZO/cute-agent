package org.wwz.ai.types.hotspot.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 热点业务域配置。默认值对应 quickstart.md 的本地开发口径。
 */
@Data
@ConfigurationProperties(prefix = "hotspot")
public class HotspotProperties {

    private String siteUrl = "http://127.0.0.1:3000";
    private String siteName = "AI热点";
    private String subject = "AI";
    private String ingestToken = "";
    private String feedbackHashSecret = "";
    private int ingestRateLimitPerMinute = 10;
    private Datasource datasource = new Datasource();
    private Worker worker = new Worker();
    private Cache cache = new Cache();
    private Media media = new Media();
    private Budget budget = new Budget();
    private Fetch fetch = new Fetch();
    private Prerender prerender = new Prerender();
    private Startup startup = new Startup();
    private Seed seed = new Seed();
    private Notify notify = new Notify();
    private Backup backup = new Backup();
    private DiscoveryPush discoveryPush = new DiscoveryPush();
    private Embedding embedding = new Embedding();
    private Evaluation evaluation = new Evaluation();
    private boolean reviewAnalysis = false;
    private boolean xPostIsFullText = true;
    private List<String> mcpAllowedHosts = new ArrayList<>(List.of("localhost", "127.0.0.1"));

    @Data
    public static class Datasource {
        private String url;
        private String username;
        private String password;
        private String driverClassName = "com.mysql.cj.jdbc.Driver";
        private int maximumPoolSize = 16;
        private int minimumIdle = 4;
    }

    @Data
    public static class Worker {
        private long pollIntervalMs = 1000;
        private int leaseSeconds = 120;
        private int batchSize = 10;
        private int threads = 8;
        private int gracefulShutdownSeconds = 30;
    }

    @Data
    public static class Cache {
        private long ttlSeconds = 30;
        private long staleSeconds = 300;
        private long versionPollIntervalMs = 1000;
        private long maxEntries = 20000;
        private boolean l0Enabled = false;
        private String l0Dir = "./runtime/hotspot/l0";
    }

    @Data
    public static class Media {
        private String cacheDir = "./runtime/hotspot/media";
        private int ttlDays = 7;
        private long maxTotalBytes = 4L * 1024 * 1024 * 1024;
        private int upstreamBudgetPerDay = 1000;
        private String signSecret = "";
    }

    @Data
    public static class Budget {
        private int perMinute = 60;
        private int perHour = 600;
        private int perDay = 5000;
    }

    @Data
    public static class Fetch {
        private List<String> privateHosts = new ArrayList<>();
        private String proxyUrl = "";
        private int connectTimeoutSeconds = 10;
        private int readTimeoutSeconds = 25;
        private long maxBytes = 16L * 1024 * 1024;
    }

    @Data
    public static class Prerender {
        private boolean enabled = false;
        private String outputDir = "./runtime/hotspot/prerender";
        private int timeoutSeconds = 30;
        private int maxDynamicPerKind = 100;
    }

    @Data
    public static class Startup {
        private boolean validate = false;
    }

    @Data
    public static class Seed {
        private boolean enabled = false;
    }

    @Data
    public static class Notify {
        private boolean feishuEnabled = false;
        private boolean dingtalkEnabled = false;
        private String dingtalkSecret = "";
    }

    @Data
    public static class Backup {
        private boolean enabled = false;
        private String dir = "./runtime/hotspot/backups";
        private int retentionDays = 14;
        private String mysqldumpCommand = "mysqldump";
    }

    @Data
    public static class DiscoveryPush {
        private boolean indexNowEnabled = false;
        private String indexNowKey = "";
        private boolean baiduPushEnabled = false;
        private String baiduPushToken = "";
        private String indexNowEndpoint = "https://api.indexnow.org/indexnow";
        private String baiduEndpoint = "http://data.zz.baidu.com/urls";
    }

    @Data
    public static class Embedding {
        private String model = "text-embedding-v4";
        private int dimensions = 256;
    }

    @Data
    public static class Evaluation {
        private String importReport = "";
        private String importActor = "config:import";
    }
}
