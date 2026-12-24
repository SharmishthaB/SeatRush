# 006: Idempotent retry returned a different expiresAt than the first response
- Date: 2026-12-07
- Symptom: `HoldApiIT.retrySameKeyReturnsSameHold` failed: first response `"expiresAt":"2026-12-07T10:05:51.273618200Z"`, retry `"expiresAt":"2026-12-07T10:05:51.274Z"`.
- Root cause: `HoldService.hold` built the response from an in-memory `Instant.now()` (microsecond precision on this JDK), but the `hold.expires_at` column is `TIMESTAMP(3)` (milliseconds). The retry reads the stored value, so the two answers differed. Idempotency means a retry gets the same answer, so this was a real contract bug, not test noise.
- Fix: `HoldService.hold` truncates `now` to milliseconds (`Instant.now().truncatedTo(ChronoUnit.MILLIS)`) before creating the `Hold`, so memory and database hold the same value.
- How we found it: the test compared the full JSON bodies; the diff showed only the fractional seconds differed.
- Prevention: `retrySameKeyReturnsSameHold` compares the whole response body, so any field that drifts between first call and replay fails it.
- Interview angle: "My idempotent replay returned a timestamp with different precision than the first call, because Java's clock has microseconds and my column stores milliseconds. I truncate to the column's precision before saving, and the test compares whole response bodies."
