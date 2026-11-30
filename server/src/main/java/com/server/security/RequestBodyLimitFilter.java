package com.server.security;

import com.server.exception.RequestTooLargeException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;

/**
 * Every request body has a size limit, checked before anything reads it (no sign-in needed to
 * send one, and the rate limits run only after a body is read):
 * <ul>
 *   <li>sign-in ({@code /api/v1/auth/**}) and the public routes ({@code /api/v1/public/**}: Contact us,
 *       online catalogue orders): {@value #PUBLIC_LIMIT} bytes, and no files;</li>
 *   <li>Cashfree's and Meta's webhooks: {@value #WEBHOOK_LIMIT} bytes (Meta's can be up to 3 MB);</li>
 *   <li>any other body: {@value #JSON_LIMIT} bytes. Files (multipart) are held to
 *       spring.servlet.multipart's limits instead, which Tomcat applies as it reads them.</li>
 * </ul>
 * A body that says it's larger is refused at once with 413; one with no length (chunked) is
 * counted as it's read and stops at the limit, which also answers 413 (GlobalExceptionHandler).
 * The bytes pass through unchanged, so the webhooks still check their signatures over the raw body.
 * Right after CORS (CorsConfig), so a refusal here carries its headers.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
public class RequestBodyLimitFilter extends OncePerRequestFilter {

    static final long PUBLIC_LIMIT = 64 * 1024;
    static final long WEBHOOK_LIMIT = 3 * 1024 * 1024;
    static final long JSON_LIMIT = 1024 * 1024;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getServletPath() + (request.getPathInfo() != null ? request.getPathInfo() : "");
        boolean open = path.startsWith("/api/v1/auth/") || path.startsWith("/api/v1/public/");
        String type = request.getContentType();
        boolean multipart = type != null && type.toLowerCase(Locale.ROOT).startsWith("multipart/");
        if (multipart && !open) {
            chain.doFilter(request, response);
            return;
        }
        if (multipart) {
            refuse(response, HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE, "Unsupported content type");
            return;
        }
        long limit = !open ? JSON_LIMIT : path.endsWith("/webhook") ? WEBHOOK_LIMIT : PUBLIC_LIMIT;
        if (request.getContentLengthLong() > limit) {
            refuse(response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, RequestTooLargeException.MESSAGE);
            return;
        }
        chain.doFilter(new Limited(request, limit), response);
    }

    /** The same body GlobalExceptionHandler answers with. */
    private static void refuse(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"timestamp\":\"" + Instant.now() + "\",\"status\":" + status
                + ",\"error\":\"" + message + "\"}");
    }

    /** The request with its body counted as it's read. */
    private static final class Limited extends HttpServletRequestWrapper {

        private final long limit;
        private ServletInputStream body;

        Limited(HttpServletRequest request, long limit) {
            super(request);
            this.limit = limit;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (body == null) body = new Counted(super.getInputStream(), limit);
            return body;
        }

        @Override
        public BufferedReader getReader() throws IOException {
            String encoding = getCharacterEncoding();
            Charset charset = encoding != null ? Charset.forName(encoding) : StandardCharsets.UTF_8;
            return new BufferedReader(new InputStreamReader(getInputStream(), charset));
        }
    }

    private static final class Counted extends ServletInputStream {

        private final ServletInputStream in;
        private final long limit;
        private long read;

        Counted(ServletInputStream in, long limit) {
            this.in = in;
            this.limit = limit;
        }

        @Override
        public int read() throws IOException {
            int b = in.read();
            if (b >= 0) count(1);
            return b;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int n = in.read(buffer, offset, length);
            if (n > 0) count(n);
            return n;
        }

        private void count(int n) throws RequestTooLargeException {
            read += n;
            if (read > limit) throw new RequestTooLargeException();
        }

        @Override
        public boolean isFinished() {
            return in.isFinished();
        }

        @Override
        public boolean isReady() {
            return in.isReady();
        }

        @Override
        public void setReadListener(ReadListener listener) {
            in.setReadListener(listener);
        }
    }
}
