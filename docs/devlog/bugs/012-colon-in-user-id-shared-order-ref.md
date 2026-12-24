# 012: Two buyers could get the same order number
- Date: 2026-12-24
- Symptom: found in an audit. User `a` with key `b:X` held a seat; user `a:b` with key `X` then got a 500 for another seat: `Duplicate entry '332a1171-...' for key 'hold.PRIMARY'`.
- Root cause: `HoldService` built `orderRef` from `userId + ":" + key`. Both buyers produce the same text, `a:b:X`, so the same UUID.
- Fix: `HoldService.hold` puts the user ID's length first: `1:a:b:X` and `3:a:b:X` differ.
- How we found it: looked for two different inputs that join to the same text, then sent them to the running service.
- Prevention: `HoldApiIT.colonInUserIdNeverSharesOrderRef`, seen failing before the fix.
- Interview angle: "Joining fields with a separator is only safe if the separator can't appear in the fields. A length prefix removes the ambiguity."
