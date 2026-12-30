# Native Miauboxd add (beta), Android candidate

Requires the paired backend contract **v1**. Do not release or enable until the
server endpoints and the Boxd merge/writer protection have passed disposable
PostgreSQL/PostgREST and physical-device validation.

This candidate does not open Miauboxd during native add. Private lookup with an
existing authorized receipt remains supported. Public search keeps candidates
visible and selected, then Rastrear prepares a single-work authorization.
Personalized creation is a native editable draft with reviewed title, author,
artist, synopsis and genres. Confirmation persists only after explicit
selection/consent and server commit plus a fresh read_link validation and the
existing local binding/catalog outbox. No source URL, cover from a private
source, credential, page, reading dates or external ID on a custom work.

The exact public verification endpoint is POST /functions/v1/miau-catalog
with provider/path=/manga/verify/params containing one canonical decimal ID.
Success requires HTTP 200 and the exact provider/id echo and title. Server
cache verification precedes prepare; it is not a link. Native add RPCs:
miauboxd_miauyomi_prepare_add_v1 and miauboxd_miauyomi_commit_add_v1.
The optional edition_qualifier is 1–80 codepoints on either selection type
only after an explicit refine response; more than five results are never
shown partially. Known exact public ID reuse/creation is a server decision.
Custom distinct creation requires an explicit second choice. Account-level
permission is explained independently, and does not grant anything until
commit; individual consent remains explicit.

Requests are scoped to the existing owner/session generation/work key and
checked on every request and after response. A changed access token requires
re-preparation. An exact authorized retry reuses the same operation UUID and
receipt only if a transient result occurred; no automatic write retry.
Cancel invalidates transient candidates and no receipt goes into saved state.
Server unavailable or conflict does not imply success or switch to another app.

Fixtures: MiauboxdNativeAddTest (strict wire, no commit on prepare, exact
selection, explicit account permission, stale-response cancellation, retry
identity). Existing other tracker flow, user library, gate, offline chapter
queue and backend contract remain unchanged. No production RPC or migration
was exercised by preparing this detached candidate.
