package dev.seatrush.waitingroom;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

/** Calls the queue over real HTTP. */
record QueueApi(int port) {

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    HttpResponse<String> join(String eventId, String userId) {
        return send("POST", eventId, "join", "X-User-Id", userId);
    }

    HttpResponse<String> status(String eventId, String userId) {
        return send("GET", eventId, "status", "X-User-Id", userId);
    }

    HttpResponse<String> send(String method, String eventId, String action, String... headers) {
        String event = URLEncoder.encode(eventId, StandardCharsets.UTF_8);
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/queue/events/" + event + "/" + action))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (headers.length > 0) request.headers(headers);
        try {
            return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
