"""Explicit composition for a disabled-by-default Miauyomi gateway."""
import re

from .http import application
from .plane import MetadataPlane
from .security import DirectS3, JwtVerifier, canonical_uuid, canonical_pilot_owner, report_unavailable


# Only literal classifications are emitted. Never interpolate provider messages,
# arbitrary exception names, request metadata, headers or identifiers.
_AWS_VERSIONING_CODES = frozenset({
    "AccessDenied", "AllAccessDisabled", "AuthorizationHeaderMalformed",
    "ExpiredToken", "InvalidAccessKeyId", "InvalidToken", "NoSuchBucket",
    "PermanentRedirect", "RequestTimeout", "SignatureDoesNotMatch",
    "SlowDown", "InternalError", "ServiceUnavailable", "InvalidRequest",
})
_AWS_VERSIONING_HTTP = frozenset({301, 307, 400, 401, 403, 404, 408, 429, 500, 502, 503, 504})


def _versioning_exception(exc):
    try:
        from botocore import exceptions as errors
        if isinstance(exc, errors.ClientError):
            response = exc.response
            error = response.get("Error", {}) if isinstance(response, dict) else {}
            metadata = response.get("ResponseMetadata", {}) if isinstance(response, dict) else {}
            code = error.get("Code") if isinstance(error, dict) else None
            http = metadata.get("HTTPStatusCode") if isinstance(metadata, dict) else None
            return (
                "aws_response",
                code if type(code) is str and code in _AWS_VERSIONING_CODES else "other",
                str(http) if type(http) is int and http in _AWS_VERSIONING_HTTP else "other",
            )
        for name, detail in (
            ("ParamValidationError", "parameter"),
            ("EndpointResolutionError", "endpoint_resolution"),
            ("ConnectTimeoutError", "connect_timeout"),
            ("ReadTimeoutError", "read_timeout"),
            ("SSLError", "tls"),
            ("ProxyConnectionError", "proxy"),
            ("EndpointConnectionError", "endpoint_connection"),
            ("NoCredentialsError", "credentials"),
            ("PartialCredentialsError", "credentials"),
            ("CredentialRetrievalError", "credentials"),
        ):
            cls = getattr(errors, name, None)
            if isinstance(cls, type) and isinstance(exc, cls):
                return detail, "none", "none"
        if isinstance(exc, errors.BotoCoreError):
            return "sdk_other", "none", "none"
    except Exception:
        # Classification must not replace the original failure or leak data.
        pass
    return "other", "none", "none"


def _report_versioning(detail, code="none", http="none"):
    report_unavailable("s3_versioning")
    try:
        print("miauyomi_backup_s3_versioning detail=" + detail
              + " code=" + code + " http=" + http, flush=True)
    except Exception:
        pass


def _require_versioned_bucket(s3, bucket, expected_owner):
    try:
        response = s3.get_bucket_versioning(Bucket=bucket, ExpectedBucketOwner=expected_owner)
    except Exception as exc:
        _report_versioning(*_versioning_exception(exc))
        raise
    status = response.get("Status") if isinstance(response, dict) else None
    if status == "Enabled":
        return
    if not isinstance(response, dict):
        detail = "malformed_response"
    elif status == "Suspended":
        detail = "status_suspended"
    elif status is None:
        detail = "status_absent"
    else:
        detail = "status_other"
    _report_versioning(detail)
    raise ValueError("Miauyomi requires a versioned S3 bucket")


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
    _require_versioned_bucket(s3, bucket, expected_bucket_owner)
    return application(service, enabled=True)
