package org.wwz.ai.trigger.http.browser.bsk;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 锁定 CLI 侧网关的路由与转发（021）。
 *
 * <p>CLI 发 {@code tool.*} → 网关投给目标扩展 → 扩展的应答原样送回 CLI。
 * 目标解析顺序：{@code browser_id}（实例级）→ {@code user_id}（用户级）。</p>
 */
public class BskCliRelayTest {

    private final RecordingSink extensionSink = new RecordingSink();
    private final BskFrameRelay frameRelay = new BskFrameRelay(
            new BskSessionQueue(), new BskHandshakeResponder(), 0);
    private final BskCliRelay cliRelay = new BskCliRelay(frameRelay, 2);

    private static JSONObject handshakeFrame(String id, String instanceId) {
        JSONObject browser = new JSONObject();
        browser.put("name", "chrome");
        browser.put("version", "131.0");
        JSONObject params = new JSONObject();
        params.put("client", "browser-skill-extension");
        params.put("version", "0.3.1");
        params.put("protocol_version", "1.3");
        params.put("instance_id", instanceId);
        params.put("browser", browser);
        params.put("label", "Test Chrome");
        JSONObject frame = new JSONObject();
        frame.put("id", id);
        frame.put("method", "system.handshake");
        frame.put("params", params);
        return frame;
    }

    private static String toolRequest(String id, String sessionId) {
        JSONObject params = new JSONObject();
        params.put("session_id", sessionId);
        params.put("url", "https://example.test");
        JSONObject frame = new JSONObject();
        frame.put("id", id);
        frame.put("method", "tool.navigate");
        frame.put("params", params);
        return frame.toJSONString();
    }

    private BskCliConnection registerCli(String connectionId, String userId, String browserId) {
        BskCliConnection cli = new BskCliConnection(connectionId, userId, browserId, new RecordingSink());
        cliRelay.register(cli);
        return cli;
    }

