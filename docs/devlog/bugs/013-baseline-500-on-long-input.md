# 013: The baseline returned 500 for input that was too long
- Date: 2026-12-24
- Symptom: found in an audit. A 65-character `Idempotency-Key` or `X-User-Id` returned 500 from the baseline; the inventory service returned 400.
- Root cause: `PurchaseController` didn't check lengths, so MySQL rejected the value for not fitting its `VARCHAR(64)` column.
- Fix: the same `requireLength` checks as `HoldController`, called before the service.
- How we found it: compared the two controllers, then sent 65-character headers to both.
- Prevention: `PurchaseApiIT.tooLongHeadersReturn400`, seen failing before the fix.
- Interview angle: "Validate at the edge. A client mistake should be a 400, not a database error that looks like my crash."
