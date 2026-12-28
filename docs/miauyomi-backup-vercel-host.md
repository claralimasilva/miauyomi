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
- MIAUYOMI_BACKUP_MAX_COMMITTED: explicit bounded quota; this host does not
  yet configure optional retirement or deletion (requires separate role,
  cleanup capability, and verification). Do not activate with a permanently
  exhausting quota.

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
