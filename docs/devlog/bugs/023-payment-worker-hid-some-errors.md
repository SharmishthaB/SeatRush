# 023: Payment worker hid some errors
- Date: 2026-12-31
- Symptom: an error that `PaymentWorker.handle` doesn't catch, such as MySQL failing while a retry time is saved, left no trace in the log.
- Root cause: the calls were started with `submit`, which stores an error in a `Future` that nobody reads.
- Fix: `PaymentWorker.runOnce` uses `execute`, so Java prints the error.
- How we found it: `/ponytail-audit`. Not seen in practice; the order recovered anyway when its 10s lease ran out.
- Prevention: `PaymentWorkerIT.errorThatEscapesTheHandlerIsPrinted`.
- Interview angle: "submit() swallows exceptions unless you read the Future. I don't need the result, so execute() is right: a failure is at least visible."
