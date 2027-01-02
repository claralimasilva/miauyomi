"""Explicitly injected JWT verifier and direct S3 data-plane signing ports.

Nothing connects to AWS, JWKS, Supabase or a local credential chain on import.
Callers must supply reviewed implementations/configuration; the app is OFF.
"""
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
import base64
import re
from urllib.parse import parse_qs, unquote, urlsplit
from uuid import UUID


# Outcome-only diagnostics: never interpolate exceptions, request data or provider values.
_DIAGNOSTIC_STAGES = frozenset({
    "host_config", "host_oidc", "host_dependencies", "host_jwks", "host_jwt",
    "host_sts", "host_s3_client", "host_compose", "s3_versioning",
    "db_connect_tls", "db_role", "db_scope", "db_session_fence",
    "db_clock", "db_transaction", "http_operation",
})


def report_unavailable(stage):
    if stage not in _DIAGNOSTIC_STAGES:
        return
    try:
        print("miauyomi_backup_failure stage=" + stage, flush=True)
    except Exception:
        # Diagnostic I/O must never change the service outcome.
        pass


class Denied(Exception):
    pass


class Conflict(Exception):
    pass


class TooLarge(Exception):
    pass


def canonical_uuid(value):
    if type(value) is not str or str(UUID(value)) != value:
        raise ValueError("invalid UUID")
    return value


def canonical_pilot_owner(value):
    owner = canonical_uuid(value)
    if owner == "00000000-0000-0000-0000-000000000000":
        raise ValueError("invalid pilot owner")
    return owner


def opaque_version(value):
    # S3 version IDs are opaque (not UUIDs). Never treat an unversioned/null
    # response as an immutable version; SDK encodes the value for requests.
    if (
        type(value) is not str or not value or value == "null"
        or len(value.encode("utf-8")) > 1024
        or any(ord(ch) < 32 or 127 <= ord(ch) <= 159 for ch in value)
    ):
        raise ValueError("invalid object version")
    return value


@dataclass(frozen=True)
class VerifiedSession:
    owner: str
    session_id: str
    client_id: str
    expires_at: int


class JwtVerifier:
    """PyJWT-style verifier with server-pinned key map (no network discovery).

    The deployment must separately prove issuer/audience/client_id claims,
    trusted key rotation, algorithm, live session fence and consent operation.
    Test doubles never substitute for that integration.
    """

    def __init__(self, jwt_module, keys, issuer, audience, client_id, *, pilot_owner=None):
        if urlsplit(issuer).scheme != "https" or not audience or not client_id or not keys:
            raise ValueError("incomplete JWT configuration")
        self.jwt = jwt_module
        # Each key is (explicitly permitted algorithm, verified public key).
        self.keys = dict(keys)
        self.issuer = issuer
        self.audience = audience
        self.client_id = client_id
        # Pure fixture verifiers may omit it; enabled gateway composition may not.
        self.pilot_owner = canonical_pilot_owner(pilot_owner) if pilot_owner is not None else None

    def verify(self, token):
        if type(token) is not str or len(token) > 8192 or token.count(".") != 2:
            raise Denied()
        try:
            # Header is untrusted: use only kid to select a preconfigured key.
            header = self.jwt.get_unverified_header(token)
            algorithm, key = self.keys[header["kid"]]
            if algorithm not in ("RS256", "ES256") or header.get("alg") != algorithm:
                raise Denied()
            if any(field in header for field in ("jku", "x5u", "jwk", "crit")):
                raise Denied()
            claims = self.jwt.decode(
                token, key=key, algorithms=[algorithm],
                issuer=self.issuer, audience=self.audience,
                options={"require": ["exp", "iat", "iss", "aud", "sub", "session_id", "client_id"]},
            )
            if (
                claims.get("client_id") != self.client_id or type(claims.get("exp")) is not int
                or claims.get("is_anonymous", False) is not False
            ):
                raise Denied()
            owner = canonical_uuid(claims["sub"])
            if self.pilot_owner is not None and owner != self.pilot_owner:
                raise Denied()
            return VerifiedSession(
                owner,
                canonical_uuid(claims["session_id"]),
                self.client_id,
                claims["exp"],
            )
        except (ValueError, KeyError, TypeError, AttributeError, self.jwt.exceptions.InvalidTokenError):
            raise Denied() from None


