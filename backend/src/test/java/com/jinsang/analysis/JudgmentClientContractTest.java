package com.jinsang.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class JudgmentClientContractTest {
    @Test
    void acceptsTheExactLimit() throws Exception {
        assertEquals(BoundedHttpRequestFactory.MAX_RESPONSE_BYTES,
                receive(BoundedHttpRequestFactory.MAX_RESPONSE_BYTES, false, 5).length);
    }

    @Test
    void rejectsOversizedChunksBeforeTheProviderClosesTheStream() {
        var failure = assertThrows(IOException.class,
                () -> receive(BoundedHttpRequestFactory.MAX_RESPONSE_BYTES + 1, true, 5));
        assertFalse(failure instanceof HttpTimeoutException);
    }

    @Test
    void timeoutIncludesTheBodyAfterHeadersArrive() {
        assertThrows(HttpTimeoutException.class, () -> receive(1, true, 2));
    }

    private byte[] receive(int bytes, boolean stall, int seconds) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 0);
                var body = exchange.getResponseBody();
                body.write(new byte[bytes]);
                body.flush();
                started.countDown();
                if (stall) release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try {
            var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(seconds)).build();
            return BoundedHttpRequestFactory.receive(
                    HttpClient.newHttpClient(), request, BoundedHttpRequestFactory.MAX_RESPONSE_BYTES).body();
        } finally {
            release.countDown();
            server.stop(0);
            assertEquals(0L, started.getCount());
        }
    }
}
