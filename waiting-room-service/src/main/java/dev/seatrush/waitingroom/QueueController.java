package dev.seatrush.waitingroom;

import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import dev.seatrush.admission.AdmissionTokens;
import dev.seatrush.admission.RateLimiter;
import jakarta.servlet.http.HttpServletRequest;

@RestController
@RequestMapping("/api/queue/events/{eventId}")
class QueueController {

    private static final int RETRY_AFTER_SECONDS = 2;

    private final WaitingRoom waitingRoom;
    private final AdmissionTokens tokens;
    private final RateLimiter rateLimiter;
    private final int limitPerIp;

    QueueController(WaitingRoom waitingRoom, AdmissionTokens tokens, RateLimiter rateLimiter,
                    @Value("${seatrush.rate-limit.per-ip}") int limitPerIp) {
        this.waitingRoom = waitingRoom;
        this.tokens = tokens;
        this.rateLimiter = rateLimiter;
        this.limitPerIp = limitPerIp;
    }

    @PostMapping("/join")
    Map<String, Object> join(@PathVariable String eventId, @RequestHeader("X-User-Id") String userId,
                             HttpServletRequest request) {
        check(eventId, userId, request);
        return answer(eventId, userId, waitingRoom.join(eventId, userId));
    }

    @GetMapping("/status")
    ResponseEntity<Map<String, Object>> status(@PathVariable String eventId, @RequestHeader("X-User-Id") String userId,
                                               HttpServletRequest request) {
        check(eventId, userId, request);
        return waitingRoom.status(eventId, userId)
                .map(place -> ResponseEntity.ok(answer(eventId, userId, place)))
                .orElseGet(() -> ResponseEntity.status(404).body(Map.of("error", "NOT_IN_QUEUE")));
    }

    /** Limited by IP, because anyone can make up user IDs. X-Forwarded-For is ignored for the same reason (decision 028). */
    private void check(String eventId, String userId, HttpServletRequest request) {
        rateLimiter.check("queue", request.getRemoteAddr(), limitPerIp);
        requireLength("eventId", eventId, 36);
        requireLength("X-User-Id", userId, 64);
        // The Redis key is ticket:{event}:user. With a } in the event, a ticket for a made-up event could fit a real one (bug 025).
        if (eventId.contains("}")) throw new IllegalArgumentException("eventId must not contain }");
    }

    private Map<String, Object> answer(String eventId, String userId, Place place) {
        if (!place.admitted()) {
            return Map.of("status", "WAITING", "position", place.position(), "retryAfterSeconds", RETRY_AFTER_SECONDS);
        }
        return Map.of("status", "ADMITTED", "token", tokens.issue(eventId, userId, place.ticketExpiresAt()),
                "expiresAt", place.ticketExpiresAt().toString());
    }

    /** IllegalArgumentException is mapped to 400 by ApiErrors. */
    private static void requireLength(String name, String value, int max) {
        if (value.isBlank() || value.length() > max) {
            throw new IllegalArgumentException(name + " must be 1 to " + max + " characters");
        }
    }
}
