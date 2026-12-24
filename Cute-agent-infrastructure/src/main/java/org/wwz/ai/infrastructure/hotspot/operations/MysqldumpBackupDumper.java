package org.wwz.ai.infrastructure.hotspot.operations;

import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.operations.port.HotspotBackupDumper;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 通过 mysqldump 生成逻辑备份；密码只放进子进程环境变量，不出现在命令行。
 */
@Component
public class MysqldumpBackupDumper implements HotspotBackupDumper {

    private static final long TIMEOUT_MINUTES = 30;
    private final HotspotProperties properties;

    public MysqldumpBackupDumper(HotspotProperties properties) {
        this.properties = properties;
    }

    @Override
    public void dump(Path target, String jdbcUrl, String username, String password)
            throws Exception {
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        String connection = jdbcUrl == null ? "" : jdbcUrl.trim();
        if (connection.startsWith("jdbc:")) {
            connection = connection.substring(5);
        }
        URI uri = URI.create(connection);
        String host = uri.getHost() == null ? "127.0.0.1" : uri.getHost();
        int port = uri.getPort() > 0 ? uri.getPort() : 3306;
        String database = uri.getPath() == null ? "" : uri.getPath().replaceFirst("^/", "");
        if (database.isBlank()) {
            throw new IllegalArgumentException("backup requires a database name in jdbc url");
        }
        List<String> command = new ArrayList<>();
        command.add(properties.getBackup().getMysqldumpCommand());
        command.add("--host=" + host);
        command.add("--port=" + port);
        if (username != null && !username.isBlank()) {
            command.add("--user=" + username);
        }
        command.add("--single-transaction");
        command.add("--quick");
        command.add("--no-tablespaces");
        command.add("--default-character-set=utf8mb4");
        command.add("--result-file=" + target.toAbsolutePath());
        command.add(database);

        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(true);
        if (password != null && !password.isEmpty()) {
            builder.environment().put("MYSQL_PWD", password);
        }
        Process process = builder.start();
        String output;
        try (InputStream stream = process.getInputStream()) {
            output = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        if (!process.waitFor(TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
            process.destroyForcibly();
            throw new IllegalStateException("mysqldump timed out");
        }
        if (process.exitValue() != 0) {
            throw new IllegalStateException("mysqldump failed (" + process.exitValue() + "): "
                    + truncate(output));
        }
        if (!Files.isRegularFile(target) || Files.size(target) == 0) {
            throw new IllegalStateException("mysqldump produced an empty backup");
        }
    }

    private static String truncate(String text) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        return trimmed.length() <= 500 ? trimmed : trimmed.substring(0, 500);
    }
}
