package org.wwz.ai.trigger.http.events;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;

import java.io.IOException;

/**
 * chunked 请求的读取上限：没有 Content-Length 时按实际读入字节计数，
 * 超限抛 {@link BodyTooLargeException}，由 Spring 转成 500 之前的明确失败。
 */
final class BoundedRequestWrapper extends HttpServletRequestWrapper {

    private final long maxBytes;

    BoundedRequestWrapper(HttpServletRequest request, long maxBytes) {
        super(request);
        this.maxBytes = maxBytes;
    }

    @Override
    public ServletInputStream getInputStream() throws IOException {
        ServletInputStream delegate = super.getInputStream();
        return new ServletInputStream() {
            private long read;

            @Override
            public boolean isFinished() {
                return delegate.isFinished();
            }

            @Override
            public boolean isReady() {
                return delegate.isReady();
            }

            @Override
            public void setReadListener(ReadListener listener) {
                delegate.setReadListener(listener);
            }

            @Override
            public int read() throws IOException {
                int value = delegate.read();
                if (value >= 0) {
                    count(1);
                }
                return value;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                int read = delegate.read(buffer, offset, length);
                if (read > 0) {
                    count(read);
                }
                return read;
            }

            private void count(int bytes) throws IOException {
                read += bytes;
                if (read > maxBytes) {
                    throw new IOException("request body exceeds " + maxBytes + " bytes");
                }
            }
        };
    }
}
