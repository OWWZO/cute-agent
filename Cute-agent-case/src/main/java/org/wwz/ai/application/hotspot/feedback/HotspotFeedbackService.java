package org.wwz.ai.application.hotspot.feedback;

import com.alibaba.fastjson.JSON;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.wwz.ai.domain.hotspot.feedback.port.HotspotFeedbackRepository;
import org.wwz.ai.domain.hotspot.feedback.port.HotspotFeedbackRepository.Ban;
import org.wwz.ai.domain.hotspot.feedback.port.HotspotFeedbackRepository.NewFeedback;
import org.wwz.ai.domain.hotspot.feedback.port.HotspotFeedbackRepository.Submission;
import org.wwz.ai.domain.hotspot.feedback.port.HotspotFeedbackRepository.SubmissionState;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 读者反馈提交：校验、匿名来源 HMAC、限流与封禁、截图落盘和幂等重试。
 */
@Service
public class HotspotFeedbackService {

    static final int MAX_SUBMISSIONS = 3;
    static final int MAX_ATTEMPTS = 20;
    static final long MAX_IMAGE_BYTES = 8L * 1024 * 1024;
    static final long MAX_IMAGE_PIXELS = 60_000_000L;
    private static final Duration HOUR = Duration.ofHours(1);
    private static final Set<String> KINDS = Set.of("bug", "suggestion", "question", "other");
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
    private static final Pattern UA_FAMILY = Pattern.compile(
            "(Chrome|Safari|Firefox|Edg|MicroMessenger|Mobile|Android|iPhone|iPad|Mac OS X|Windows)");
    private static final String DEFAULT_SECRET = "dev-feedback-secret";

    private final HotspotFeedbackRepository repository;
    private final HotspotProperties properties;
    private final HotspotFeedbackForwardService forwardService;

    public HotspotFeedbackService(HotspotFeedbackRepository repository, HotspotProperties properties,
                                  HotspotFeedbackForwardService forwardService) {
        this.repository = repository;
        this.properties = properties;
        this.forwardService = forwardService;
    }

    public record Input(String content, String email, String pageUrl, String kind,
                        byte[] screenshot, String ip, String userAgent) {
    }

    public record Rejection(int status, String code, String message, Integer retryAfterSeconds) {
    }

    public record SubmitResult(long id, Rejection rejection) {

        public static SubmitResult ok(long id) {
            return new SubmitResult(id, null);
        }

        public static SubmitResult rejected(int status, String code, String message,
                                            Integer retryAfterSeconds) {
            return new SubmitResult(0, new Rejection(status, code, message, retryAfterSeconds));
        }

