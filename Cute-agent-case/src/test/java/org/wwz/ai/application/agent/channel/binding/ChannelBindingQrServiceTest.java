package org.wwz.ai.application.agent.channel.binding;

import org.junit.Test;
import org.wwz.ai.domain.agent.channel.port.ChannelActivationListener;
import org.wwz.ai.domain.agent.channel.port.ChannelQrGateway;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * 扫码状态机。
 * <p>重点是「COMPLETED 之后必须触发起连接」——漏掉这一步 binding 会永远停在 PENDING，
 * bot 永远不上线，而轮询本身看起来完全正常。</p>
 */
public class ChannelBindingQrServiceTest {

    /** 可编排的假网关：按脚本依次返回结果。 */
    private static final class FakeGateway implements ChannelQrGateway {
        private final AtomicInteger created = new AtomicInteger();
        private final List<ChannelQrGateway.PollOutcome> script = new ArrayList<>();
        private int cursor;

        @Override
        public String createTask(String ownerUserId) {
            return "task-" + created.incrementAndGet();
        }

        @Override
        public ChannelQrGateway.PollOutcome poll(String ownerUserId, String taskId) {
            if (cursor >= script.size()) {
                return ChannelQrGateway.PollOutcome.pending();
            }
            return script.get(cursor++);
        }

        @Override
        public String buildQrUrl(String taskId) {
            return "https://example.test/qr?task_id=" + taskId;
        }
    }

    private static final class RecordingListener
            implements ChannelActivationListener {
        // 调度线程写、测试线程读，必须线程安全。
        private final List<Long> activated = new CopyOnWriteArrayList<>();

        @Override
        public void onActivated(Long bindingId, String ownerUserId) {
            activated.add(bindingId);
        }
    }

    @Test
    public void completedTriggersConnectionStart() throws Exception {
        FakeGateway gateway = new FakeGateway();
        gateway.script.add(ChannelQrGateway.PollOutcome.pending());
        gateway.script.add(ChannelQrGateway.PollOutcome.completed(42L));
        RecordingListener listener = new RecordingListener();
        ChannelBindingQrService service = new ChannelBindingQrService(gateway, listener);
        try {
            ChannelBindingQrService.QrView view = service.createQr("owner-1");
            assertEquals("task-1", view.taskId());

            // 轮询由 2 秒调度驱动，最多等 6 秒。
            // 服务先落 COMPLETED 再起连接激活，等待条件必须同时覆盖激活回调，
            // 否则测试线程可能在激活前观察到终态（竞态 flaky）。
            long deadline = System.currentTimeMillis() + 6_000;
            while ((service.poll(view.taskId()).bindingId() == null
                    || listener.activated.isEmpty())
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(100);
            }

            ChannelBindingQrService.QrStatus status = service.poll(view.taskId());
            assertEquals("COMPLETED", status.status());
            assertEquals(Long.valueOf(42L), status.bindingId());
            assertEquals(List.of(42L), listener.activated);
        } finally {
            service.shutdown();
        }
    }

    @Test
    public void activationFailureStillReachesCompletedTerminalState() throws Exception {
        FakeGateway gateway = new FakeGateway();
        gateway.script.add(ChannelQrGateway.PollOutcome.completed(77L));
        AtomicInteger attempts = new AtomicInteger();
        ChannelActivationListener flaky = (bindingId, ownerUserId) -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("ws connect refused");
        };
        ChannelBindingQrService service = new ChannelBindingQrService(gateway, flaky);
        try {
            ChannelBindingQrService.QrView view = service.createQr("owner-flaky");

            // 终态先落、激活失败提示后写，等待条件须覆盖 error 出现。
            long deadline = System.currentTimeMillis() + 6_000;
            while (("PENDING".equals(service.poll(view.taskId()).status())
                    || service.poll(view.taskId()).error() == null)
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(100);
            }

            ChannelBindingQrService.QrStatus status = service.poll(view.taskId());
            // 扫码成功的事实不能被连接失败掩盖。
            assertEquals("COMPLETED", status.status());
            assertEquals(Long.valueOf(77L), status.bindingId());
            assertTrue("必须给出可执行的连接重试提示", status.error().contains("已绑定"));
        } finally {
            service.shutdown();
        }
    }

    @Test
    public void activationRetriesUntilItSucceeds() throws Exception {
        FakeGateway gateway = new FakeGateway();
        gateway.script.add(ChannelQrGateway.PollOutcome.completed(88L));
        AtomicInteger attempts = new AtomicInteger();
        ChannelActivationListener flaky = (bindingId, ownerUserId) -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("transient");
            }
        };
        ChannelBindingQrService service = new ChannelBindingQrService(gateway, flaky);
        try {
            ChannelBindingQrService.QrView view = service.createQr("owner-retry");

            long deadline = System.currentTimeMillis() + 8_000;
            while ("PENDING".equals(service.poll(view.taskId()).status())
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(100);
            }
            // 首轮激活失败后错误提示会短暂出现，等重试成功再断言。
            // error 初始即为 null，必须同时等重试真的发生过。
            while ((attempts.get() < 2 || service.poll(view.taskId()).error() != null)
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(100);
            }

            assertEquals("COMPLETED", service.poll(view.taskId()).status());
            assertTrue("重试应至少发生两次", attempts.get() >= 2);
            assertEquals(null, service.poll(view.taskId()).error());
        } finally {
            service.shutdown();
        }
    }

    @Test
    public void expiredDoesNotStartConnection() throws Exception {
        FakeGateway gateway = new FakeGateway();
        gateway.script.add(ChannelQrGateway.PollOutcome.expired("二维码已过期"));
        RecordingListener listener = new RecordingListener();
        ChannelBindingQrService service = new ChannelBindingQrService(gateway, listener);
        try {
            ChannelBindingQrService.QrView view = service.createQr("owner-2");

            long deadline = System.currentTimeMillis() + 6_000;
            while ("PENDING".equals(service.poll(view.taskId()).status())
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(100);
            }

            assertEquals("EXPIRED", service.poll(view.taskId()).status());
            assertTrue(listener.activated.isEmpty());
        } finally {
            service.shutdown();
        }
    }

    @Test
    public void createQrIsIdempotentForSameOwner() {
        FakeGateway gateway = new FakeGateway();
        ChannelBindingQrService service = new ChannelBindingQrService(gateway, new RecordingListener());
        try {
            String first = service.createQr("owner-3").taskId();
            String second = service.createQr("owner-3").taskId();
            assertEquals(first, second);
            // 不同用户各自独立。
            assertEquals("task-2", service.createQr("owner-4").taskId());
        } finally {
            service.shutdown();
        }
    }

    @Test
    public void unknownTaskIsRejected() {
        ChannelBindingQrService service = new ChannelBindingQrService(
                new FakeGateway(), new RecordingListener());
        try {
            service.poll("nonexistent");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("任务已失效"));
        } finally {
            service.shutdown();
        }
    }
}
