package dev.seatrush.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Against a small real HTTP server from the JDK, so timeouts and status codes are real. */
class PaymentClientTest {

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private PaymentClient client;
    private volatile int status = 200;
    private volatile String body = "{\"orderRef\":\"o1\",\"status\":\"AUTHORIZED\"}";
    private volatile Duration delay = Duration.ZERO;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] bytes = body.getBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        client = new PaymentClient(RestClient.builder(), "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void sendsPostAndReadsStatus() {
        assertThat(client.authorize("o1")).isEqualTo(PaymentStatus.AUTHORIZED);
        client.capture("o1");
        client.cancel("o1");
        assertThat(requests).containsExactly(
                "POST /api/payments/o1/authorize", "POST /api/payments/o1/capture", "POST /api/payments/o1/cancel");
    }

    @Test
    void conflictIsConflict() {
        status = 409;
        assertThatThrownBy(() -> client.capture("o1")).isInstanceOf(HttpClientErrorException.Conflict.class);
    }

    @Test
    void replyWithoutStatusIsAFailure() {
        body = "{}";
        assertThatThrownBy(() -> client.authorize("o1")).isInstanceOf(RestClientException.class);
    }

    /** A longer call could still be running when another worker may take the order. */
    @Test
    void slowReplyTimesOutWithinTheLease() {
        delay = OrderStore.LEASE.plusSeconds(5);
        long start = System.nanoTime();
        assertThatThrownBy(() -> client.authorize("o1")).isInstanceOf(RestClientException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(OrderStore.LEASE);
    }
}
