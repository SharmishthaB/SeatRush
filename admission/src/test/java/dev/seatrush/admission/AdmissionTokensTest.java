package dev.seatrush.admission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class AdmissionTokensTest {

    private static final String SECRET = "test-secret-that-is-32-bytes-long";
    private static final Instant NOW = Instant.parse("2026-12-31T10:00:00Z");
    private static final Instant EXPIRY = NOW.plus(Duration.ofMinutes(5));

    private final AdmissionTokens tokens = tokensAt(NOW, SECRET);
    private final String token = tokens.issue("event-1", "alice", EXPIRY);

    private static AdmissionTokens tokensAt(Instant time, String secret) {
        return new AdmissionTokens(secret, Clock.fixed(time, ZoneOffset.UTC));
    }

    private static String base64(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void issuedTokenIsValid() {
        assertThat(tokens.isValid(token, "event-1", "alice")).isTrue();
    }

    /** Part 0 = event, 1 = user, 2 = expiry, 3 = signature. The caller asks for exactly what the changed token says. */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3})
    void changedPartIsInvalid(int part) {
        String[] parts = token.split("\\.");
        parts[part] = switch (part) {
            case 0 -> base64("event-2");
            case 1 -> base64("mallory");
            case 2 -> String.valueOf(EXPIRY.plusSeconds(3600).toEpochMilli());
            default -> base64("not the signature");
        };
        String event = part == 0 ? "event-2" : "event-1";
        String user = part == 1 ? "mallory" : "alice";
        assertThat(tokens.isValid(String.join(".", parts), event, user)).isFalse();
    }

    @Test
    void tokenForOtherUserOrEventIsInvalid() {
        assertThat(tokens.isValid(token, "event-1", "bob")).isFalse();
        assertThat(tokens.isValid(token, "event-2", "alice")).isFalse();
    }

    @Test
    void tokenFromOtherSecretIsInvalid() {
        String forged = tokensAt(NOW, "another-secret-that-is-32-bytes-long").issue("event-1", "alice", EXPIRY);
        assertThat(tokens.isValid(forged, "event-1", "alice")).isFalse();
    }

    @Test
    void expiredTokenIsInvalid() {
        assertThat(tokensAt(EXPIRY.minusMillis(1), SECRET).isValid(token, "event-1", "alice")).isTrue();
        assertThat(tokensAt(EXPIRY, SECRET).isValid(token, "event-1", "alice")).isFalse();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", ".", "...", "a.b.c", "a.b.c.d.e", "%%.%%.x.%%"})
    void brokenTextIsInvalid(String broken) {
        assertThat(tokens.isValid(broken, "event-1", "alice")).isFalse();
    }

    /** Joined without encoding, both pairs would read "e.1.a.b:c" (same trap as bug 012). */
    @Test
    void separatorsInIdsAreSafe() {
        String dotted = tokens.issue("e.1", "a.b:c", EXPIRY);
        assertThat(tokens.isValid(dotted, "e.1", "a.b:c")).isTrue();
        assertThat(tokens.isValid(dotted, "e", "1.a.b:c")).isFalse();
    }

    @Test
    void shortSecretIsRefused() {
        String secret = "x".repeat(31);
        assertThatThrownBy(() -> tokensAt(NOW, secret))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ADMISSION_SECRET")
                .hasMessageNotContaining(secret);
        assertThatThrownBy(() -> tokensAt(NOW, null)).isInstanceOf(IllegalArgumentException.class);
    }

    /** Fixes the format: k6 signs tokens too (loadtest/token.js). The signature was computed with openssl, not with this class. */
    @Test
    void formatIsStable() {
        assertThat(token).isEqualTo("ZXZlbnQtMQ.YWxpY2U.1798711500000.Y5LRLHzwSvBMpf-poEyBzAe3rfNDU9mleDEs8qzpJuc");
    }
}
