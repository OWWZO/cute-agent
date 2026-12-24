package org.wwz.ai.infrastructure.hotspot.notify;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.wwz.ai.domain.hotspot.notify.HotspotNotifier;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.function.Function;

/**
 * 自定义机器人 webhook 发送与确认判定：HTTP 4xx 明确失败，5xx 或非 JSON 回复记为结果不明。
 */
final class WebhookHttpSender {

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private WebhookHttpSender() {
    }

    static HotspotNotifier.Result post(String url, Object message,
                                       Function<JSONObject, Object> codeReader) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.toJSONString(message)))
                    .build();
            HttpResponse<String> response = CLIENT.send(request,
                    HttpResponse.BodyHandlers.ofString());
            String body = truncate(response.body());
            int status = response.statusCode();
            if (status >= 400 && status < 500) {
                return new HotspotNotifier.Result(HotspotNotifier.Status.FAILED, body);
            }
            try {
                JSONObject json = response.body() == null || response.body().isBlank()
                        ? null : JSON.parseObject(response.body());
                Object ack = json == null ? null : codeReader.apply(json);
                if (status >= 200 && status < 300 && ack instanceof Number number) {
                    return new HotspotNotifier.Result(
                            number.intValue() == 0 ? HotspotNotifier.Status.SENT
                                    : HotspotNotifier.Status.FAILED, body);
                }
            } catch (RuntimeException ignored) {
                // 非 JSON 回复：无法确认是否送达
            }
            return new HotspotNotifier.Result(HotspotNotifier.Status.UNKNOWN, body);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new HotspotNotifier.Result(HotspotNotifier.Status.UNKNOWN, truncate(e.getMessage()));
        } catch (Exception e) {
            return new HotspotNotifier.Result(HotspotNotifier.Status.UNKNOWN, truncate(e.getMessage()));
        }
    }

    private static String truncate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= 500 ? text : text.substring(0, 500);
    }
}
