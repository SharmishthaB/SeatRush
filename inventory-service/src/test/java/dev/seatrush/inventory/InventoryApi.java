package dev.seatrush.inventory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;

import dev.seatrush.admission.AdmissionTokens;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Test helper: real HTTP calls to the running app, using the JDK's built-in HttpClient. */
class InventoryApi {

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .build();
    private final JsonMapper json;
    private final AdmissionTokens tokens;
    private final String baseUrl;

    InventoryApi(int port, JsonMapper json, AdmissionTokens tokens) {
        this.baseUrl = "http://localhost:" + port + "/api/inventory/events/";
        this.json = json;
        this.tokens = tokens;
    }

    List<String> seed(String eventId, int seats) {
        var response = send(HttpRequest.newBuilder(URI.create(baseUrl + eventId + "/seed?seats=" + seats))
                .POST(HttpRequest.BodyPublishers.noBody()));
        return json.readValue(response.body(), json.getTypeFactory().constructCollectionType(List.class, String.class));
    }

    /** Holds as an admitted buyer. Pass null for a header to leave it out. */
    HttpResponse<String> hold(String eventId, String seatId, String userId, String idempotencyKey) {
        String token = userId == null ? null : tokens.issue(eventId, userId, Instant.now().plusSeconds(60));
        return holdWithToken(eventId, seatId, userId, idempotencyKey, token);
    }

    HttpResponse<String> holdWithToken(String eventId, String seatId, String userId, String idempotencyKey, String token) {
        var request = HttpRequest.newBuilder(URI.create(baseUrl + eventId + "/seats/" + seatId + "/hold"))
                .POST(HttpRequest.BodyPublishers.noBody());
        if (userId != null) request.header("X-User-Id", userId);
        if (idempotencyKey != null) request.header("Idempotency-Key", idempotencyKey);
        if (token != null) request.header("X-Admission-Token", token);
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
