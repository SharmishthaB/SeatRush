# 025: A made-up event could skip the queue
- Date: 2026-12-31
- Symptom: none in use; found before the service was finished. In a test, a buyer with 50 others ahead of them got `ADMITTED` and a valid token at once.
- Root cause: the ticket key is `ticket:{event}:user`. Event `x}:b` with user `c` gives the same key as event `x` with user `b}:c`. Ticket 1 from an empty, made-up queue therefore counted in the real one. Same trap as bug 012: joined fields were ambiguous.
- Fix: `QueueController.check` answers 400 if the event ID contains `}`. The first `}` in a key now always ends the event.
- How we found it: by reading the key format in the plan while preparing Task 3.
- Prevention: `QueueApiIT.ticketFromFakeEventCannotSkipTheQueue`. We ran it with the check switched off and saw the buyer let in.
- Interview angle: "Whenever I join user input into a key, I ask if two different inputs can give the same key. Here they could, and it let someone jump the queue, so I refuse the character that made it ambiguous."
