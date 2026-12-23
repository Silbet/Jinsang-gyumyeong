package com.jinsang.analysis;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.ClientHttpResponse;

/**
 * Spring AI OpenAiApi RestClient가 본문 수신 시간(60초)과 응답 크기(512KiB) 제한을
 * 엄격히 지키도록 감싸는 JDK HttpClient 기반 요청 팩터리.
 */
public final class BoundedHttpRequestFactory implements ClientHttpRequestFactory {
    static final int MAX_RESPONSE_BYTES = 512 * 1024;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

    private final HttpClient httpClient;
    private final long deadlineNanos;
    private final int maxResponseBytes;

    BoundedHttpRequestFactory(HttpClient httpClient, Duration totalTimeout, int maxResponseBytes) {
        this.httpClient = httpClient;
        this.deadlineNanos = System.nanoTime() + totalTimeout.toNanos();
        this.maxResponseBytes = maxResponseBytes;
    }

    public static HttpClient newSharedHttpClient() {
        return HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public ClientHttpRequest createRequest(URI uri, HttpMethod httpMethod) {
        return new BoundedClientHttpRequest(uri, httpMethod);
    }

    // JDK 17/21의 요청 제한 시간만으로는 헤더 수신 이후 지연까지 제한되지 않는다.
    public static RawResponse receive(HttpClient client, HttpRequest request, int maxBytes)
            throws IOException, InterruptedException {
        long budget = request.timeout().orElse(Duration.ofSeconds(60)).toNanos();
        long start = System.nanoTime();
        var pending = client.sendAsync(request, info -> new LimitedBody(maxBytes));
        try {
            long remaining = Math.max(1L, budget - (System.nanoTime() - start));
            HttpResponse<byte[]> response = pending.get(remaining, TimeUnit.NANOSECONDS);
            return new RawResponse(response.statusCode(), response.headers().map(), response.body());
        } catch (TimeoutException ex) {
            pending.cancel(true);
            throw new HttpTimeoutException("Analysis response timed out");
        } catch (InterruptedException ex) {
            pending.cancel(true);
            throw ex;
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof HttpTimeoutException timeout) {
                throw timeout;
            }
            if (ex.getCause() instanceof IOException io) {
                throw io;
            }
            throw new IOException("Analysis request failed", ex.getCause());
        }
    }

    public record RawResponse(int statusCode, Map<String, List<String>> headers, byte[] body) {}

    private final class BoundedClientHttpRequest implements ClientHttpRequest {
        private final URI uri;
        private final HttpMethod method;
        private final HttpHeaders headers = new HttpHeaders();
        private final Map<String, Object> attributes = new HashMap<>();
        private final ByteArrayOutputStream bodyStream = new ByteArrayOutputStream();

        private BoundedClientHttpRequest(URI uri, HttpMethod method) {
            this.uri = uri;
            this.method = method;
        }

        @Override
        public HttpMethod getMethod() {
            return method;
        }

        @Override
        public URI getURI() {
            return uri;
        }

        @Override
        public Map<String, Object> getAttributes() {
            return attributes;
        }

        @Override
        public HttpHeaders getHeaders() {
            return headers;
        }

        @Override
        public OutputStream getBody() {
            return bodyStream;
        }

        @Override
        public ClientHttpResponse execute() throws IOException {
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0L) {
                throw new HttpTimeoutException("Analysis response timed out");
            }
            Duration remainingTimeout = Duration.ofNanos(Math.max(1_000_000L, remainingNanos));
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(remainingTimeout);
            byte[] payload = bodyStream.toByteArray();
            if (payload.length > 0 || method == HttpMethod.POST || method == HttpMethod.PUT || method == HttpMethod.PATCH) {
                builder.method(method.name(), HttpRequest.BodyPublishers.ofByteArray(payload));
            } else {
                builder.method(method.name(), HttpRequest.BodyPublishers.noBody());
            }
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                String name = entry.getKey();
                if ("Content-Length".equalsIgnoreCase(name)
                        || "Host".equalsIgnoreCase(name)
                        || "Connection".equalsIgnoreCase(name)
                        || "Expect".equalsIgnoreCase(name)
                        || "Upgrade".equalsIgnoreCase(name)) {
                    continue;
                }
                for (String value : entry.getValue()) {
                    builder.header(name, value);
                }
            }
            try {
                RawResponse raw = receive(httpClient, builder.build(), maxResponseBytes);
                return new BufferedClientHttpResponse(raw);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while waiting for analysis response", ex);
            }
        }
    }

    private static final class BufferedClientHttpResponse implements ClientHttpResponse {
        private final RawResponse raw;
        private final HttpHeaders headers = new HttpHeaders();

        private BufferedClientHttpResponse(RawResponse raw) {
            this.raw = raw;
            for (Map.Entry<String, List<String>> entry : raw.headers().entrySet()) {
                if (entry.getKey() != null && !entry.getKey().startsWith(":")) {
                    headers.put(entry.getKey(), entry.getValue());
                }
            }
        }

        @Override
        public HttpStatusCode getStatusCode() {
            return HttpStatusCode.valueOf(raw.statusCode());
        }

        @Override
        public String getStatusText() {
            return "";
        }

        @Override
        public void close() {}

        @Override
        public InputStream getBody() {
            return new ByteArrayInputStream(raw.body());
        }

        @Override
        public HttpHeaders getHeaders() {
            return headers;
        }
    }

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private int remaining;

        private LimitedBody(int maxBytes) {
            this.remaining = maxBytes;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return delegate.getBody();
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            delegate.onSubscribe(subscription);
        }

        @Override
        public void onNext(List<ByteBuffer> chunks) {
            if (remaining < 0) {
                return;
            }
            for (ByteBuffer chunk : chunks) {
                remaining -= chunk.remaining();
                if (remaining < 0) {
                    delegate.onError(new IOException("Analysis response too large"));
                    subscription.cancel();
                    return;
                }
            }
            delegate.onNext(chunks);
        }

        @Override
        public void onError(Throwable error) {
            if (remaining >= 0) {
                delegate.onError(error);
            }
        }

        @Override
        public void onComplete() {
            if (remaining >= 0) {
                delegate.onComplete();
            }
        }
    }
}