class DirectS3:
    """Injected boto3-compatible S3 client, dedicated bucket and exact origin.

    Presign a conditional PUT; no upload bytes pass through metadata HTTP.
    Actual AWS IAM, signing headers, versioning, checksum and late writes
    require an approved disposable staging proof before enabling.
    """

    def __init__(self, client, bucket, origin, *, expected_owner=None):
        parsed = urlsplit(origin)
        if (
            parsed.scheme != "https" or not parsed.hostname
            or parsed.username or parsed.password or parsed.path or parsed.query or parsed.fragment
            or parsed.netloc != parsed.hostname or not bucket
        ):
            raise ValueError("invalid S3 origin")
        self.client = client
        self.bucket = bucket
        self.origin = origin
        self.owner_parameters = {"ExpectedBucketOwner": expected_owner} if expected_owner else {}

    @staticmethod
    def digest_header(digest):
        return base64.b64encode(bytes.fromhex(digest)).decode("ascii")

    def _check_url(self, url, key, method, extra_signed, ttl, deadline, version=None):
        parsed = urlsplit(url)
        query = parse_qs(parsed.query, keep_blank_values=True)
        signed = query.get("X-Amz-SignedHeaders", [])
        # Reject duplicate query params; ensure all policy headers are signed.
        try:
            signed_at = datetime.strptime(query["X-Amz-Date"][0], "%Y%m%dT%H%M%SZ").replace(tzinfo=timezone.utc)
        except (ValueError, KeyError, IndexError):
            raise Conflict("invalid signature date") from None
        valid_until = signed_at + timedelta(seconds=ttl)
        if (
            valid_until > deadline
            or parsed.scheme + "://" + parsed.netloc != self.origin
            or unquote(parsed.path) != "/" + key or parsed.fragment
            or any(len(values) != 1 for values in query.values())
            or query.get("X-Amz-Algorithm") != ["AWS4-HMAC-SHA256"]
            or not query.get("X-Amz-Signature")
            or query.get("X-Amz-Expires") != [str(ttl)]
            or len(signed) != 1 or not ({"host"} | extra_signed) <= set(signed[0].split(";"))
            or (method == "GET" and query.get("versionId") != [version])
            or (method == "PUT" and "versionId" in query)
        ):
            raise Conflict("unverified presign")
        return valid_until

    def put_grant(self, key, size, digest, ttl, deadline):
        if type(ttl) is not int or not 1 <= ttl <= 120:
            raise ValueError("invalid grant TTL")
        checksum = self.digest_header(digest)
        headers = {
            "Content-Type": "application/gzip",
            "Content-Length": str(size),
            "If-None-Match": "*",
            "x-amz-checksum-sha256": checksum,
        }
        url = self.client.generate_presigned_url(
            "put_object",
            Params={
                "Bucket": self.bucket, "Key": key, "ContentLength": size,
                "ContentType": headers["Content-Type"], "IfNoneMatch": "*",
                "ChecksumSHA256": checksum,
            },
            ExpiresIn=ttl, HttpMethod="PUT",
        )
        expires = self._check_url(url, key, "PUT", {name.lower() for name in headers}, ttl, deadline)
        return {"method": "PUT", "url": url, "headers": headers, "ttlSeconds": ttl,
                "expiresAt": expires.isoformat()}

    def get_grant(self, key, version, ttl, deadline):
        if type(ttl) is not int or not 1 <= ttl <= 60:
            raise ValueError("invalid grant TTL")
        opaque_version(version)
        url = self.client.generate_presigned_url(
            "get_object", Params={"Bucket": self.bucket, "Key": key, "VersionId": version},
            ExpiresIn=ttl, HttpMethod="GET",
        )
        expires = self._check_url(url, key, "GET", set(), ttl, deadline, version)
        return {"method": "GET", "url": url, "headers": {}, "ttlSeconds": ttl,
                "expiresAt": expires.isoformat()}

    def recover_version(self, key, size, digest):
        # Lost PUT response: only inspect this authorized unique staging key.
        # Commit still reads and validates the recovered exact immutable version.
        response = self.client.head_object(
            Bucket=self.bucket, Key=key, ChecksumMode="ENABLED", **self.owner_parameters,
        )
        if (response.get("ContentLength") != size
                or response.get("ChecksumSHA256") != self.digest_header(digest)):
            raise Conflict("staged metadata mismatch")
        return opaque_version(response.get("VersionId"))

    def read_version(self, key, version, size, digest):
        opaque_version(version)
        response = self.client.get_object(
            Bucket=self.bucket, Key=key, VersionId=version, ChecksumMode="ENABLED",
            **self.owner_parameters,
        )
        stream = response["Body"]
        try:
            if (
                response.get("VersionId") != version
                or response.get("ContentLength") != size
                or response.get("ChecksumSHA256") != self.digest_header(digest)
            ):
                raise Conflict("version metadata mismatch")
            result = bytearray()
            while len(result) <= size:
                part = stream.read(min(64 * 1024, size + 1 - len(result)))
                if not part:
                    break
                result.extend(part)
                if len(result) > size:
                    raise Conflict("object too large")
            if len(result) != size:
                raise Conflict("object incomplete")
            return bytes(result)
        finally:
            stream.close()
