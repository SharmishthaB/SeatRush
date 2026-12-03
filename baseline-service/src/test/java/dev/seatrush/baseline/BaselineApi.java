package dev.seatrush.baseline;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Test helper: real HTTP calls to the running app, using the JDK's built-in HttpClient. */
class BaselineApi {

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .build();
    private final JsonMapper json;
    private final String baseUrl;

    BaselineApi(int port, JsonMapper json) {
        this.baseUrl = "http://localhost:" + port + "/api/baseline/events/";
        this.json = json;
    }

    List<String> seed(String eventId, int seats) {
        var response = send(HttpRequest.newBuilder(URI.create(baseUrl + eventId + "/seed?seats=" + seats))
                .POST(HttpRequest.BodyPublishers.noBody()));
        return json.readValue(response.body(), json.getTypeFactory().constructCollectionType(List.class, String.class));
    }

    /** Pass null for a header to leave it out. */
    HttpResponse<String> purchase(String eventId, String seatId, String userId, String idempotencyKey) {
        var request = HttpRequest.newBuilder(URI.create(baseUrl + eventId + "/seats/" + seatId + "/purchase"))
                .POST(HttpRequest.BodyPublishers.noBody());
        if (userId != null) request.header("X-User-Id", userId);
        if (idempotencyKey != null) request.header("Idempotency-Key", idempotencyKey);
        return send(request);
    }

    JsonNode stats(String eventId) {
        return json.readTree(send(HttpRequest.newBuilder(URI.create(baseUrl + eventId + "/stats")).GET()).body());
    }

    JsonNode body(HttpResponse<String> response) {
        return json.readTree(response.body());
    }

    private HttpResponse<String> send(HttpRequest.Builder request) {
        try {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException("HTTP call failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during HTTP call", e);
        }
    }
}
