# Native Miauboxd search pilot

The following first section records the original #31 pilot; the **SDK integration candidate** section below describes its current consolidated implementation.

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

## SDK integration candidate

This consolidation includes #29's existing SQLite migration, queue and chapter
completion hooks without rewriting the original PR. The app now uses the
configured Conta Miau OAuth session and publishable key for fixed-origin,
bounded, redirect-free calls to the exact #240 RPCs. The gate
`MIAUYOMI_MIAUBOXD_MONITOR_ENABLED=true` is **OFF by default**; do not set it
for public builds until the #240 server candidate is deployed, verified and
the owner has enabled both consents in Miauboxd. No runtime endpoint is added.

After explicit selection and confirmation, a fresh read proves the server UUID.
The local account lock and database insert verify owner, source, work and
favorite state. The historical queue columns `edition_key` and `consent_epoch`
are local-only work hash and first enrollment generation; neither asserts
remote edition/consent. Server retains its own epochs behind the UUID. A
different existing link or locally suspended UUID is not silently replaced.
Explicit unlink/relink awaits the server lifecycle contract; no old event is
deleted or relinked. A local non-remote reference is not a confirmed link.

The normal reader and explicit manual completion hooks queue the event in the
same local transaction, only for a selected linked work. The persisted
chapter key is SHA-256 over a JSON tuple of decimal source ID as text, work
URL, and chapter URL; only the hash and bounded label go to the server.
WorkManager delivers bounded pending events under a freshly verified owner
session, acknowledges only an exact still-pending event on boolean success,
and preserves retry identity. Revocation/409 suspends the link. No network
call occurs inside the chapter database write transaction; no library scan,
bulk backfill, secrets, telemetry or new endpoint. A physical account test
and hosted consent gate remain required before activation.
