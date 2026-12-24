package org.wwz.ai.application.hotspot.publication;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;

public final class HotspotCursorCodec {

    private HotspotCursorCodec() {
    }

    public static String encode(JSONObject payload) {
        byte[] bytes = payload.toJSONString().getBytes(StandardCharsets.UTF_8);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static JSONObject decode(String token) {
        if (token == null || token.isBlank() || token.length() > 2048) {
            return null;
        }
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(token);
            JSONObject parsed = JSON.parseObject(new String(bytes, StandardCharsets.UTF_8));
            return parsed;
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static String textHash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String queryBinding(String mode, String window, String by,
                                      String category, String q) {
        return textHash(String.valueOf(mode) + "|" + window + "|" + by + "|"
                + (category == null ? "" : category) + "|" + (q == null ? "" : q));
    }
}
