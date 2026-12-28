"""Vercel WSGI composition; OFF by default; no import-time provider calls."""
import json
import os
import re
from datetime import datetime, timezone, timedelta
from tempfile import NamedTemporaryFile

from .http import PREFIX, SNAPSHOT, application
from .runtime import create_gateway
from .cleanup import ExactVersionCleanup
from .security import JwtVerifier, Denied, canonical_uuid, canonical_pilot_owner, report_unavailable

def allowed(env):
    method, path = env.get("REQUEST_METHOD"), env.get("PATH_INFO", "")
    if (method, path) in (("GET", PREFIX + "/head"), ("POST", PREFIX + "/reserve")):
        return True
    match = SNAPSHOT.fullmatch(path)
    if not match:
        return False
    try:
        canonical_uuid(match[1])
    except ValueError:
        return False
    return (method == "GET" and match[2] is None) or (
        method == "POST" and match[2] in ("commit", "download", "recover-upload")
    )

def reply(start, status, error):
    body = json.dumps({"error": error}, separators=(",", ":")).encode()
    start(status, [("Content-Type", "application/json"),
                   ("Content-Length", str(len(body))), ("Cache-Control", "no-store")])
    return [body]

def dependencies():
    import boto3
    import jwt
    import psycopg2
    from botocore import UNSIGNED
    from botocore.config import Config
    return boto3, jwt, psycopg2, UNSIGNED, Config

def public_keys(jwt, raw):
    parsed = json.loads(raw)
    if type(parsed) is not dict or set(parsed) != {"keys"} or type(parsed["keys"]) is not list:
        raise ValueError("invalid key set")
    result = {}
    for item in parsed["keys"]:
        kid, alg = item["kid"], item["alg"]
        if (not isinstance(kid, str) or not kid or kid in result
            or (alg, item.get("kty")) not in (("RS256", "RSA"), ("ES256", "EC"))
            or any(field in item for field in ("d", "p", "q", "dp", "dq", "qi", "oth", "k"))
            or item.get("use", "sig") != "sig"):
            raise ValueError("invalid public signing key")
        result[kid] = (alg, jwt.PyJWK.from_dict(item, algorithm=alg).key)
    if not result:
        raise ValueError("missing public keys")
    return result

def config(settings):
    names = ("DATABASE_URL", "DATABASE_CA_PEM", "SUPABASE_URL", "OAUTH_CLIENT_ID", "JWKS_JSON", "PILOT_OWNER",
             "AWS_BUCKET", "AWS_OWNER", "AWS_REGION", "AWS_ROLE_ARN", "MAX_COMMITTED")
    c = {name: settings.get("MIAUYOMI_BACKUP_" + name, "") for name in names}
    if not all(c.values()):
        raise ValueError("incomplete configuration")
    owner, region, bucket = c["AWS_OWNER"], c["AWS_REGION"], c["AWS_BUCKET"]
    if (not re.fullmatch(r"[0-9]{12}", owner)
        or region != "us-east-2"
        or not re.fullmatch(r"[a-z0-9][a-z0-9-]{1,61}[a-z0-9]", bucket)
        or c["AWS_ROLE_ARN"] != f"arn:aws:iam::{owner}:role/MiauyomiGateway"
        or not re.fullmatch(r"https://[a-z0-9-]+\.supabase\.co", c["SUPABASE_URL"])):
        raise ValueError("invalid configuration")
    canonical_uuid(c["OAUTH_CLIENT_ID"])
    c["PILOT_OWNER"] = canonical_pilot_owner(c["PILOT_OWNER"])
    c["MAX_COMMITTED"] = int(c["MAX_COMMITTED"])
    if not 1 <= c["MAX_COMMITTED"] <= 100:
        raise ValueError("invalid quota")
    if settings.get("MIAUYOMI_BACKUP_RETENTION_ENABLED") == "true":
        role = settings.get("MIAUYOMI_BACKUP_CLEANUP_ROLE_ARN", "")
        if role != f"arn:aws:iam::{owner}:role/MiauyomiBackupCleanup" or c["MAX_COMMITTED"] != 4:
            raise ValueError("invalid retention configuration")
        grace = int(settings.get("MIAUYOMI_BACKUP_CLEANUP_GRACE_SECONDS", ""))
        if grace < 60:
            raise ValueError("invalid cleanup grace")
        c["CLEANUP_ROLE_ARN"], c["CLEANUP_GRACE_SECONDS"] = role, grace
    return c

def restrict_connection(connection):
    """Enter the runtime role in the same transaction used by MetadataPlane."""
    with connection.cursor() as cursor:
        cursor.execute("select session_user::text, current_user::text")
        if cursor.fetchone() != ("miauyomi_backup_gateway_login",) * 2:
            raise ValueError("unexpected database login")
        cursor.execute("set local role miauyomi_backup_runtime")
        cursor.execute("set local search_path = pg_catalog, pg_temp")
        cursor.execute("set local statement_timeout = '20s'")
        cursor.execute("set local lock_timeout = '5s'")


def open_database(pg, c):
    # Temporary private file for libpq; no CA or DSN in the build or static site.
    try:
        with NamedTemporaryFile(mode="w", encoding="ascii") as root:
            root.write(c["DATABASE_CA_PEM"])
            root.flush()
            connection = pg.connect(c["DATABASE_URL"], sslmode="verify-full",
                                    sslrootcert=root.name, gssencmode="disable",
                                    connect_timeout=5)
    except Exception:
        report_unavailable("db_connect_tls")
        raise
    try:
        restrict_connection(connection)
    except Exception:
        report_unavailable("db_role")
        connection.close()
        raise
    return connection


