package org.wwz.ai.infrastructure.http;

import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.Request;
import okhttp3.RequestBody;
import org.junit.Assert;
import org.junit.Test;

import java.nio.charset.StandardCharsets;

/**
 * cute-tool 全局签名拦截器契约（架构降熵 P0 批次3）：
 * 与 Python internal_auth 同一跨语言向量、只签 cute-tool 路径、
 * multipart 走 unsigned-body。
 */
public class CuteToolAuthInterceptorTest {

    @Test
    public void signMatchesPythonCrossLanguageVector() {
        // 与 cute-tool/tests/test_shell_internal_auth.py 同一组输入/期望。
        String signature = CuteToolAuthInterceptor.sign(
                "test-secret", "GET",
                "/v1/shell/completions/pending?limit=100",
                "1700000000", "nonce-abc", new byte[0]);
        Assert.assertEquals(
                "1c6e356e132be707ef32357a54def64b271435359375def01a988272b48653e6",
                signature);
    }

    @Test
    public void onlyCuteToolPathsAreSigned() {
        Assert.assertTrue(CuteToolAuthInterceptor.isCuteToolPath("/v1/tool/web_search"));
        Assert.assertTrue(CuteToolAuthInterceptor.isCuteToolPath("/v1/file_tool/upload_file_data"));
        Assert.assertTrue(CuteToolAuthInterceptor.isCuteToolPath("/v1/shell/sessions"));
        Assert.assertTrue(CuteToolAuthInterceptor.isCuteToolPath("/v1/sop/list"));
        Assert.assertTrue(CuteToolAuthInterceptor.isCuteToolPath("/v1/documents/upload"));
        Assert.assertTrue(CuteToolAuthInterceptor.isCuteToolPath("/v1/mrag/sessions/list"));
        Assert.assertTrue(CuteToolAuthInterceptor.isCuteToolPath("/v1/home/stat"));
        Assert.assertFalse(CuteToolAuthInterceptor.isCuteToolPath("/v1/chat/completions"));
        Assert.assertFalse(CuteToolAuthInterceptor.isCuteToolPath("/health"));
        Assert.assertFalse(CuteToolAuthInterceptor.isCuteToolPath(null));
    }

    @Test
    public void signRequestBindsJsonBody() throws Exception {
        Request request = new Request.Builder()
                .url("http://127.0.0.1:1601/v1/tool/web_search")
                .post(RequestBody.create("{\"q\":\"x\"}",
                        MediaType.get("application/json")))
                .build();
        Request signed = CuteToolAuthInterceptor.signRequest(
                request, "secret", "1700000000", "nonce-1");
        Assert.assertEquals("1700000000", signed.header("X-Cute-Timestamp"));
        Assert.assertEquals("nonce-1", signed.header("X-Cute-Nonce"));
        Assert.assertNull(signed.header("X-Cute-Body-Mode"));
        Assert.assertEquals(
                CuteToolAuthInterceptor.sign("secret", "POST", "/v1/tool/web_search",
                        "1700000000", "nonce-1",
                        "{\"q\":\"x\"}".getBytes(StandardCharsets.UTF_8)),
                signed.header("X-Cute-Signature"));
    }

    @Test
    public void multipartRequestUsesUnsignedBodyMode() throws Exception {
        RequestBody multipart = new MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("requestId", "s1")
                .addFormDataPart("file", "a.txt",
                        RequestBody.create("hello", MediaType.get("text/plain")))
                .build();
        Request request = new Request.Builder()
                .url("http://127.0.0.1:1601/v1/file_tool/upload_file_data")
                .post(multipart)
                .build();
        Request signed = CuteToolAuthInterceptor.signRequest(
                request, "secret", "1700000000", "nonce-2");
        Assert.assertEquals("unsigned", signed.header("X-Cute-Body-Mode"));
        Assert.assertEquals(
                CuteToolAuthInterceptor.sign("secret", "POST",
                        "/v1/file_tool/upload_file_data",
                        "1700000000", "nonce-2", new byte[0]),
                signed.header("X-Cute-Signature"));
    }
}
