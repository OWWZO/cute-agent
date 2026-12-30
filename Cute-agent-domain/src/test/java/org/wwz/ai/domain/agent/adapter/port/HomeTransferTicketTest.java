package org.wwz.ai.domain.agent.adapter.port;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.Assert;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 预览读票不过期（王指令）：preview 票不写 exp；上传票保持
 * 900s TTL。验票在 Python 侧（cute-tool transfer.py），其
 * preview/file_preview 跳过 exp 校验、upload/file_download
 * 照旧过期，由 test_home_transfer_security.py 覆盖。
 */
public class HomeTransferTicketTest {

    private static JSONObject decodeClaims(String ticket) {
        String body = ticket.substring(0, ticket.lastIndexOf('.'));
        return JSON.parseObject(new String(
                Base64.getUrlDecoder().decode(body), StandardCharsets.UTF_8));
    }

    @Test
    public void previewTicketHasNoExpiry() {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("kind", "preview");
        claims.put("ownerId", "u1");
        claims.put("homePath", "workspace/report.md");
        JSONObject payload = decodeClaims(
                HomeTransferTicket.mint(claims, "test-secret"));
        Assert.assertEquals("preview", payload.getString("kind"));
        Assert.assertEquals("u1", payload.getString("ownerId"));
        Assert.assertFalse("preview ticket must not carry exp",
                payload.containsKey("exp"));
    }

    @Test
    public void previewTicketDropsCallerSuppliedExpiry() {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("kind", "preview");
        claims.put("ownerId", "u1");
        claims.put("homePath", "workspace/report.md");
        claims.put("exp", 1L);
        JSONObject payload = decodeClaims(
                HomeTransferTicket.mint(claims, "test-secret"));
        Assert.assertFalse(payload.containsKey("exp"));
    }

    @Test
    public void uploadTicketKeepsShortExpiry() {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("kind", "upload");
        claims.put("ownerId", "u1");
        claims.put("fileId", "f1");
        JSONObject payload = decodeClaims(
                HomeTransferTicket.mint(claims, "test-secret"));
        long now = System.currentTimeMillis() / 1000L;
        long exp = payload.getLongValue("exp");
        Assert.assertTrue("upload exp must be in the future", exp > now);
        Assert.assertTrue("upload exp must stay within the 900s TTL",
                exp - now <= HomeTransferTicket.DEFAULT_TTL_SECONDS);
    }
}