        public boolean isRejected() {
            return rejection != null;
        }
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public SubmitResult submit(Input input) {
        String content = input.content() == null ? "" : input.content().trim();
        if (content.length() < 2) {
            return SubmitResult.rejected(400, "invalid_request", "请写下反馈内容。", null);
        }
        if (content.length() > 5000) {
            return SubmitResult.rejected(400, "invalid_request", "反馈内容最多 5000 字。", null);
        }
        String email = input.email() == null ? null : input.email().trim();
        if (email != null && email.isEmpty()) {
            email = null;
        }
        if (email != null && (email.length() > 200 || !EMAIL.matcher(email).matches())) {
            return SubmitResult.rejected(400, "invalid_request", "邮箱格式不正确。", null);
        }
        String kind = input.kind() == null || input.kind().isBlank()
                ? "other" : input.kind().trim().toLowerCase(Locale.ROOT);
        if (!KINDS.contains(kind)) {
            return SubmitResult.rejected(400, "invalid_request", "未知反馈类型。", null);
        }
        String pageUrl = pageAddress(input.pageUrl());
        String surfaceId = sitePath(pageUrl);

        String source = sourceHash(input.ip(), input.userAgent());
        String network = "network:" + hmac(input.ip() == null ? "" : input.ip());
        Set<String> keys = new LinkedHashSet<>();
        keys.add(source);
        if (email != null) {
            keys.add("email:" + hmac(email.toLowerCase(Locale.ROOT)));
        }
        List<String> keyList = new ArrayList<>(keys);
        Instant begin = Instant.now();
        Rejection early = activeBan(keyList, begin);
        if (early != null) {
            return new SubmitResult(0, early);
        }

        String mime = null;
        byte[] screenshot = input.screenshot();
        if (screenshot != null) {
            if (screenshot.length > MAX_IMAGE_BYTES) {
                return SubmitResult.rejected(400, "invalid_request", "截图最大 8MB。", null);
            }
            mime = sniffImageType(screenshot);
            if (mime == null) {
                return SubmitResult.rejected(400, "invalid_request",
                        "截图需要是 PNG、JPG、WebP 或 GIF。", null);
            }
            if (!decodes(screenshot)) {
                return SubmitResult.rejected(400, "invalid_request",
                        "截图无法识别，请换一张图片。", null);
            }
        }
        String screenshotHash = screenshot == null ? null : sha256Hex(screenshot);
        String fingerprint = sha256Hex(JSON.toJSONString(
                Arrays.asList(content, email, pageUrl, screenshotHash)).getBytes(StandardCharsets.UTF_8));

        Instant expiresAt = begin.plus(HOUR);
        repository.ensureState(network, expiresAt);
        SubmissionState networkState = repository.lockState(network)
                .orElseThrow(() -> new IllegalStateException("feedback network state missing"));
        repository.ensureState(source, expiresAt);
        SubmissionState state = repository.lockState(source)
                .orElseThrow(() -> new IllegalStateException("feedback source state missing"));

        Instant now = Instant.now();
        Rejection banned = activeBan(keyList, now);
        if (banned != null) {
            return new SubmitResult(0, banned);
        }
        repository.deleteExpiredBans(keyList, now);

        Instant windowStart = now.minus(HOUR);
        List<Instant> attempts = filterAttempts(state.attempts(), windowStart);
        List<Submission> submissions = filterSubmissions(state.submissions(), windowStart);
        Submission duplicate = submissions.stream()
                .filter(item -> fingerprint.equals(item.fingerprint()))
                .findFirst().orElse(null);
        if (attempts.size() >= MAX_ATTEMPTS
                || (duplicate == null && submissions.size() >= MAX_SUBMISSIONS)) {
            Instant until = now.plus(HOUR);
            String reason = duplicate != null ? "持续重复提交反馈" : "一小时内持续提交反馈";
            repository.insertAutoBan(source, reason, "feedback-auto", until);
            return SubmitResult.rejected(429, "rate_limited",
                    "反馈提交过于频繁，已暂停 1 小时。请稍后再试，草稿会保留。", 3600);
        }

        List<Instant> networkAttempts = filterAttempts(networkState.attempts(), windowStart);
        if (networkAttempts.size() >= MAX_ATTEMPTS) {
            long retryAfter = Math.max(1L, Duration.between(now,
                    networkAttempts.get(0).plus(HOUR)).getSeconds());
            return SubmitResult.rejected(429, "rate_limited",
                    "当前网络提交太频繁，请稍后再试，草稿已为你保留。", (int) retryAfter);
        }
        networkAttempts.add(now);
        repository.saveState(new SubmissionState(network, networkAttempts,
                networkState.submissions(), now.plus(HOUR)));

        attempts.add(now);
        if (duplicate != null) {
            repository.saveState(new SubmissionState(source, attempts, submissions, now.plus(HOUR)));
            return SubmitResult.ok(duplicate.id());
        }

        String screenshotKey = null;
        Path file = null;
        try {
            if (screenshot != null && mime != null) {
                String name = UUID.randomUUID() + "." + mime.substring("image/".length());
                Path dir = feedbackDir();
                Files.createDirectories(dir);
                file = dir.resolve(name);
                Files.write(file, screenshot);
                screenshotKey = name;
            }
            long id = repository.insert(new NewFeedback(content, email, pageUrl, surfaceId,
                    kind, screenshotKey, source, "new"));
            submissions.add(new Submission(id, now, fingerprint));
            repository.saveState(new SubmissionState(source, attempts, submissions, now.plus(HOUR)));
            forwardAfterCommit(id);
            return SubmitResult.ok(id);
        } catch (IOException e) {
            throw new IllegalStateException("failed to store feedback screenshot", e);
        } catch (RuntimeException e) {
            if (file != null) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException ignored) {
                    // 清理失败不覆盖原始异常
                }
            }
            throw e;
        }
    }

    private void forwardAfterCommit(long id) {
        if (forwardService == null) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        forwardService.forward(id);
                    } catch (RuntimeException ignored) {
                        // 转发失败由定时任务重试，不影响提交结果
                    }
                }
            });
        } else {
            try {
                forwardService.forward(id);
            } catch (RuntimeException ignored) {
                // 转发失败由定时任务重试，不影响提交结果
            }
        }
    }

    private Rejection activeBan(List<String> keys, Instant now) {
        Ban ban = repository.activeBan(keys, now).orElse(null);
        if (ban == null) {
            return null;
        }
        if (ban.expiresAt() == null) {
            return new Rejection(403, "forbidden", "暂时无法提交反馈。", null);
        }
        long seconds = Math.max(1L, Duration.between(now, ban.expiresAt()).getSeconds());
        return new Rejection(429, "rate_limited",
                "提交太频繁，已暂停接收，请稍后再试，草稿已为你保留。", (int) seconds);
    }

    private Path feedbackDir() {
        return Path.of(properties.getMedia().getCacheDir(), "feedback");
    }

    private String secret() {
        String configured = properties.getFeedbackHashSecret();
        return configured == null || configured.isBlank() ? DEFAULT_SECRET : configured;
    }

    private String sourceHash(String ip, String userAgent) {
        String family = uaFamily(userAgent);
        return hmac((ip == null ? "" : ip) + "|" + family).substring(0, 24);
    }

    private static String uaFamily(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) {
            return "";
        }
        Matcher matcher = UA_FAMILY.matcher(userAgent);
        List<String> tokens = new ArrayList<>();
        while (matcher.find() && tokens.size() < 4) {
            tokens.add(matcher.group(1));
        }
        return String.join("/", tokens);
    }

    private String hmac(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("feedback HMAC unavailable", e);
        }
    }

    static String sniffImageType(byte[] data) {
        if (data.length >= 8 && data[0] == (byte) 0x89 && data[1] == 0x50 && data[2] == 0x4e
                && data[3] == 0x47 && data[4] == 0x0d && data[5] == 0x0a
                && data[6] == 0x1a && data[7] == 0x0a) {
            return "image/png";
        }
        if (data.length >= 3 && data[0] == (byte) 0xff && data[1] == (byte) 0xd8
                && data[2] == (byte) 0xff) {
            return "image/jpeg";
        }
        if (data.length >= 12 && data[0] == 'R' && data[1] == 'I' && data[2] == 'F'
                && data[3] == 'F' && data[8] == 'W' && data[9] == 'E' && data[10] == 'B'
                && data[11] == 'P') {
            return "image/webp";
        }
        if (data.length >= 6 && data[0] == 'G' && data[1] == 'I' && data[2] == 'F'
                && data[3] == '8' && (data[4] == '7' || data[4] == '9') && data[5] == 'a') {
            return "image/gif";
        }
        return null;
    }

    static boolean decodes(byte[] data) {
        try (ImageInputStream stream = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            if (stream == null) {
                return false;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) {
                return false;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > MAX_IMAGE_PIXELS) {
                    return false;
                }
                BufferedImage image = reader.read(0);
                return image != null;
            } finally {
                reader.dispose();
            }
        } catch (Exception e) {
            return false;
        }
    }

    static String pageAddress(String raw) {
        if (raw == null) {
            return null;
        }
        String page = raw.trim();
        if (page.length() > 500) {
            page = page.substring(0, 500);
        }
        if (page.isEmpty()) {
            return null;
        }
        if (page.startsWith("/")) {
            return page.startsWith("//") || page.startsWith("/\\") ? null : page;
        }
        try {
            URI uri = URI.create(page);
            String scheme = uri.getScheme();
            return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme) ? page : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    String sitePath(String pageUrl) {
        if (pageUrl == null || pageUrl.isBlank()) {
            return null;
        }
        if (pageUrl.startsWith("/") && (pageUrl.startsWith("//") || pageUrl.startsWith("/\\"))) {
            return null;
        }
        try {
            URI site = URI.create(properties.getSiteUrl());
            String raw = pageUrl;
            int hash = raw.indexOf('#');
            if (hash >= 0) {
                raw = raw.substring(0, hash);
            }
            URI page;
            if (raw.startsWith("/")) {
                int query = raw.indexOf('?');
                String path = query >= 0 ? raw.substring(0, query) : raw;
                page = URI.create(path);
            } else {
                page = URI.create(raw);
                String scheme = page.getScheme();
                if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                    return null;
                }
                String host = host(page.getHost());
                if (!host.equals(host(site.getHost()))) {
                    return null;
                }
                if (port(page) != port(site)) {
                    return null;
                }
            }
            String path = page.getPath() == null ? "" : page.getPath().toLowerCase(Locale.ROOT);
            if (path.startsWith("/preview") && (path.length() == 8 || path.charAt(8) == '/')) {
                path = path.substring(8);
            }
            while (path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            return path.isEmpty() ? "/" : path;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String host(String value) {
        if (value == null) {
            return "";
        }
        String lower = value.toLowerCase(Locale.ROOT);
        return lower.startsWith("www.") ? lower.substring(4) : lower;
    }

    private static int port(URI uri) {
        if (uri.getPort() > 0) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static List<Instant> filterAttempts(List<Instant> attempts, Instant windowStart) {
        List<Instant> result = new ArrayList<>();
        if (attempts != null) {
            for (Instant attempt : attempts) {
                if (attempt != null && attempt.isAfter(windowStart)) {
                    result.add(attempt);
                }
            }
        }
        return result;
    }

    private static List<Submission> filterSubmissions(List<Submission> submissions,
                                                      Instant windowStart) {
        List<Submission> result = new ArrayList<>();
        if (submissions != null) {
            for (Submission submission : submissions) {
                if (submission != null && submission.at() != null
                        && submission.at().isAfter(windowStart)) {
                    result.add(submission);
                }
            }
        }
        return result;
    }

    private static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
