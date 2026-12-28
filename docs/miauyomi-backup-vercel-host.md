# Vercel host composition candidate (OFF)

`server.miauyomi_backup.vercel_host:app` is a WSGI entry point for the existing
`miauyomi` Vercel project. Mount it as a Python Function only on the exact
metadata routes in `http.py`: GET head and snapshot, POST reserve, commit,
download and recover-upload under `/v2/miauyomi/backups`. Preserve the site's
existing root, static assets, version feed, and all non-gateway routes.
A standalone WSGI app is supplied; final deployment-root packaging and exact
rewrites must be checked against the current deployed site, not replace it.
Do not redirect the Android control client until the route contract is proven.

Server-only configuration (no values in Git or APK):

- MIAUYOMI_BACKUP_ENABLED: absent/off by default. Only literal true in
  Vercel production can enable it.
- MIAUYOMI_BACKUP_DATABASE_URL: dedicated PostgreSQL role DSN; verified TLS
  with trusted CA required (sslmode=verify-full), not service_role or
  general admin. No connection at import or while disabled.
- MIAUYOMI_BACKUP_SUPABASE_URL: trusted Conta Miau HTTPS issuer origin.
- MIAUYOMI_BACKUP_OAUTH_CLIENT_ID: dedicated client UUID; actual claim proof.
- MIAUYOMI_BACKUP_JWKS_JSON: pinned public key set with explicit RS256/ES256
  algorithms and unique kid values. Rotation remains reviewed configuration.
- MIAUYOMI_BACKUP_AWS_BUCKET, MIAUYOMI_BACKUP_AWS_OWNER,
  MIAUYOMI_BACKUP_AWS_REGION: verified existing private Miau bucket,
  expected 12-digit owner account and us-east-2.
- MIAUYOMI_BACKUP_AWS_ROLE_ARN: dedicated same-account role MiauyomiGateway;
  no static access key and no AWS role from the request.
- MIAUYOMI_BACKUP_MAX_COMMITTED: explicit bounded quota. To allow repeatable
  retention use 4 only with the optional configuration below.
- MIAUYOMI_BACKUP_RETENTION_ENABLED: absent/off by default; literal true
  enables retention of three committed revisions only.
- MIAUYOMI_BACKUP_CLEANUP_ROLE_ARN: dedicated same-account role
  MiauyomiBackupCleanup, never the normal signing role.
- MIAUYOMI_BACKUP_CLEANUP_GRACE_SECONDS: approved transfer grace (>=60 seconds).

Vercel injects x-vercel-oidc-token in the Function request context. Authenticate
the Conta Miau user first; the server exchanges the Vercel request JWT with
regional AWS STS, which enforces the exact role trust (team issuer, audience,
project and production environment). Do not trust unverified Vercel claims
or log token, authorization header, signed URL, DSN, credentials or user
payloads. The S3 client uses only the returned temporary credentials,
SigV4 and fixed region; the runtime verifies bucket ownership and versioning.
Project-level private OIDC trust, provider role and direct data-plane access
still need real authorized verification. No use of preview/dev IAM.

The existing requirements-candidate.in enumerates dependencies; package
and lock reviewed exact versions before deploying. No production deployment,
database migration or IAM edit is included. Tests use no external calls:
`python3 -B -m unittest discover -s server/miauyomi_backup/tests -p test_vercel_host.py -v`.

References: https://vercel.com/docs/oidc/aws and
https://vercel.com/docs/oidc/reference .

## Exact-version cleanup (OFF by default)

The separate role is acquired lazily only when the ledger selects a retired
version under its scope/session lock after all grant expirations and grace.
AWS IAM role trust must be identical exact issuer/audience/production project
constraints to the signing role; permissions only s3:DeleteObjectVersion on
the Miauyomi prefix and s3:ListBucketVersions on the existing bucket limited by
s3:prefix= miauyomi-v2/*. No s3:DeleteObject, no wildcard bucket, no access to
Miauboxd objects. Each request lists only the exact immutable key prefix,
filters exact key and VersionId, and follows up to five pages. A complete
authorized listing must confirm absence before reporting success. An
ambiguous marker, failed response, permission failure, exhausted listing
limit or unconfirmed deletion returns false (ledger does not mark purged).
The only deletion call carries exact VersionId and ExpectedBucketOwner.
No lifecycle rule or scheduled worker, no staging cleanup or prior-generation
cleanup in this candidate. Production use requires explicit approval of
deletion policy, separate role, proof of grace, IAM and real S3 behavior.
The adapter is private, not a route; only the existing ledger may authorize
retirement/deletion. No production resources were changed.

## Session fence candidate and OFF preview packaging

After schema.sql and the authoritative auth.sessions table are present, the
separate session_fence.sql candidate provisions two NOLOGIN roles. The runtime
role can execute the helper but cannot access auth.sessions or assume the
definer role. The migration administrator must set the private singleton
oauth_client_id to the verified Miauyomi client. It starts empty and denies.
The helper locks the consented scope then the exact live session, returns a
boolean, uses fixed search_path and qualified objects. Its isolated definer
owns the function and has only the column permissions necessary for the
locks (PostgreSQL requires an UPDATE column privilege for FOR SHARE).
Hosted permission/RLS proof is still required. Do not grant BYPASSRLS,
admin membership, or broad auth writes. No hosted SQL was run. Provision
the dedicated runtime login separately, with reviewed ledger/scope DML and
SET ROLE miauyomi_backup_runtime for transactions, never direct auth DML.

For an OFF preview, reconstruct the existing static site from the verified
deployment unchanged in a private build directory, serve only its static
assets via public output directory. Copy
server/miauyomi_backup/deploy_template/api/miauyomi_backup.py into its root api/
and package the reviewed Python runtime modules. The template defines only
the WSGI entry, not a replacement site or a deployment command. Add the exact
versioned internal rewrites to the existing vercel.json retaining the current
global security headers. Prove actual PATH_INFO preserves the client route;
if platform rewriting does not, keep OFF and do not invent an internal header
or query-string routing bypass. Existing static assets, site index and
release script must preserve original paths/bytes. Preview checks must show
503 disabled for exact gateway routes, 404 for other paths, public static
assets unchanged and no server source or configuration exposed. No deploy or
static site replacement is part of this PR.

The helper locks the singleton config row after scope and before session, checks the configured client under that lock, then checks session expiry against a fresh clock only after acquiring the exact row lock. Administrators must rotate the client only while the gateway is OFF; active verified operations hold the configuration lock until transaction end.