def make_app(settings=None, *, load=dependencies, compose=create_gateway):
    """Mount only under the existing versioned control routes, never as site catch-all."""
    settings = os.environ if settings is None else settings

    def app(env, start):
        if not allowed(env):
            return reply(start, "404 Not Found", "not_found")
        if settings.get("MIAUYOMI_BACKUP_ENABLED") != "true":
            return application()(env, start)
        stage = "host_config"
        try:
            if settings.get("VERCEL") != "1" or settings.get("VERCEL_ENV") != "production":
                raise ValueError("not production")
            if env.get("QUERY_STRING") or env.get("HTTP_TRANSFER_ENCODING"):
                return reply(start, "400 Bad Request", "invalid")
            c = config(settings)
            stage = "host_oidc"
            token = env.get("HTTP_X_VERCEL_OIDC_TOKEN", "")
            auth = env.get("HTTP_AUTHORIZATION", "")
            if (not isinstance(token, str) or not 1 <= len(token) <= 16384
                or token.count(".") != 2):
                raise ValueError("missing request identity")
            if not auth.startswith("Bearer ") or not 1 <= len(auth[7:]) <= 8192:
                raise Denied()
            stage = "host_dependencies"
            boto3, jwt, pg, unsigned, Config = load()
            stage = "host_jwks"
            keys = public_keys(jwt, c["JWKS_JSON"])
            # Reject unauthenticated and non-pilot owners before STS/S3/DB.
            # The plane repeats the owner/JWT check and the live-session fence.
            stage = "host_jwt"
            JwtVerifier(jwt, keys, c["SUPABASE_URL"] + "/auth/v1",
                        "authenticated", c["OAUTH_CLIENT_ID"],
                        pilot_owner=c["PILOT_OWNER"]).verify(auth[7:])
            region = c["AWS_REGION"]
            # No environment/metadata credential fallback. STS verifies the
            # request JWT against the exact role trust (issuer/aud/sub).
            stage = "host_sts"
            sts = boto3.client("sts", region_name=region,
                endpoint_url=f"https://sts.{region}.amazonaws.com",
                aws_access_key_id="unused", aws_secret_access_key="unused",
                config=Config(signature_version=unsigned, connect_timeout=3,
                              read_timeout=8, retries={"total_max_attempts": 1}))
            credentials = sts.assume_role_with_web_identity(
                RoleArn=c["AWS_ROLE_ARN"], RoleSessionName="MiauyomiGateway",
                WebIdentityToken=token, DurationSeconds=900)["Credentials"]
            if credentials["Expiration"] <= datetime.now(timezone.utc) + timedelta(seconds=180):
                raise ValueError("credentials expire too soon")
            stage = "host_s3_client"
            s3 = boto3.client("s3", region_name=region,
                endpoint_url=f"https://s3.{region}.amazonaws.com",
                aws_access_key_id=credentials["AccessKeyId"],
                aws_secret_access_key=credentials["SecretAccessKey"],
                aws_session_token=credentials["SessionToken"],
                config=Config(signature_version="s3v4", s3={"addressing_style": "virtual"},
                              connect_timeout=3, read_timeout=15,
                              retries={"total_max_attempts": 1}))
            def connect():
                return open_database(pg, c)
            retention = {}
            if "CLEANUP_ROLE_ARN" in c:
                # Only acquire the separate role on a ledger-approved cleanup.
                # No access to cleanup credentials during ordinary backup/GET.
                def cleanup_client():
                    creds = sts.assume_role_with_web_identity(
                        RoleArn=c["CLEANUP_ROLE_ARN"], RoleSessionName="MiauyomiBackupCleanup",
                        WebIdentityToken=token, DurationSeconds=900)["Credentials"]
                    if creds["Expiration"] <= datetime.now(timezone.utc) + timedelta(seconds=180):
                        raise ValueError("cleanup credentials expire too soon")
                    return boto3.client("s3", region_name=region,
                        endpoint_url=f"https://s3.{region}.amazonaws.com",
                        aws_access_key_id=creds["AccessKeyId"],
                        aws_secret_access_key=creds["SecretAccessKey"],
                        aws_session_token=creds["SessionToken"],
                        config=Config(signature_version="s3v4", s3={"addressing_style": "virtual"},
                                      connect_timeout=3, read_timeout=8,
                                      retries={"total_max_attempts": 1}))
                retention = {"retain_latest": 3, "cleanup_grace_seconds": c["CLEANUP_GRACE_SECONDS"],
                    "cleanup_version": ExactVersionCleanup(cleanup_client, c["AWS_BUCKET"], c["AWS_OWNER"])}
            stage = "host_compose"
            gateway = compose(enabled=True, connect=connect, jwt_module=jwt, signing_keys=keys,
                supabase_url=c["SUPABASE_URL"], oauth_client_id=c["OAUTH_CLIENT_ID"],
                pilot_owner=c["PILOT_OWNER"],
                s3=s3, bucket=c["AWS_BUCKET"], region=region,
                expected_bucket_owner=c["AWS_OWNER"], max_committed=c["MAX_COMMITTED"], **retention)
        except Denied:
            return reply(start, "403 Forbidden", "denied")
        except Exception:
            # Do not expose provider errors, headers, DSN, tokens or credentials.
            report_unavailable(stage)
            return reply(start, "503 Service Unavailable", "unavailable")
        return gateway(env, start)
    return app

app = make_app()
