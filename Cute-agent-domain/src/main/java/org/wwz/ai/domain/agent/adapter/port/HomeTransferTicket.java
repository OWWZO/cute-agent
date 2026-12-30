package org.wwz.ai.domain.agent.adapter.port;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.apache.commons.lang3.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;

/**
 * Home 直连签名票（阶段3，5.8）：Java 签票、Python 验票，算法与
 * cute-tool {@code home/transfer.py} 逐字节一致：
 * {@code base64url(jsonClaims).hmac_sha256_hex}，密钥复用
 * CUTE_TOOL_SHARED_SECRET（回退 CUTE_INTERNAL_EVENT_SECRET）。
 * 票据绑定 owner/purpose/fileId/homePath/size，浏览器凭票直连
 * Python，文件字节不经 Java。预览读票（kind=preview/file_preview）不过期、
 * 不写 exp（王指令，Python 验票同步跳过 exp 校验）；上传票
 * 保持 900s exp 与一次性消费。预览链接泄露即长期可读该文件，
 * 撤销只能轮换共享密钥（全部票据失效）或删/移文件。
 */
public final class HomeTransferTicket {

    public static final long MAX_UPLOAD_BYTES = 500L * 1024 * 1024;
    public static final long DEFAULT_TTL_SECONDS = 900L;

    private HomeTransferTicket() {
    }

    public static String mint(Map<String, Object> claims, String secret) {
        if (StringUtils.isBlank(secret)) {
            throw new IllegalStateException(
                    "CUTE_TOOL_SHARED_SECRET 未配置，无法签发 Home 直连票据");
        }
        JSONObject payload = new JSONObject(true);
        payload.putAll(claims);
        payload.putIfAbsent("v", 1);
        String kind = payload.getString("kind");
        if ("preview".equals(kind) || "file_preview".equals(kind)) {
            payload.remove("exp");
        } else {
            payload.putIfAbsent("exp",
                    System.currentTimeMillis() / 1000L + DEFAULT_TTL_SECONDS);
        }
        String body = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(JSON.toJSONString(payload).getBytes(StandardCharsets.UTF_8));
        return body + "." + hmacHex(secret.trim(), body);
    }

    static String hmacHex(String secret, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("sign home transfer ticket failed", e);
        }
    }
}