    @Test
    public void requestIsForwardedToTheUsersExtensionAndAnswerIsReturned() throws Exception {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        Assert.assertTrue(frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1")));
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        // 模拟扩展：收到请求帧就回一个应答帧。
        Thread responder = new Thread(() -> {
            String request = awaitRequestFrame(extensionSink, 5000);
            if (request == null) {
                return;
            }
            JSONObject response = new JSONObject();
            response.put("id", JSONObject.parseObject(request).getString("id"));
            JSONObject result = new JSONObject();
            result.put("url", "https://example.test");
            response.put("result", result);
            frameRelay.routeResponse(response.getString("id"), response);
        });
        responder.start();

        JSONObject answer = cliRelay.forward(cli, toolRequest("rpc-1", "s1"));

        Assert.assertEquals("rpc-1", answer.getString("id"));
        Assert.assertEquals("https://example.test", answer.getJSONObject("result").getString("url"));
        // 转发的是原文：扩展侧收到的帧里带着 CLI 发的 session_id。
        JSONObject forwarded = JSONObject.parseObject(
                extensionSink.frames.get(extensionSink.frames.size() - 1));
        Assert.assertEquals("tool.navigate", forwarded.getString("method"));
        Assert.assertEquals("s1", forwarded.getJSONObject("params").getString("session_id"));
        responder.join(5000);
    }

    /** 等扩展侧收到带 method 的请求帧（握手应答帧不算）。 */
    private static String awaitRequestFrame(RecordingSink sink, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            synchronized (sink.frames) {
                for (String frame : sink.frames) {
                    if (frame.contains("\"method\"")) {
                        return frame;
                    }
                }
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }

    @Test
    public void requestIsRoutedByBrowserInstanceId() {
        RecordingSink first = new RecordingSink();
        frameRelay.registerSession("ext-1", null, "user-1", first);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        frameRelay.registerSession("ext-2", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-2", handshakeFrame("hs-2", "inst-2"));

        BskCliConnection cli = registerCli("cli-1", "user-1", "inst-2");
        Assert.assertEquals("ext-2", frameRelay.connectionIdForInstance("inst-2"));

        // 没有扩展在线响应，这里只验证路由：转发目标是 inst-2 那条连接。
        cliRelay.forward(cli, toolRequest("rpc-1", "s1"));
        Assert.assertNotNull(awaitRequestFrame(extensionSink, 2000));
        // inst-1 那条连接只收到过握手应答，没收到转发过去的请求帧。
        Assert.assertNull(awaitRequestFrame(first, 200));
    }

    @Test
    public void sameRpcIdFromDifferentCliConnectionsDoesNotCollide() throws Exception {
        RecordingSink secondSink = new RecordingSink();
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.registerSession("ext-2", null, "user-2", secondSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        frameRelay.handleHandshake("ext-2", handshakeFrame("hs-2", "inst-2"));
        BskCliConnection firstCli = registerCli("cli-1", "user-1", null);
        BskCliConnection secondCli = registerCli("cli-2", "user-2", null);

        AtomicReference<JSONObject> firstAnswer = new AtomicReference<>();
        AtomicReference<JSONObject> secondAnswer = new AtomicReference<>();
        Thread firstForwarder = new Thread(() ->
                firstAnswer.set(cliRelay.forward(firstCli, toolRequest("rpc-shared", "s1"))));
        Thread secondForwarder = new Thread(() ->
                secondAnswer.set(cliRelay.forward(secondCli, toolRequest("rpc-shared", "s2"))));
        firstForwarder.start();
        secondForwarder.start();
        Assert.assertNotNull(awaitMethodFrame(extensionSink, "tool.navigate", 5000));
        Assert.assertNotNull(awaitMethodFrame(secondSink, "tool.navigate", 5000));

        JSONObject firstResponse = new JSONObject();
        firstResponse.put("id", "rpc-shared");
        firstResponse.put("result", "first");
        JSONObject secondResponse = new JSONObject();
        secondResponse.put("id", "rpc-shared");
        secondResponse.put("result", "second");
        Assert.assertTrue(frameRelay.routeResponse("ext-1", "rpc-shared", firstResponse));
        Assert.assertTrue(frameRelay.routeResponse("ext-2", "rpc-shared", secondResponse));
        firstForwarder.join(5000);
        secondForwarder.join(5000);

        Assert.assertEquals("first", firstAnswer.get().getString("result"));
        Assert.assertEquals("second", secondAnswer.get().getString("result"));
    }

    @Test
    public void requestWithoutOnlineExtensionReturnsExtensionDisconnected() {
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        JSONObject answer = cliRelay.forward(cli, toolRequest("rpc-1", "s1"));

        Assert.assertEquals("rpc-1", answer.getString("id"));
        JSONObject error = answer.getJSONObject("error");
        Assert.assertNotNull(error);
        Assert.assertEquals("protocol_error", error.getString("code"));
        Assert.assertEquals("extension_disconnected",
                error.getJSONObject("data").getString("reason"));
    }

    @Test
    public void sessionKeyComesFromSessionIdAndFallsBackToConnection() {
        BskCliConnection cli = registerCli("cli-1", "user-1", null);
        Assert.assertEquals("s1", cliRelay.sessionKeyOf(cli, toolRequest("rpc-1", "s1")));

        JSONObject noSession = new JSONObject();
        noSession.put("id", "rpc-2");
        noSession.put("method", "tool.session_ensure");
        Assert.assertEquals("cli:cli-1", cliRelay.sessionKeyOf(cli, noSession.toJSONString()));
    }

    @Test
    public void cliDisconnectEndsItsInflightRequests() throws Exception {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        Thread forwarder = new Thread(() -> {
            cliRelay.forward(cli, toolRequest("rpc-1", "s1"));
        });
        forwarder.start();
        // 等转发真正发出（扩展侧收到请求帧）再断 CLI。
        Assert.assertNotNull(awaitRequestFrame(extensionSink, 5000));

        cliRelay.unregister("cli-1");
        forwarder.join(5000);

        // 在飞请求被结束，而不是挂到超时。
        Assert.assertFalse(frameRelay.isPending("rpc-1"));
    }

    @Test
    public void cliDisconnectRejectsLaterQueuedForward() {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        cliRelay.unregister("cli-1");
        JSONObject answer = cliRelay.forward(cli, toolRequest("rpc-after-close", "s1"));

        Assert.assertEquals("rpc-after-close", answer.getString("id"));
        JSONObject error = answer.getJSONObject("error");
        Assert.assertNotNull(error);
        Assert.assertEquals("protocol_error", error.getString("code"));
        Assert.assertEquals(BskCliRelay.REASON_CLI_DISCONNECTED,
                error.getJSONObject("data").getString("reason"));
        // 断开后的残留队列任务不能落到扩展上。
        Assert.assertNull(awaitRequestFrame(extensionSink, 200));
    }

    @Test
    public void browserListIsAnsweredByTheGatewayNotForwardedToTheExtension() {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        JSONObject request = new JSONObject();
        request.put("id", "rpc-list-1");
        request.put("method", "browser.list");
        JSONObject answer = cliRelay.forward(cli, request.toJSONString());

        // browser.list 是 daemon 层方法：扩展不实现，转过去只会得到 unknown_method。
        Assert.assertEquals("rpc-list-1", answer.getString("id"));
        Assert.assertNull(answer.get("error"));
        JSONObject browsers = answer.getJSONObject("result").getJSONArray("browsers").getJSONObject(0);
        Assert.assertEquals("inst-1", browsers.getString("instance_id"));
        Assert.assertEquals("chrome", browsers.getString("browser_name"));
        Assert.assertEquals("131.0", browsers.getString("browser_version"));
        Assert.assertEquals("0.3.1", browsers.getString("extension_version"));
        Assert.assertEquals("Test Chrome", browsers.getString("label"));
        // 扩展根本没收到这条请求。
        Assert.assertNull(awaitRequestFrame(extensionSink, 200));
    }

    @Test
    public void browserListOnlyReportsTheCallingUsersBrowsers() {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        RecordingSink otherUserSink = new RecordingSink();
        frameRelay.registerSession("ext-2", null, "user-2", otherUserSink);
        frameRelay.handleHandshake("ext-2", handshakeFrame("hs-2", "inst-2"));
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        JSONArray browsers = cliRelay.forward(cli, browserListRequest("rpc-list-mine"))
                .getJSONObject("result").getJSONArray("browsers");

        Assert.assertEquals(1, browsers.size());
        Assert.assertEquals("inst-1", browsers.getJSONObject(0).getString("instance_id"));
    }

    @Test
    public void explicitBrowserCannotSelectAnotherUsersInstanceOrFallBack() {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        RecordingSink otherUserSink = new RecordingSink();
        frameRelay.registerSession("ext-2", null, "user-2", otherUserSink);
        frameRelay.handleHandshake("ext-2", handshakeFrame("hs-2", "inst-2"));
        BskCliConnection cli = registerCli("cli-1", "user-1", "inst-2");

        JSONObject answer = cliRelay.forward(cli, toolRequest("rpc-foreign", "s1"));

        Assert.assertEquals("protocol_error", answer.getJSONObject("error").getString("code"));
        Assert.assertEquals("extension_disconnected",
                answer.getJSONObject("error").getJSONObject("data").getString("reason"));
        // 既不能投给别人的 inst-2，也不能静默回退到自己的 inst-1。
        Assert.assertNull(awaitMethodFrame(extensionSink, "tool.navigate", 200));
        Assert.assertNull(awaitMethodFrame(otherUserSink, "tool.navigate", 200));
    }

    @Test
    public void sessionListIsAnsweredByTheGatewayNotForwardedToTheExtension() {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        JSONObject request = new JSONObject();
        request.put("id", "rpc-sessions-1");
        request.put("method", "session.list");
        JSONObject answer = cliRelay.forward(cli, request.toJSONString());

        // session.list 也是 daemon 层方法：Rust 由 SessionRegistry 回答，
        // 扩展 dispatcher 里没有这个 case，转过去只会得到 unknown_method。
        Assert.assertEquals("rpc-sessions-1", answer.getString("id"));
        Assert.assertNull(answer.get("error"));
        // 形状对齐 Rust 的 SessionListResult：结果对象里是 sessions 数组。
        // 没有登记过会话时是空数组，而不是按在线浏览器编造的占位条目。
        Assert.assertEquals(0,
                answer.getJSONObject("result").getJSONArray("sessions").size());
        Assert.assertNull(awaitRequestFrame(extensionSink, 200));
    }

    @Test
    public void sessionListReportsSessionsTheExtensionConfirmed() throws Exception {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        BskCliConnection cli = registerCli("cli-1", "user-1", null);
        answerExtensionWith(extensionSink, "tool.session_ensure",
                "{\"agent_window_id\":42,\"window_name\":\"default\",\"tab_group_id\":7}");

        JSONObject start = new JSONObject();
        start.put("id", "rpc-start-1");
        start.put("method", "tool.session_ensure");
        start.put("params", new JSONObject(java.util.Map.of("session_id", "s1")));
        cliRelay.forward(cli, start.toJSONString());

        JSONObject list = new JSONObject();
        list.put("id", "rpc-sessions-2");
        list.put("method", "session.list");
        JSONObject answer = cliRelay.forward(cli, list.toJSONString());

        JSONObject entry = answer.getJSONObject("result").getJSONArray("sessions").getJSONObject(0);
        Assert.assertEquals("s1", entry.getString("session_id"));
        Assert.assertEquals("inst-1", entry.getString("browser_instance_id"));
        Assert.assertEquals(42, entry.getLongValue("agent_window_id"));
        Assert.assertEquals("default", entry.getString("window_name"));
        Assert.assertEquals(7, entry.getLongValue("tab_group_id"));
        // session_count 是真实值，不是硬编码 0。
        JSONObject browser = cliRelay.forward(cli, browserListRequest("rpc-browsers-1"))
                .getJSONObject("result").getJSONArray("browsers").getJSONObject(0);
        Assert.assertEquals(1, browser.getIntValue("session_count"));
    }

    @Test
    public void sessionListDropsSessionsAfterStop() throws Exception {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        BskCliConnection cli = registerCli("cli-1", "user-1", null);
        answerExtensionWith(extensionSink, "tool.session_ensure", "{\"agent_window_id\":42}");

        JSONObject start = new JSONObject();
        start.put("id", "rpc-start-2");
        start.put("method", "tool.session_ensure");
        start.put("params", new JSONObject(java.util.Map.of("session_id", "s1")));
        cliRelay.forward(cli, start.toJSONString());

        answerExtensionWith(extensionSink, "tool.session_stop", "{}");
        JSONObject stop = new JSONObject();
        stop.put("id", "rpc-stop-1");
        stop.put("method", "tool.session_stop");
        stop.put("params", new JSONObject(java.util.Map.of("session_id", "s1")));
        cliRelay.forward(cli, stop.toJSONString());

        JSONObject list = new JSONObject();
        list.put("id", "rpc-sessions-3");
        list.put("method", "session.list");
        Assert.assertEquals(0,
                cliRelay.forward(cli, list.toJSONString())
                        .getJSONObject("result").getJSONArray("sessions").size());
    }

    @Test
    public void windowCloseUnregistersSessionsReportedByExtension() throws Exception {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        BskCliConnection cli = registerCli("cli-1", "user-1", null);
        answerExtensionWith(extensionSink, "tool.session_ensure",
                "{\"agent_window_id\":42,\"window_name\":\"work\"}");
        JSONObject startFirst = new JSONObject();
        startFirst.put("id", "rpc-start-w1");
        startFirst.put("method", "tool.session_ensure");
        startFirst.put("params", new JSONObject(java.util.Map.of("session_id", "s1")));
        cliRelay.forward(cli, startFirst.toJSONString());

        answerExtensionWith(extensionSink, "tool.session_ensure",
                "{\"agent_window_id\":43,\"window_name\":\"other\"}");
        JSONObject startSecond = new JSONObject();
        startSecond.put("id", "rpc-start-w2");
        startSecond.put("method", "tool.session_ensure");
        startSecond.put("params", new JSONObject(java.util.Map.of("session_id", "s2")));
        cliRelay.forward(cli, startSecond.toJSONString());

        answerExtensionWith(extensionSink, "tool.window_close",
                "{\"stopped_session_ids\":[\"s1\"]}");
        JSONObject close = new JSONObject();
        close.put("id", "rpc-window-close-1");
        close.put("method", "tool.window_close");
        close.put("params", new JSONObject(java.util.Map.of("window_id", 42)));
        cliRelay.forward(cli, close.toJSONString());

        JSONArray remaining = cliRelay.forward(cli, sessionListRequest("list-after-window-close"))
                .getJSONObject("result").getJSONArray("sessions");
        Assert.assertEquals(1, remaining.size());
        Assert.assertEquals("s2", remaining.getJSONObject(0).getString("session_id"));
    }

    @Test
    public void windowCloseFallsBackToWindowNameForLegacyExtension() throws Exception {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        BskCliConnection cli = registerCli("cli-1", "user-1", null);
        answerExtensionWith(extensionSink, "tool.session_ensure",
                "{\"agent_window_id\":42,\"window_name\":\"work\"}");
        JSONObject startFirst = new JSONObject();
        startFirst.put("id", "rpc-start-legacy-1");
        startFirst.put("method", "tool.session_ensure");
        startFirst.put("params", new JSONObject(java.util.Map.of("session_id", "s1")));
        cliRelay.forward(cli, startFirst.toJSONString());

        answerExtensionWith(extensionSink, "tool.session_ensure",
                "{\"agent_window_id\":43,\"window_name\":\"other\"}");
        JSONObject startSecond = new JSONObject();
        startSecond.put("id", "rpc-start-legacy-2");
        startSecond.put("method", "tool.session_ensure");
        startSecond.put("params", new JSONObject(java.util.Map.of("session_id", "s2")));
        cliRelay.forward(cli, startSecond.toJSONString());

        answerExtensionWith(extensionSink, "tool.window_close", "{}");
        JSONObject close = new JSONObject();
        close.put("id", "rpc-window-close-legacy");
        close.put("method", "tool.window_close");
        close.put("params", new JSONObject(java.util.Map.of("window_name", "work")));
        cliRelay.forward(cli, close.toJSONString());

        JSONArray remaining = cliRelay.forward(cli, sessionListRequest("list-after-legacy-close"))
                .getJSONObject("result").getJSONArray("sessions");
        Assert.assertEquals(1, remaining.size());
        Assert.assertEquals("s2", remaining.getJSONObject(0).getString("session_id"));
    }

    @Test
    public void windowCloseWithEmptyStoppedListDoesNotFallBackToWindowName() throws Exception {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        BskCliConnection cli = registerCli("cli-1", "user-1", null);
        answerExtensionWith(extensionSink, "tool.session_ensure",
                "{\"agent_window_id\":42,\"window_name\":\"work\"}");
        JSONObject startFirst = new JSONObject();
        startFirst.put("id", "rpc-start-empty-1");
        startFirst.put("method", "tool.session_ensure");
        startFirst.put("params", new JSONObject(java.util.Map.of("session_id", "s1")));
        cliRelay.forward(cli, startFirst.toJSONString());

        answerExtensionWith(extensionSink, "tool.session_ensure",
                "{\"agent_window_id\":43,\"window_name\":\"other\"}");
        JSONObject startSecond = new JSONObject();
        startSecond.put("id", "rpc-start-empty-2");
        startSecond.put("method", "tool.session_ensure");
        startSecond.put("params", new JSONObject(java.util.Map.of("session_id", "s2")));
        cliRelay.forward(cli, startSecond.toJSONString());

        answerExtensionWith(extensionSink, "tool.window_close",
                "{\"stopped_session_ids\":[]}");
        JSONObject close = new JSONObject();
        close.put("id", "rpc-window-close-empty");
        close.put("method", "tool.window_close");
        close.put("params", new JSONObject(java.util.Map.of("window_name", "work")));
        cliRelay.forward(cli, close.toJSONString());

        // 空数组是扩展的明确回答：没有会话被停，不能按同名窗口误杀 s1。
        JSONArray remaining = cliRelay.forward(cli, sessionListRequest("list-after-empty-close"))
                .getJSONObject("result").getJSONArray("sessions");
        Assert.assertEquals(2, remaining.size());
    }

    @Test
    public void failedSessionStartDoesNotLeaveAGhostSession() throws Exception {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        BskCliConnection cli = registerCli("cli-1", "user-1", null);
        int startIndex = extensionSink.frameCount();
        Thread responder = new Thread(() -> {
            String request = awaitMethodFrameFrom(
                    extensionSink, startIndex, "tool.session_ensure", 5000);
            if (request == null) {
                return;
            }
            String id = JSONObject.parseObject(request).getString("id");
            JSONObject response = new JSONObject();
            response.put("id", id);
            JSONObject error = new JSONObject();
            error.put("code", "invalid_params");
            error.put("message", "bad session start");
            response.put("error", error);
            frameRelay.routeResponse("ext-1", id, response);
        });
        responder.start();

        JSONObject start = new JSONObject();
        start.put("id", "rpc-start-failed");
        start.put("method", "tool.session_ensure");
        start.put("params", new JSONObject(java.util.Map.of("session_id", "s-failed")));
        JSONObject answer = cliRelay.forward(cli, start.toJSONString());
        Assert.assertEquals("invalid_params", answer.getJSONObject("error").getString("code"));
        responder.join(5000);

        JSONObject list = new JSONObject();
        list.put("id", "rpc-list-after-failed-start");
        list.put("method", "session.list");
        Assert.assertEquals(0, cliRelay.forward(cli, list.toJSONString())
                .getJSONObject("result").getJSONArray("sessions").size());
    }

    @Test
    public void extensionDisconnectDropsItsSessions() throws Exception {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        BskCliConnection cli = registerCli("cli-1", "user-1", null);
        answerExtensionWith(extensionSink, "tool.session_ensure", "{\"agent_window_id\":42}");

        JSONObject start = new JSONObject();
        start.put("id", "rpc-start-3");
        start.put("method", "tool.session_ensure");
        start.put("params", new JSONObject(java.util.Map.of("session_id", "s1")));
        cliRelay.forward(cli, start.toJSONString());

        // 扩展断连时它内存里的会话全部消失，网关必须同步清掉。
        frameRelay.handleDisconnect("ext-1");

        JSONObject list = new JSONObject();
        list.put("id", "rpc-sessions-4");
        list.put("method", "session.list");
        Assert.assertEquals(0,
                cliRelay.forward(cli, list.toJSONString())
                        .getJSONObject("result").getJSONArray("sessions").size());
    }

    /**
     * 让 mock 扩展连续应答 {@code count} 条指定方法的请求帧。
     *
     * <p>按帧 id 去重，避免同一个 responder 重复应答同一条请求。</p>
     */
    private Thread answerExtensionFor(RecordingSink sink, String method, String resultJson, int count) {
        int startIndex = sink.frameCount();
        Thread responder = new Thread(() -> {
            java.util.Set<String> answered = new java.util.HashSet<>();
            long deadline = System.currentTimeMillis() + 5000;
            while (answered.size() < count && System.currentTimeMillis() < deadline) {
                synchronized (sink.frames) {
                    for (int i = startIndex; i < sink.frames.size(); i++) {
                        String frame = sink.frames.get(i);
                        if (!frame.contains("\"method\":\"" + method + "\"")) continue;
                        String id = JSONObject.parseObject(frame).getString("id");
                        if (!answered.add(id)) continue;
                        JSONObject response = new JSONObject();
                        response.put("id", id);
                        response.put("result", JSONObject.parseObject(resultJson));
                        frameRelay.routeResponse(id, response);
                    }
                }
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        });
        responder.start();
        return responder;
    }

    /**
     * 让 mock 扩展对指定方法回一个固定的成功结果。
     *
     * <p><b>不 join</b>：responder 必须在 {@code forward()} <b>之前</b>启动（它要等
     * 请求帧出现），而 {@code forward()} 是阻塞的。join 会把「等请求」和「发请求」
     * 串成死锁。</p>
     *
     * <p>只认<b>本次调用之后</b>新增的帧：{@code RecordingSink.frames} 是累积的，
     * 从 0 开始扫描会匹配到上一轮的旧帧，用旧 id 应答，当前请求就永远等不到。</p>
     */
    private Thread answerExtensionWith(RecordingSink sink, String method, String resultJson) {
        int startIndex = sink.frameCount();
        Thread responder = new Thread(() -> {
            String request = awaitMethodFrameFrom(sink, startIndex, method, 5000);
            if (request == null) {
                return;
            }
            JSONObject response = new JSONObject();
            response.put("id", JSONObject.parseObject(request).getString("id"));
            response.put("result", JSONObject.parseObject(resultJson));
            frameRelay.routeResponse(response.getString("id"), response);
        });
        responder.start();
        return responder;
    }

    /** 等扩展侧收到指定 method 的请求帧（从 {@code startIndex} 之后开始找）。 */
    private static String awaitMethodFrameFrom(RecordingSink sink, int startIndex,
                                               String method, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            synchronized (sink.frames) {
                for (int i = startIndex; i < sink.frames.size(); i++) {
                    if (sink.frames.get(i).contains("\"method\":\"" + method + "\"")) {
                        return sink.frames.get(i);
                    }
                }
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }

    /** 等扩展侧收到指定 method 的请求帧。 */
    private static String awaitMethodFrame(RecordingSink sink, String method, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            synchronized (sink.frames) {
                for (String frame : sink.frames) {
                    if (frame.contains("\"method\":\"" + method + "\"")) {
                        return frame;
                    }
                }
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }

    private static boolean awaitMethodFrameCount(RecordingSink sink, String method,
                                                 int count, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        String marker = "\"method\":\"" + method + "\"";
        while (System.currentTimeMillis() < deadline) {
            synchronized (sink.frames) {
                long matched = sink.frames.stream().filter(frame -> frame.contains(marker)).count();
                if (matched >= count) {
                    return true;
                }
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    private static String browserListRequest(String id) {
        JSONObject request = new JSONObject();
        request.put("id", id);
        request.put("method", "browser.list");
        return request.toJSONString();
    }

    @Test
    public void waitMsIsSleptLocallyAndReturnsTheWaitAccuracy() {
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        JSONObject request = new JSONObject();
        request.put("id", "rpc-wait-1");
        request.put("method", "tool.wait_ms");
        request.put("params", new JSONObject(java.util.Map.of("duration_ms", 120)));
        long started = System.currentTimeMillis();
        JSONObject answer = cliRelay.forward(cli, request.toJSONString());

        // tool.wait_ms 是 daemon 自己 sleep 的，不经扩展，也不需要 session。
        Assert.assertEquals("rpc-wait-1", answer.getString("id"));
        Assert.assertNull(answer.get("error"));
        Assert.assertEquals(120, answer.getJSONObject("result").getLongValue("waited_ms"));
        Assert.assertTrue(System.currentTimeMillis() - started >= 100);
    }

    @Test
    public void waitMsRejectsDurationsBeyondTheDaemonCap() {
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        JSONObject request = new JSONObject();
        request.put("id", "rpc-wait-2");
        request.put("method", "tool.wait_ms");
        request.put("params", new JSONObject(java.util.Map.of("duration_ms", 5L * 60 * 1000 + 1)));
        JSONObject answer = cliRelay.forward(cli, request.toJSONString());

        // 对齐 Rust daemon 的 MAX_WAIT_MS（5 分钟）：超限要在客户端侧就拒绝。
        Assert.assertEquals("invalid_params", answer.getJSONObject("error").getString("code"));
    }

    @Test
    public void waitMsRejectsAMissingDuration() {
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        JSONObject request = new JSONObject();
        request.put("id", "rpc-wait-3");
        request.put("method", "tool.wait_ms");
        JSONObject answer = cliRelay.forward(cli, request.toJSONString());

        Assert.assertEquals("invalid_params", answer.getJSONObject("error").getString("code"));
    }

    @Test
    public void cancelForwardsToTheExtensionConnectionCarryingTheRequest() throws Exception {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        // 发一条会挂住的请求（扩展不应答），再用 cancel 打它。
        Thread forwarder = new Thread(() -> cliRelay.forward(cli, toolRequest("rpc-long", "s1")));
        forwarder.start();
        Assert.assertNotNull(awaitMethodFrame(extensionSink, "tool.navigate", 5000));

        JSONObject cancel = new JSONObject();
        cancel.put("id", "rpc-cancel-1");
        cancel.put("method", "cancel");
        cancel.put("params", new JSONObject(java.util.Map.of("rpc_id", "rpc-long")));
        JSONObject answer = cliRelay.forward(cli, cancel.toJSONString());

        Assert.assertEquals("rpc-cancel-1", answer.getString("id"));
        Assert.assertTrue(answer.getJSONObject("result").getBooleanValue("cancelled"));
        // 取消帧真的投到了扩展那条连接上，rpc_id 指向被取消的请求。
        String cancelFrame = awaitMethodFrame(extensionSink, "cancel", 2000);
        Assert.assertNotNull(cancelFrame);
        Assert.assertEquals("rpc-long",
                JSONObject.parseObject(cancelFrame).getJSONObject("params").getString("rpc_id"));

        // 收尾：结束挂住的请求，避免测试线程泄漏。
        frameRelay.failPending("rpc-long", "cancelled", "test cleanup", null);
        forwarder.join(5000);
    }

    @Test
    public void cancelForAnUnknownRpcReportsFalse() {
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        JSONObject cancel = new JSONObject();
        cancel.put("id", "rpc-cancel-2");
        cancel.put("method", "cancel");
        cancel.put("params", new JSONObject(java.util.Map.of("rpc_id", "never-sent")));
        JSONObject answer = cliRelay.forward(cli, cancel.toJSONString());

        // 没命中在飞表就如实回 false，不编造成功。
        Assert.assertFalse(answer.getJSONObject("result").getBooleanValue("cancelled"));
    }

    @Test
    public void cancelOfAQueuedRequestPreventsItFromReachingTheExtension() {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        BskCliConnection cli = registerCli("cli-1", "user-1", null);
        String queuedRequest = toolRequest("rpc-queued", "s1");
        Assert.assertTrue(cliRelay.registerQueued(cli, queuedRequest));

        JSONObject cancel = new JSONObject();
        cancel.put("id", "rpc-cancel-queued");
        cancel.put("method", "cancel");
        cancel.put("params", new JSONObject(java.util.Map.of("rpc_id", "rpc-queued")));
        JSONObject cancelAnswer = cliRelay.forward(cli, cancel.toJSONString());

        Assert.assertTrue(cancelAnswer.getJSONObject("result").getBooleanValue("cancelled"));
        JSONObject queuedAnswer = cliRelay.forward(cli, queuedRequest);
        Assert.assertEquals("cancelled", queuedAnswer.getJSONObject("error").getString("code"));
        Assert.assertNull(awaitMethodFrame(extensionSink, "tool.navigate", 200));
        Assert.assertEquals(0, cliRelay.queuedCount());
    }

    @Test
    public void cancelWithoutRpcIdIsRejected() {
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        JSONObject cancel = new JSONObject();
        cancel.put("id", "rpc-cancel-3");
        cancel.put("method", "cancel");
        JSONObject answer = cliRelay.forward(cli, cancel.toJSONString());

        Assert.assertEquals("invalid_params", answer.getJSONObject("error").getString("code"));
    }

    @Test
    public void sessionStopAllStopsEveryTrackedSession() throws Exception {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        // 先建两个会话。
        for (String sessionId : List.of("s1", "s2")) {
            answerExtensionWith(extensionSink, "tool.session_ensure", "{\"agent_window_id\":1}");
            JSONObject start = new JSONObject();
            start.put("id", "start-" + sessionId);
            start.put("method", "tool.session_ensure");
            start.put("params", new JSONObject(java.util.Map.of("session_id", sessionId)));
            cliRelay.forward(cli, start.toJSONString());
        }
        Assert.assertEquals(2, cliRelay.forward(cli, sessionListRequest("list-1"))
                .getJSONObject("result").getJSONArray("sessions").size());

        answerExtensionFor(extensionSink, "tool.session_stop", "{}", 2);
        JSONObject stopAll = new JSONObject();
        stopAll.put("id", "rpc-stop-all-1");
        stopAll.put("method", "session.stop_all");
        JSONObject answer = cliRelay.forward(cli, stopAll.toJSONString());

        // 形状对齐 Rust 的 CliSessionStopResult：{stopped:[...], failed:[...]}。
        Assert.assertEquals("rpc-stop-all-1", answer.getString("id"));
        Assert.assertNull(answer.get("error"));
        Assert.assertEquals(2, answer.getJSONObject("result").getJSONArray("stopped").size());
        Assert.assertEquals(0, answer.getJSONObject("result").getJSONArray("failed").size());
        // 会话表被清空，session_count 归零。
        Assert.assertEquals(0, cliRelay.forward(cli, sessionListRequest("list-2"))
                .getJSONObject("result").getJSONArray("sessions").size());
    }

    // ── 跨用户隔离 ───────────────────────────────────────────

    /**
     * 一台网关服务所有用户，所以 {@code session.list} 不能把别人的会话报出来。
     *
     * <p>Rust daemon 是单机单用户的，它的 {@code SessionRegistry} 天然只有自己
     * 的会话；我们替它回答这个方法，就必须自己补上这层过滤，否则 A 用户的
     * session id / Agent Window id / 交互策略会泄露给 B 用户。</p>
     */
    @Test
    public void sessionListOnlyReportsTheCallingUsersSessions() throws Exception {
        startSessionOn("ext-1", "inst-1", "user-1", extensionSink, "s1");
        startSessionOn("ext-2", "inst-2", "user-2", new RecordingSink(), "s2");

        BskCliConnection userOneCli = registerCli("cli-1", "user-1", null);
        JSONArray mine = cliRelay.forward(userOneCli, sessionListRequest("list-mine"))
                .getJSONObject("result").getJSONArray("sessions");
        Assert.assertEquals(1, mine.size());
        Assert.assertEquals("s1", mine.getJSONObject(0).getString("session_id"));

        BskCliConnection userTwoCli = registerCli("cli-2", "user-2", null);
        JSONArray theirs = cliRelay.forward(userTwoCli, sessionListRequest("list-theirs"))
                .getJSONObject("result").getJSONArray("sessions");
        Assert.assertEquals(1, theirs.size());
        Assert.assertEquals("s2", theirs.getJSONObject(0).getString("session_id"));
    }

    /**
     * {@code session.stop_all} 的「全部」只能是调用者自己的全部。
     *
     * <p>这一条是真正的破坏面：不加过滤时，任意已鉴权的 CLI 都停得掉
     * 其他用户浏览器上正在跑的会话。</p>
     */
    @Test
    public void sessionStopAllLeavesOtherUsersSessionsRunning() throws Exception {
        RecordingSink userTwoSink = new RecordingSink();
        startSessionOn("ext-1", "inst-1", "user-1", extensionSink, "s1");
        startSessionOn("ext-2", "inst-2", "user-2", userTwoSink, "s2");

        BskCliConnection userOneCli = registerCli("cli-1", "user-1", null);
        answerExtensionFor(extensionSink, "tool.session_stop", "{}", 1);
        JSONObject stopAll = new JSONObject();
        stopAll.put("id", "rpc-stop-all-2");
        stopAll.put("method", "session.stop_all");
        JSONObject answer = cliRelay.forward(userOneCli, stopAll.toJSONString());

        Assert.assertEquals(1, answer.getJSONObject("result").getJSONArray("stopped").size());
        Assert.assertEquals("s1", answer.getJSONObject("result")
                .getJSONArray("stopped").getJSONObject(0).getString("session_id"));
        // user-2 的会话既没被停，也没被转发到它那条连接上。
        Assert.assertEquals(0, cliRelay.forward(userOneCli, sessionListRequest("list-after"))
                .getJSONObject("result").getJSONArray("sessions").size());
        BskCliConnection userTwoCli = registerCli("cli-2", "user-2", null);
        JSONArray theirs = cliRelay.forward(userTwoCli, sessionListRequest("list-survived"))
                .getJSONObject("result").getJSONArray("sessions");
        Assert.assertEquals(1, theirs.size());
        Assert.assertEquals("s2", theirs.getJSONObject(0).getString("session_id"));
    }

    @Test
    public void dialogChangedWithoutOperationIdIsIgnoredWithoutDroppingRelay() {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        frameRelay.registerSession("s1", "ext-1", 1L, new JSONObject());

        JSONObject payload = new JSONObject();
        payload.put("session_id", "s1");
        payload.put("dialog", new JSONObject(java.util.Map.of("id", "dialog-malformed")));
        Assert.assertTrue(frameRelay.handleEvent("ext-1", event("dialog.changed", payload)));

        // 畸形事件不能被当成“连接坏了”：同一扩展连接后续事件仍应被正常接收。
        Assert.assertTrue(frameRelay.handleEvent("ext-1",
                event("system.heartbeat", new JSONObject())));
    }

    @Test
    public void dialogChangedReturnsDialogPendingAndOriginalResultRemainsAwaitable() throws Exception {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        frameRelay.registerSession("s1", "ext-1", 1L, new JSONObject());
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        AtomicReference<JSONObject> initial = new AtomicReference<>();
        Thread forwarder = new Thread(() ->
                initial.set(cliRelay.forward(cli, toolRequest("rpc-dialog", "s1"))));
        forwarder.start();
        String forwardedRaw = awaitMethodFrame(extensionSink, "tool.navigate", 5000);
        Assert.assertNotNull(forwardedRaw);
        JSONObject forwarded = JSONObject.parseObject(forwardedRaw);
        String operationId = forwarded.getJSONObject("params").getString("_operation_id");
        Assert.assertNotNull(operationId);

        Assert.assertTrue(frameRelay.handleEvent("ext-1",
                dialogChangedEvent("s1", operationId, "dialog-1")));
        forwarder.join(5000);

        JSONObject pending = initial.get();
        Assert.assertEquals("dialog_pending", pending.getJSONObject("error").getString("code"));
        Assert.assertEquals(operationId,
                pending.getJSONObject("error").getJSONObject("data").getString("operation_id"));

        JSONObject finalResponse = new JSONObject();
        finalResponse.put("id", "rpc-dialog");
        finalResponse.put("result", new JSONObject(java.util.Map.of("ok", true)));
        Assert.assertTrue(frameRelay.routeResponse("ext-1", "rpc-dialog", finalResponse));

        JSONObject awaitAnswer = cliRelay.forward(cli,
                operationRequest("rpc-await", "tool.operation_await", operationId, 100));
        JSONObject awaitResult = awaitAnswer.getJSONObject("result");
        Assert.assertEquals("completed", awaitResult.getString("state"));
        Assert.assertTrue(awaitResult.getJSONObject("result").getBooleanValue("ok"));
    }

    @Test
    public void operationCancelTargetsTheOriginalExtensionRequest() throws Exception {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        frameRelay.registerSession("s1", "ext-1", 1L, new JSONObject());
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        AtomicReference<JSONObject> initial = new AtomicReference<>();
        Thread forwarder = new Thread(() ->
                initial.set(cliRelay.forward(cli, toolRequest("rpc-dialog-cancel", "s1"))));
        forwarder.start();
        JSONObject forwarded = JSONObject.parseObject(
                awaitMethodFrame(extensionSink, "tool.navigate", 5000));
        String operationId = forwarded.getJSONObject("params").getString("_operation_id");
        frameRelay.handleEvent("ext-1", dialogChangedEvent("s1", operationId, "dialog-2"));
        forwarder.join(5000);
        Assert.assertEquals("dialog_pending",
                initial.get().getJSONObject("error").getString("code"));

        JSONObject cancelAnswer = cliRelay.forward(cli,
                operationRequest("rpc-op-cancel", "tool.operation_cancel", operationId, null));
        Assert.assertTrue(cancelAnswer.getJSONObject("result").getBooleanValue("cancelled"));
        String cancelFrame = awaitMethodFrame(extensionSink, "cancel", 2000);
        Assert.assertNotNull(cancelFrame);
        Assert.assertEquals("rpc-dialog-cancel",
                JSONObject.parseObject(cancelFrame).getJSONObject("params").getString("rpc_id"));

        JSONObject cancelled = new JSONObject();
        cancelled.put("id", "rpc-dialog-cancel");
        JSONObject error = new JSONObject();
        error.put("code", "cancelled");
        error.put("message", "cancelled by test");
        cancelled.put("error", error);
        frameRelay.routeResponse("ext-1", "rpc-dialog-cancel", cancelled);

        JSONObject awaitAnswer = cliRelay.forward(cli,
                operationRequest("rpc-await-cancelled", "tool.operation_await", operationId, 100));
        Assert.assertEquals("failed",
                awaitAnswer.getJSONObject("result").getString("state"));
        Assert.assertEquals("cancelled",
                awaitAnswer.getJSONObject("result").getJSONObject("error").getString("code"));
    }

    @Test
    public void sessionUserInterruptCancelsQueuedCommandsBeforeDispatch() {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        frameRelay.registerSession("s1", "ext-1", 1L, new JSONObject());
        BskCliConnection cli = registerCli("cli-1", "user-1", null);
        String queuedRequest = toolRequest("rpc-interrupted", "s1");
        Assert.assertTrue(cliRelay.registerQueued(cli, queuedRequest));

        Assert.assertTrue(frameRelay.handleEvent("ext-1",
                event("session.user_interrupt", new JSONObject(java.util.Map.of("session_id", "s1")))));

        JSONObject answer = cliRelay.forward(cli, queuedRequest);
        Assert.assertEquals("user_aborted", answer.getJSONObject("error").getString("code"));
        Assert.assertNull(awaitMethodFrame(extensionSink, "tool.navigate", 200));
    }

    @Test
    public void sessionUserInterruptCancelsTheInflightExtensionRequest() throws Exception {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        frameRelay.registerSession("s1", "ext-1", 1L, new JSONObject());
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        AtomicReference<JSONObject> answer = new AtomicReference<>();
        Thread forwarder = new Thread(() ->
                answer.set(cliRelay.forward(cli, toolRequest("rpc-interrupt-live", "s1"))));
        forwarder.start();
        Assert.assertNotNull(awaitMethodFrame(extensionSink, "tool.navigate", 5000));

        Assert.assertTrue(frameRelay.handleEvent("ext-1",
                event("session.user_interrupt", new JSONObject(java.util.Map.of("session_id", "s1")))));
        forwarder.join(5000);

        Assert.assertEquals("user_aborted", answer.get().getJSONObject("error").getString("code"));
        String cancelFrame = awaitMethodFrame(extensionSink, "cancel", 2000);
        Assert.assertNotNull(cancelFrame);
        Assert.assertEquals("rpc-interrupt-live",
                JSONObject.parseObject(cancelFrame).getJSONObject("params").getString("rpc_id"));
    }

    @Test
    public void extensionDisconnectCancelsQueuedCommandsForItsSessions() {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        frameRelay.registerSession("s1", "ext-1", 1L, new JSONObject());
        BskCliConnection cli = registerCli("cli-1", "user-1", null);
        String queuedRequest = toolRequest("rpc-ext-down", "s1");
        Assert.assertTrue(cliRelay.registerQueued(cli, queuedRequest));

        frameRelay.handleDisconnect("ext-1");

        JSONObject answer = cliRelay.forward(cli, queuedRequest);
        Assert.assertEquals("cancelled", answer.getJSONObject("error").getString("code"));
        Assert.assertEquals("extension_disconnected",
                answer.getJSONObject("error").getJSONObject("data").getString("reason"));
    }

    @Test
    public void requestHelpWaitBudgetOutlivesTheClientTimeout() {
        BskFrameRelay relay60 = new BskFrameRelay(
                new BskSessionQueue(), new BskHandshakeResponder(), 60);
        BskCliRelay relay = new BskCliRelay(relay60, 240);
        JSONObject params = new JSONObject();
        params.put("session_id", "s1");
        params.put("timeout_ms", 300_000);
        JSONObject request = new JSONObject();
        request.put("id", "rpc-help");
        request.put("method", "tool.request_help");
        request.put("params", params);

        Assert.assertTrue(relay.awaitTimeoutSecondsFor(request.toJSONString())
                > relay60.timeoutSecondsFor(request.toJSONString()));
        Assert.assertTrue(relay.awaitTimeoutSecondsFor(request.toJSONString()) > 315);
    }

    @Test
    public void dialogEventIsAcceptedWhenTheOperationExistsButSessionListDoesNot() throws Exception {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        AtomicReference<JSONObject> initial = new AtomicReference<>();
        Thread forwarder = new Thread(() ->
                initial.set(cliRelay.forward(cli, toolRequest("rpc-dialog-orphan", "s1"))));
        forwarder.start();
        JSONObject forwarded = JSONObject.parseObject(
                awaitMethodFrame(extensionSink, "tool.navigate", 5000));
        String operationId = forwarded.getJSONObject("params").getString("_operation_id");

        Assert.assertTrue(frameRelay.handleEvent("ext-1",
                dialogChangedEvent("s1", operationId, "dialog-orphan")));
        forwarder.join(5000);

        Assert.assertEquals("dialog_pending",
                initial.get().getJSONObject("error").getString("code"));
    }

    @Test
    public void pendingDialogIsNotTimedOutByTheTransportBudget() throws Exception {
        BskFrameRelay timingRelay = new BskFrameRelay(
                new BskSessionQueue(), new BskHandshakeResponder(), 1);
        BskCliRelay timingCliRelay = new BskCliRelay(timingRelay, 2);
        RecordingSink timingSink = new RecordingSink();
        timingRelay.registerSession("ext-1", null, "user-1", timingSink);
        timingRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        timingRelay.registerSession("s1", "ext-1", 1L, new JSONObject());
        BskCliConnection cli = new BskCliConnection(
                "cli-timing", "user-1", null, new RecordingSink());
        timingCliRelay.register(cli);

        AtomicReference<JSONObject> initial = new AtomicReference<>();
        Thread forwarder = new Thread(() ->
                initial.set(timingCliRelay.forward(cli, toolRequest("rpc-dialog-slow", "s1"))));
        forwarder.start();
        JSONObject forwarded = JSONObject.parseObject(
                awaitMethodFrame(timingSink, "tool.navigate", 5000));
        String operationId = forwarded.getJSONObject("params").getString("_operation_id");
        Thread.sleep(1_200);
        Assert.assertTrue(timingRelay.handleEvent("ext-1",
                dialogChangedEvent("s1", operationId, "dialog-slow")));
        forwarder.join(5000);

        Assert.assertEquals("dialog_pending",
                initial.get().getJSONObject("error").getString("code"));
    }

    @Test
    public void dialogAwareNotFoundResponseDropsTheTrackedSession() throws Exception {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        frameRelay.registerSession("s1", "ext-1", 1L, new JSONObject());
        BskCliConnection cli = registerCli("cli-1", "user-1", null);
        int startIndex = extensionSink.frameCount();
        Thread responder = new Thread(() -> {
            String request = awaitMethodFrameFrom(
                    extensionSink, startIndex, "tool.navigate", 5000);
            if (request == null) {
                return;
            }
            String id = JSONObject.parseObject(request).getString("id");
            JSONObject response = new JSONObject();
            response.put("id", id);
            JSONObject error = new JSONObject();
            error.put("code", "not_found");
            error.put("message", "session vanished");
            response.put("error", error);
            frameRelay.routeResponse("ext-1", id, response);
        });
        responder.start();

        JSONObject answer = cliRelay.forward(cli, toolRequest("rpc-dialog-not-found", "s1"));
        responder.join(5000);

        Assert.assertEquals("not_found", answer.getJSONObject("error").getString("code"));
        Assert.assertTrue(frameRelay.sessionStatusEntries("user-1").isEmpty());
    }

    @Test
    public void cliCannotUnregisterWhileItsForwardIsStillSending() throws Exception {
        CountDownLatch sendEntered = new CountDownLatch(1);
        CountDownLatch releaseSend = new CountDownLatch(1);
        AtomicBoolean unregisterReturned = new AtomicBoolean();
        BskSink blockingSink = new BskSink() {
            @Override
            public void send(String json) {
                if (json.contains("\"method\":\"tool.navigate\"")) {
                    sendEntered.countDown();
                    try {
                        releaseSend.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            }

            @Override
            public void close() {
            }
        };
        frameRelay.registerSession("ext-1", null, "user-1", blockingSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        BskCliConnection cli = registerCli("cli-1", "user-1", null);

        Thread forwarder = new Thread(() ->
                cliRelay.forward(cli, toolRequest("rpc-blocked-send", "s1")));
        forwarder.start();
        Assert.assertTrue(sendEntered.await(5, TimeUnit.SECONDS));

        Thread unregister = new Thread(() -> {
            cliRelay.unregister("cli-1");
            unregisterReturned.set(true);
        });
        unregister.start();
        Thread.sleep(150);
        Assert.assertFalse(unregisterReturned.get());

        releaseSend.countDown();
        unregister.join(5000);
        forwarder.join(5000);
        Assert.assertTrue(unregisterReturned.get());
    }

    @Test
    public void dialogOperationCapacityFallsBackToPlainDispatch() throws Exception {
        frameRelay.registerSession("ext-1", null, "user-1", extensionSink);
        frameRelay.handleHandshake("ext-1", handshakeFrame("hs-1", "inst-1"));
        frameRelay.registerSession("s1", "ext-1", 1L, new JSONObject());
        BskCliRelay capacityRelay = new BskCliRelay(frameRelay, 10);
        BskCliConnection cli = new BskCliConnection(
                "cli-capacity", "user-1", null, new RecordingSink());
        capacityRelay.register(cli);
        ExecutorService workers = Executors.newFixedThreadPool(65);
        try {
            for (int i = 0; i < BskDialogOperations.MAX_OPERATIONS; i++) {
                String rpcId = "rpc-capacity-" + i;
                workers.submit(() -> capacityRelay.forward(cli, toolRequest(rpcId, "s1")));
            }
            Assert.assertTrue(awaitMethodFrameCount(
                    extensionSink, "tool.navigate", BskDialogOperations.MAX_OPERATIONS, 5000));

            workers.submit(() -> capacityRelay.forward(
                    cli, toolRequest("rpc-capacity-overflow", "s1")));
            Assert.assertTrue(awaitMethodFrameCount(
                    extensionSink, "tool.navigate", BskDialogOperations.MAX_OPERATIONS + 1, 5000));
        } finally {
            frameRelay.handleDisconnect("ext-1");
            workers.shutdownNow();
        }
    }

    private static JSONObject dialogChangedEvent(String sessionId, String operationId,
                                                 String dialogId) {
        JSONObject dialog = new JSONObject();
        dialog.put("id", dialogId);
        dialog.put("type", "confirm");
        JSONObject payload = new JSONObject();
        payload.put("session_id", sessionId);
        payload.put("operation_id", operationId);
        payload.put("dialog", dialog);
        return event("dialog.changed", payload);
    }

    private static JSONObject event(String event, JSONObject payload) {
        JSONObject frame = new JSONObject();
        frame.put("event", event);
        frame.put("payload", payload);
        return frame;
    }

    private static String operationRequest(String rpcId, String method,
                                           String operationId, Integer waitMs) {
        JSONObject params = new JSONObject();
        params.put("session_id", "s1");
        params.put("operation_id", operationId);
        if (waitMs != null) {
            params.put("wait_ms", waitMs);
        }
        JSONObject request = new JSONObject();
        request.put("id", rpcId);
        request.put("method", method);
        request.put("params", params);
        return request.toJSONString();
    }

    /** 在指定用户的扩展连接上建一个会话（走完整的 start 应答路径）。 */
    private void startSessionOn(String connectionId, String instanceId, String userId,
                                RecordingSink sink, String sessionId) throws Exception {
        frameRelay.registerSession(connectionId, null, userId, sink);
        frameRelay.handleHandshake(connectionId, handshakeFrame("hs-" + connectionId, instanceId));
        answerExtensionWith(sink, "tool.session_ensure", "{\"agent_window_id\":1}");
        BskCliConnection cli = registerCli("cli-for-" + sessionId, userId, null);
        JSONObject start = new JSONObject();
        start.put("id", "start-" + sessionId);
        start.put("method", "tool.session_ensure");
        start.put("params", new JSONObject(java.util.Map.of("session_id", sessionId)));
        cliRelay.forward(cli, start.toJSONString());
    }

    private static String sessionListRequest(String id) {
        JSONObject request = new JSONObject();
        request.put("id", id);
        request.put("method", "session.list");
        return request.toJSONString();
    }

    /** 记录写出的帧。 */
    private static final class RecordingSink implements BskSink {
        final List<String> frames = new ArrayList<>();

        /** 当前帧数，用来划定「只看这之后的新帧」。 */
        int frameCount() {
            synchronized (frames) {
                return frames.size();
            }
        }

        @Override
        public void send(String json) {
            synchronized (frames) {
                frames.add(json);
            }
        }

        @Override
        public void close() {
        }
    }
}
