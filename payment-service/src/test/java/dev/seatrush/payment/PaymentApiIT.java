package dev.seatrush.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "seatrush.payment.latency-ms=1200")
class PaymentApiIT {

    @LocalServerPort int port;
    @Autowired Payments payments;
    private final HttpClient http = HttpClient.newHttpClient();
    private final String orderRef = UUID.randomUUID().toString();

    private HttpResponse<String> post(String path, Duration timeout) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/payments/" + path))
                .timeout(timeout)
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path) throws Exception {
        return post(path, Duration.ofSeconds(10));
    }

    @Test
    void authorizeThenCapture() throws Exception {
        var authorized = post(orderRef + "/authorize");
        assertThat(authorized.statusCode()).as(authorized.body()).isEqualTo(200);
        assertThat(authorized.body()).contains("\"orderRef\":\"" + orderRef + "\"", "\"status\":\"AUTHORIZED\"");

        var captured = post(orderRef + "/capture");
        assertThat(captured.statusCode()).isEqualTo(200);
        assertThat(captured.body()).contains("\"status\":\"CAPTURED\"");
    }

    @Test
    void captureUnknownIs409() throws Exception {
        var res = post(orderRef + "/capture");
        assertThat(res.statusCode()).isEqualTo(409);
        assertThat(res.body()).isEqualTo("{\"error\":\"INVALID_STATE\"}");
    }

    @Test
    void badOrderRefIs400() throws Exception {
        assertThat(post("x".repeat(37) + "/authorize").statusCode()).isEqualTo(400);
        assertThat(post("%20/authorize").statusCode()).isEqualTo(400);
    }

    /** The mock must be able to produce a lost reply: the caller times out, but the payment happened. */
    @Test
    void callerTimeoutStillAuthorizes() {
        assertThatThrownBy(() -> post(orderRef + "/authorize", Duration.ofMillis(800)))
                .isInstanceOf(HttpTimeoutException.class);

        assertThat(payments.capture(orderRef)).isEqualTo(PaymentStatus.CAPTURED); // only works if it was authorized
    }
}
