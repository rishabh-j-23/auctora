package dev.auctora.config;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Counts request body bytes as they are consumed so chunked requests cannot bypass the payload cap.
 * Throws {@link PayloadTooLargeException} as soon as the declared limit is exceeded.
 */
public class LimitedBodyHttpServletRequestWrapper extends HttpServletRequestWrapper {
    private final int maxBytes;

    public LimitedBodyHttpServletRequestWrapper(HttpServletRequest request, int maxBytes) {
        super(request);
        this.maxBytes = maxBytes;
    }

    @Override
    public ServletInputStream getInputStream() throws IOException {
        return new CountingServletInputStream(super.getInputStream(), maxBytes);
    }

    @Override
    public BufferedReader getReader() throws IOException {
        return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
    }

    public static class PayloadTooLargeException extends RuntimeException {
        public PayloadTooLargeException() {
            super("Request body exceeds the allowed size");
        }
    }

    private static final class CountingServletInputStream extends ServletInputStream {
        private final InputStream delegate;
        private final int maxBytes;
        private long count;
        private boolean finished;

        private CountingServletInputStream(InputStream delegate, int maxBytes) {
            this.delegate = delegate;
            this.maxBytes = maxBytes;
        }

        @Override
        public int read() throws IOException {
            int value = delegate.read();
            if (value == -1) {
                finished = true;
            } else {
                count(1);
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int read = delegate.read(buffer, offset, length);
            if (read == -1) {
                finished = true;
            } else {
                count(read);
            }
            return read;
        }

        private void count(int bytes) {
            count += bytes;
            if (count > maxBytes) {
                throw new PayloadTooLargeException();
            }
        }

        @Override
        public boolean isFinished() {
            return finished;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            throw new UnsupportedOperationException("Async request bodies are not supported");
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}
