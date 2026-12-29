package dev.seatrush.booking;

import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * HTTP calls to payment-service. The order number in the path is the idempotency key, so every call can be repeated.
 * A refusal (409) throws HttpClientErrorException.Conflict; no reply or a server error throws another RestClientException.
 */
@Component
class PaymentClient {

    private record Reply(PaymentStatus status) {}

    private final RestClient http;

    PaymentClient(RestClient.Builder builder, @Value("${seatrush.payment.base-url}") String baseUrl) {
        // Both together must stay below OrderStore.LEASE, or a second worker could start the same call.
        var requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(1))
                .build());
        requests.setReadTimeout(Duration.ofSeconds(3));
        this.http = builder.baseUrl(baseUrl).requestFactory(requests).build();
    }

    PaymentStatus authorize(String orderRef) {
        return post(orderRef, "authorize");
    }

    PaymentStatus capture(String orderRef) {
        return post(orderRef, "capture");
    }

    PaymentStatus cancel(String orderRef) {
        return post(orderRef, "cancel");
    }

    private PaymentStatus post(String orderRef, String action) {
        Reply reply = http.post().uri("/api/payments/{orderRef}/{action}", orderRef, action).retrieve().body(Reply.class);
        if (reply == null || reply.status() == null) {
            throw new RestClientException("payment-service sent no status for " + action + " " + orderRef);
        }
        return reply.status();
    }
}
