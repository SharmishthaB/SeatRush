# 003: Concurrency test failed with ConnectException at 1000 simultaneous requests

- Date: 2026-12-03
- Symptom: `PurchaseConcurrencyIT.thousandBuyersHundredSeatsZeroOversell` errored with `java.util.concurrent.ExecutionException: java.lang.IllegalStateException: HTTP call failed`, caused by `java.net.ConnectException` / `java.nio.channels.ClosedChannelException`. No HTTP status came back.
- Root cause: Suspected, not proven: all 1000 virtual threads opened a new TCP connection at the same instant. Tomcat's accept queue (`server.tomcat.accept-count`, default 100) overflowed, and Windows refuses overflow connections outright (Linux usually drops the SYN and the client retries). Evidence: the error is client-side connect failure, not an HTTP error, and capping in-flight requests made it pass.
- Fix: `PurchaseConcurrencyIT.runConcurrently` now uses a `Semaphore` capping 200 requests in flight (`MAX_IN_FLIGHT`). All 1000 buyers still run, with heavy row-lock contention on 100 seats. Rejected: raising `accept-count` in `application.yml`, because that changes production config to make a test pass.
- How we found it: Read the failsafe report stack trace; the cause chain was `ConnectException` from `HttpClient.send`, so the request never reached the app.
- Prevention: The cap and its reason are documented in the test. The test still asserts every response is 200, 409 or 503, so a server-side problem would still fail it.
- Interview angle: "My first concurrency test was really testing the OS's TCP accept queue, not my locking. I separated the two by capping client concurrency, which still keeps the database contended, and I left server config alone. Load-generator limits belong in the load test (k6, Task 4), not in a correctness test."
