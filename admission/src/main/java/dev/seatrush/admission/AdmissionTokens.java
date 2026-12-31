package dev.seatrush.admission;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Passes that say "this user may hold seats for this event until then" (decision 027).
 * Format: base64(eventId).base64(userId).expiryMillis.signature. Anyone can read a token, but changing it breaks the signature.
 */
public class AdmissionTokens {

    private static final String ALGORITHM = "HmacSHA256";
    private static final int MIN_SECRET_BYTES = 32; // as long as the signature, so guessing the secret isn't easier

    private final SecretKeySpec key;
    private final Clock clock;

    public AdmissionTokens(String secret, Clock clock) {
        byte[] bytes = secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_SECRET_BYTES) {
            throw new IllegalArgumentException("ADMISSION_SECRET must be at least " + MIN_SECRET_BYTES + " bytes");
        }
        this.key = new SecretKeySpec(bytes, ALGORITHM);
        this.clock = clock;
    }

    public String issue(String eventId, String userId, Instant expiresAt) {
        String content = subject(eventId, userId) + expiresAt.toEpochMilli();
        return content + "." + sign(content);
    }

    /** False for anything that isn't an unexpired token of ours for exactly this event and user. */
    public boolean isValid(String token, String eventId, String userId) {
        if (token == null) return false;
        int lastDot = token.lastIndexOf('.');
        if (lastDot < 0) return false;
        String content = token.substring(0, lastDot);
        if (!sameText(sign(content), token.substring(lastDot + 1))) return false;

        // The signature is ours, so the content has our format.
        String subject = subject(eventId, userId);
        if (!content.startsWith(subject)) return false;
        long expiresAt = Long.parseLong(content.substring(subject.length()));
        return clock.millis() < expiresAt;
    }

    /** Encoding each ID keeps the dots unambiguous, whatever the IDs contain (same trap as bug 012). */
    private static String subject(String eventId, String userId) {
        return base64(eventId.getBytes(StandardCharsets.UTF_8)) + "." + base64(userId.getBytes(StandardCharsets.UTF_8)) + ".";
    }

    private String sign(String content) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM); // a new one per call, because Mac isn't thread-safe
            mac.init(key);
            return base64(mac.doFinal(content.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Every Java runtime must support " + ALGORITHM, e);
        }
    }

    /** Takes the same time wherever the texts differ, so timing doesn't help someone guess a signature. */
    private static boolean sameText(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static String base64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
