# 011: A frozen Redis made buyers wait 60 seconds
- Date: 2026-12-24
- Symptom: with Redis paused or stopped, a hold took 60 seconds and returned 500. Log: `RedisCommandTimeoutException: Command timed out after 1 minute(s)`.
- Root cause: no Redis timeout was set, so the client's 60-second default applied. Spring reports it as `QueryTimeoutException`, which `ApiErrors` didn't map, so it became a 500.
- Fix: `spring.data.redis.timeout: 2s` in `application.yml`, and `QueryTimeoutException` mapped to 503 in `ApiErrors.unavailable`. After the fix, the same experiment returned 503 in 2.03s.
- How we found it: paused and stopped the Redis container on the running stack and timed a request.
- Prevention: `HoldApiIT.frozenRedisReturns503Quickly` pauses the real Redis test container; seen failing before the fix (63s, status 500).
- Interview angle: "Every network call needs a timeout I chose. The default was a minute, which in a flash sale means thousands of stuck requests. Now it fails in 2 seconds with a 503, so clients can retry."
