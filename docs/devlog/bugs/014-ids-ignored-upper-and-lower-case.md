# 014: IDs that differ only in upper and lower case were treated as the same
- Date: 2026-12-24
- Symptom: found in an audit. In the baseline, `Alice` bought 4 seats and then `alice` got 409 `LIMIT_EXCEEDED`. In inventory, keys `Key-X` and `key-X` clashed with a 422.
- Root cause: MySQL's default collation (its text comparison rule), `utf8mb4_0900_ai_ci`, ignores case and accents. Java and Redis compare exactly, so the stores disagreed.
- Fix: `V2__case_sensitive_ids.sql` in both services converts the tables to `utf8mb4_0900_bin`. A new migration, because Flyway rejects edits to one that has already run.
- How we found it: checked how each store compares IDs, then sent pairs that differ only in case.
- Prevention: `PurchaseApiIT.userIdsDifferingOnlyInCaseHaveSeparateLimits` and `HoldApiIT.keysDifferingOnlyInCaseAreDifferentKeys`, both seen failing before the fix. The migration also ran on the local database with 1,665 existing holds.
- Interview angle: "MySQL ignores case by default, but Java and Redis don't. IDs should be compared byte for byte, so I set a binary collation."
