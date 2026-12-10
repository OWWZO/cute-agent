package org.wwz.ai.infrastructure.codemode;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.adapter.port.cli.CliExecutionPort;
import org.wwz.ai.domain.agent.adapter.port.cli.CliInvocation;
import org.wwz.ai.domain.agent.adapter.port.cli.CliResult;
import org.wwz.ai.infrastructure.adapter.port.CliArtifactCandidateParser;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 一次 Code Mode 执行内复用的 bsk serve 进程。
 * <p>
 * 进程在第一条命令时启动，之后每条命令只写一行 JSON、读一行结果。命令仍是
 * CLI 白名单命令，不执行任意脚本；作用域由调用方 {@link #close()} 控制。
 * 会话失效时返回 {@link CliExecutionPort#SESSION_DEAD_EXIT}，由上层回退到单命令执行。
 * </p>
 */
public final class BskServeSession implements CliExecutionPort, AutoCloseable {

    private static final long DEFAULT_TIMEOUT_MS = 60_000L;

    private final String serveScript;
    private final int skipArgs;
    private final AtomicLong sequence = new AtomicLong();
    private final Map<Long, CompletableFuture<JSONObject>> pending = new ConcurrentHashMap<>();

    private Process process;
    private BufferedWriter stdin;
    private volatile boolean dead;
    private volatile String deathReason;

    public BskServeSession(String serveScript, int skipArgs) {
        this.serveScript = serveScript;
        this.skipArgs = Math.max(skipArgs, 0);
    }

    @Override
    public CliResult exec(CliInvocation invocation) {
        if (invocation == null || StringUtils.isBlank(invocation.getTool())) {
            return failure("", "missing tool", 1);
        }
        if (dead) {
            return failure(invocation.getTool(), deathReason, CliExecutionPort.SESSION_DEAD_EXIT);
        }
        try {
            ensureStarted(invocation);
        } catch (IOException e) {
            dead = true;
            deathReason = "bsk serve 启动失败: " + e.getMessage();
            return failure(invocation.getTool(), deathReason, CliExecutionPort.SESSION_DEAD_EXIT);
        }

        List<String> args = invocation.getArgs() == null ? List.of() : invocation.getArgs();
        List<String> payload = args.size() > skipArgs ? args.subList(skipArgs, args.size()) : List.of();
        long id = sequence.incrementAndGet();
        CompletableFuture<JSONObject> future = new CompletableFuture<>();
        pending.put(id, future);
        long started = System.currentTimeMillis();
        try {
            JSONObject request = new JSONObject();
            request.put("id", id);
            request.put("argv", payload);
            synchronized (this) {
                stdin.write(request.toJSONString());
                stdin.newLine();
                stdin.flush();
            }
            long timeout = invocation.getTimeoutMs() > 0 ? invocation.getTimeoutMs() : DEFAULT_TIMEOUT_MS;
            JSONObject response = future.get(timeout, TimeUnit.MILLISECONDS);
            String stdout = response.getString("stdout");
            String stderr = response.getString("stderr");
            int code = response.getIntValue("code");
            return CliResult.builder()
                    .ok(code == 0)
                    .tool(invocation.getTool())
                    .exitCode(code)
                    .stdout(stdout)
                    .stderr(stderr)
                    .durationMs(System.currentTimeMillis() - started)
                    .timedOut(false)
                    .truncated(false)
                    .artifacts(CliArtifactCandidateParser.parse(stdout))
                    .build();
        } catch (TimeoutException e) {
            pending.remove(id);
            dead = true;
            deathReason = "bsk serve 命令超时";
            kill();
            return CliResult.builder()
                    .ok(false)
                    .tool(invocation.getTool())
                    .exitCode(-1)
                    .stdout("")
                    .stderr(deathReason)
                    .durationMs(System.currentTimeMillis() - started)
                    .timedOut(true)
                    .truncated(false)
                    .artifacts(List.of())
                    .build();
        } catch (Exception e) {
            pending.remove(id);
            dead = true;
            deathReason = "bsk serve 通信失败: " + e.getMessage();
            kill();
            return failure(invocation.getTool(), deathReason, CliExecutionPort.SESSION_DEAD_EXIT);
        }
    }

    @Override
    public boolean isResolvable(String tool) {
        return !dead;
    }

    /** 会话是否已不可用；失效后调用方应停止复用。 */
    public boolean isDead() {
        return dead;
    }

    /** 关闭 stdin 并等待进程退出；超时强杀。幂等。 */
    @Override
    public void close() {
        dead = true;
        BufferedWriter writer;
        Process running;
        synchronized (this) {
            writer = stdin;
            running = process;
            stdin = null;
            process = null;
        }
        if (writer != null) {
            try {
                writer.close();
            } catch (IOException ignored) {
                // 进程已退出时关闭管道会失败，不影响清理。
            }
        }
        if (running != null) {
            try {
                if (!running.waitFor(3, TimeUnit.SECONDS)) {
                    running.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                running.destroyForcibly();
            }
        }
    }

    private void ensureStarted(CliInvocation invocation) throws IOException {
        if (process != null && process.isAlive()) {
            return;
        }
        synchronized (this) {
            if (process != null && process.isAlive()) {
                return;
            }
            List<String> command = new ArrayList<>();
            command.add(invocation.getTool());
            command.add(serveScript);
            ProcessBuilder builder = new ProcessBuilder(command);
            if (StringUtils.isNotBlank(invocation.getCwd())) {
                File cwd = new File(invocation.getCwd());
                if (cwd.isDirectory()) {
                    builder.directory(cwd);
                }
            }
            if (invocation.getEnv() != null) {
                builder.environment().putAll(invocation.getEnv());
            }
            process = builder.start();
            stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            startReader(process);
        }
    }

    private void startReader(Process running) {
        Thread reader = new Thread(() -> {
            try (BufferedReader input = new BufferedReader(
                    new InputStreamReader(running.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = input.readLine()) != null) {
                    if (StringUtils.isBlank(line)) {
                        continue;
                    }
                    JSONObject message;
                    try {
                        message = JSON.parseObject(line);
                    } catch (Exception ignored) {
                        continue;
                    }
                    Long id = message.getLong("id");
                    if (id == null) {
                        continue;
                    }
                    CompletableFuture<JSONObject> future = pending.remove(id);
                    if (future != null) {
                        future.complete(message);
                    }
                }
            } catch (IOException ignored) {
                // 进程退出时读取线程结束，下面统一标记失效。
            } finally {
                dead = true;
                if (deathReason == null) {
                    deathReason = "bsk serve 进程已退出";
                }
                pending.forEach((id, future) ->
                        future.completeExceptionally(new IOException(deathReason)));
                pending.clear();
            }
        }, "bsk-serve-reader");
        reader.setDaemon(true);
        reader.start();
    }

    private void kill() {
        BufferedWriter writer;
        Process running;
        synchronized (this) {
            writer = stdin;
            running = process;
            stdin = null;
            process = null;
        }
        if (writer != null) {
            try {
                writer.close();
            } catch (IOException ignored) {
                // 忽略：进程可能已经不在。
            }
        }
        if (running != null && running.isAlive()) {
            running.destroyForcibly();
        }
    }

    private static CliResult failure(String tool, String message, int exitCode) {
        return CliResult.builder()
                .ok(false)
                .tool(tool)
                .exitCode(exitCode)
                .stdout("")
                .stderr(StringUtils.defaultString(message))
                .durationMs(0L)
                .timedOut(false)
                .truncated(false)
                .artifacts(List.of())
                .build();
    }
}
