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
Only synthetic tests inject matches and a #238-shaped acknowledgement.
There is no persisted receipt, remote status or data mutation in this
pilot. Work identity uses the SHA-256 of a JSON tuple (source ID as decimal
string, source URL); the tuple is local-only. Before a future transport,
verify canonical tuple encoding with the shared server contract. The local
encrypted selection owner, session epoch, generation and manga identity
must remain current before and after both operations. Cancellation/editing
discards pending responses. No generic Tracker.register, AddTracks,
TrackChapter, bulk backfill, backup, chapter outbox or real API call.

Next step: deployment/staging authorization of #221 and #238, consent UI,
strict response decoding and receipt persistence under the same validated
account/work scope; read-by-link projection for actual status and progress.
Do not display a fixture acknowledgement as a linked work.
