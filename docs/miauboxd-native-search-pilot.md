# Native Miauboxd search pilot

Based on Miauyomi 2.0.6 (7f8418c149f5e93625f2bb02e96df2d418592df4).
The native Komikku v1.14.2 search screen uses numeric TrackSearch objects;
the Miauboxd #221 projection has string record IDs and no cover, personal
status, chapter, score or date fields. The dedicated screen uses the same
Voyager navigation, explicit editable search and selection pattern instead
of inserting fabricated native tracker data.

A local reference remains distinct from a remote link. The new action
inside the existing reference dialog opens a full native search screen.
The coordinator accepts only a bounded specific title or one qualified
AniList/MAL/Kitsu ID, validates returned candidates and their scope, and
requires a selection even for one candidate. Truncated/ambiguous results
are not auto-selected. Existing #235 Android handoff remains available for
search and explicit custom creation; it never implies confirmation.

The transport defaults to unavailable with no network implementation.
Only synthetic tests inject the #240 wire shapes: match_v2, confirm_link_v2
and the bounded read_link_v1 projection. Confirmation sends only the opaque
64-hex receipt and work key; v1 client-assembled selection is never sent.
Receipts remain in memory, bound to the local owner/session/work/edition
scope, are redacted from UI state and require a live expiry (maximum five
minutes). A null, truncated, duplicate, expired or foreign proof cannot
confirm. A transient response permits explicit retry of only the same receipt;
403/409 or stale scope clears it. Even a fixture acknowledgement is not a
persisted remote link, and no status is shown as verified yet. The projection
codec accepts only the server's status/rating/linked receipt count and null
total/dates, never derives chapter progress. Work identity uses the SHA-256 of a JSON tuple (source ID as decimal
string, source URL); the tuple is local-only. Before a future transport,
verify canonical tuple encoding with the shared server contract. The local
encrypted selection owner, session epoch, generation and manga identity
must remain current before and after both operations. Cancellation/editing
discards pending responses. No generic Tracker.register, AddTracks,
TrackChapter, bulk backfill, backup, chapter outbox or real API call.

Tests use synthetic response JSON matching #240, not a running server. The
default transport remains OFF. The next gate is the actual fenced writer and
managed Auth staging, both consent controls, a loopback PG17/PostgREST client
contract test, and a separately reviewed persistent confirmed UUID under a
validated account/work/edition scope (never store the short-lived receipt).
The #240 generation gate still returns 409 without authoritative proof. Do not
display a fixture acknowledgement as a linked work or connect the outbox.
