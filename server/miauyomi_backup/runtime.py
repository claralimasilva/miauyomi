"""Explicit composition for a disabled-by-default Miauyomi gateway."""
import re

from .http import application
from .plane import MetadataPlane
from .security import DirectS3, JwtVerifier, canonical_uuid, canonical_pilot_owner, report_unavailable


def lock_conta_miau_session(cursor, session):
    # Lock the authoritative OAuth session in the same DB transaction as CAS.
    # SHARE conflicts with both expiry updates and deletion/revocation.
    cursor.execute(
        "select miauyomi_backup_v2.lock_live_session(%s::uuid,%s::uuid,%s::uuid)",
        (session.session_id, session.owner, session.client_id),
    )
    result = cursor.fetchone()
    return result is not None and result[0] is True


def create_gateway(
    *, enabled=False, connect=None, jwt_module=None, signing_keys=None,
    supabase_url=None, oauth_client_id=None, pilot_owner=None, s3=None, bucket=None, region=None,
    expected_bucket_owner=None, max_committed=None, retain_latest=None,
    cleanup_version=None, cleanup_grace_seconds=None,
):
    """Use the host's dedicated DB connection and temporary-credential S3 client."""
    if enabled is not True:
        return application()

    if (
        not callable(connect) or jwt_module is None or s3 is None
        or not re.fullmatch(r"https://[a-z0-9-]+\.supabase\.co", supabase_url or "")
        or not re.fullmatch(r"[a-z0-9][a-z0-9-]{1,61}[a-z0-9]", bucket or "")
        or not re.fullmatch(r"[a-z]{2}(?:-[a-z]+)+-[1-9][0-9]*", region or "")
        or not re.fullmatch(r"[0-9]{12}", expected_bucket_owner or "")
    ):
        raise ValueError("incomplete Miauyomi gateway configuration")
    client_id = canonical_uuid(oauth_client_id)
    owner = canonical_pilot_owner(pilot_owner)
    verifier = JwtVerifier(
        jwt_module, signing_keys, supabase_url + "/auth/v1", "authenticated", client_id,
        pilot_owner=owner,
    )
    storage = DirectS3(
        s3, bucket, f"https://{bucket}.s3.{region}.amazonaws.com",
        expected_owner=expected_bucket_owner,
    )
    service = MetadataPlane(
        connect, verifier, lock_conta_miau_session, storage, client_id,
        max_committed=max_committed, retain_latest=retain_latest,
        cleanup_version=cleanup_version, cleanup_grace_seconds=cleanup_grace_seconds,
    )
    try:
        versioning = s3.get_bucket_versioning(Bucket=bucket, ExpectedBucketOwner=expected_bucket_owner)
        if versioning.get("Status") != "Enabled":
            raise ValueError("Miauyomi requires a versioned S3 bucket")
    except Exception:
        report_unavailable("s3_versioning")
        raise
    return application(service, enabled=True)
