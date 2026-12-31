package org.wwz.ai.domain.agent.adapter.port;

import org.wwz.ai.domain.agent.runtime.dto.FileRequest;
import org.wwz.ai.domain.agent.runtime.dto.FileResponse;

import java.io.IOException;

/**
 * 文件产物端口。
 * domain 只表达“上传文件 / 查询文件 / 读取文件内容”，由 infrastructure 承接具体文件服务协议。
 *
 * <p>失败契约（与当前 infrastructure 适配器一致）：</p>
 * <ul>
 *   <li>返回值可能为 null：{@link #upload} / {@link #get} 在响应体为空时返回 null；
 *       {@link #uploadLocalFile} 在响应体为空或不是合法 JSON 时返回 null；</li>
     *   <li>网络失败、远端非 2xx、本地文件缺失或不在允许根目录内、超过上传/下载大小上限均抛 {@link IOException}，
 *       其中 {@link #readBytes(String, Long, long)} 的超限在流式读取阶段就会抛；</li>
 *   <li>“文件不存在”没有独立信号：远端 2xx 但缺少 URL 字段时返回 ossUrl 为 null 的
 *       {@link FileResponse}，调用方必须自行判空，不能只看是否抛异常。</li>
 * </ul>
 */
public interface FileArtifactPort {

    /**
     * 上传文本文件到远端文件服务。
     */
    FileResponse upload(String serviceBaseUrl, FileRequest request) throws IOException;

    /**
     * 以 multipart 流式上传本地文件二进制内容。
     * 第三批起统一 upload：不再有发 localPath 让 Python 自己读的
     * register 模式（共享卷假设已退役）。
     */
    FileResponse uploadLocalFile(String serviceBaseUrl, FileRequest request) throws IOException;

    /**
     * 物化本地文件的统一入口：统一 {@link #uploadLocalFile} 流式上传，
     * 不感知部署拓扑、不假设共享卷。
     */
    FileResponse materializeLocalFile(String serviceBaseUrl, FileRequest request) throws IOException;

    /**
     * 按文件名获取远端文件信息。
     */
    FileResponse get(String serviceBaseUrl, FileRequest request) throws IOException;

    /**
     * 读取指定 URL 的文本内容。
     * <p>仅适合文本文件；二进制请用 {@link #readBytes(String, Long)}。
     */
    String readText(String url, Long timeoutSeconds) throws IOException;

    /**
     * 读取指定 URL 的原始字节（xlsx/pdf/图片等二进制附件必须走此接口）。
     */
    byte[] readBytes(String url, Long timeoutSeconds) throws IOException;

    /** 读取原始字节，并在流式读取阶段限制最大响应大小。 */
    byte[] readBytes(String url, Long timeoutSeconds, long maxBytes) throws IOException;

    /**
     * 打开远端文件下载流（Java 直读 Home 迁移第二批）：调用方逐块转发
     * 给 Home 流式登记，不整包进内存、不写临时文件。超 {@code maxBytes}
     * 在读取阶段抛 {@link IOException}（消息含 exceeds limit）；
     * 调用方必须关闭返回流（连带关闭底层响应）。
     * 默认实现只作测试替身兜底（整读转流），生产适配器必须覆盖为真流式。
     */
    default java.io.InputStream openStream(String url, Long timeoutSeconds,
                                           long maxBytes) throws IOException {
        return new java.io.ByteArrayInputStream(readBytes(url, timeoutSeconds, maxBytes));
    }
}
