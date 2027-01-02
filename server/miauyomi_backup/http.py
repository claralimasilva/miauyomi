"""Versioned metadata-only WSGI boundary. Default app always OFF."""
import json
import re
from .security import Denied, Conflict, TooLarge, canonical_uuid, report_unavailable

PREFIX = "/v2/miauyomi/backups"
MAX_CONTROL = 2048
MAX_RESPONSE = 16 * 1024
SNAPSHOT = re.compile(r"^" + PREFIX + r"/([0-9a-f-]{36})(?:/(commit|download|recover-upload))?$")


def control(env, keys):
    if env.get("CONTENT_TYPE") != "application/json" or env.get("HTTP_TRANSFER_ENCODING"):
        raise ValueError("invalid request body")
    length = env.get("CONTENT_LENGTH", "")
    if not re.fullmatch(r"[1-9][0-9]{0,8}", length):
        raise ValueError("invalid content length")
    length = int(length)
    if length > MAX_CONTROL:
        raise TooLarge()
    data = env["wsgi.input"].read(length)
    if len(data) != length:
        raise ValueError("incomplete body")

    def unique(pairs):
        result = dict(pairs)
        if len(result) != len(pairs):
            raise ValueError("duplicate field")
        return result

    parsed = json.loads(data.decode("utf-8"), object_pairs_hook=unique)
    if type(parsed) is not dict or parsed.keys() != set(keys):
        raise ValueError("unexpected fields")
    return parsed


def application(service=None, *, enabled=False):
    """Host may supply a reviewed service later. No environment auto-enable."""
    if enabled is True and service is None:
        raise ValueError("enabled service missing")

    def app(env, start_response):
        def reply(status, value):
            raw = json.dumps(value, separators=(",", ":"), allow_nan=False).encode("utf-8")
            if len(raw) > MAX_RESPONSE:
                status, raw = "503 Service Unavailable", b'{"error":"unavailable"}'
            start_response(status, [
                ("Content-Type", "application/json"),
                ("Content-Length", str(len(raw))),
                ("Cache-Control", "no-store"),
                ("X-Content-Type-Options", "nosniff"),
                ("Referrer-Policy", "no-referrer"),
            ])
            return [raw]

        # Refuse before reading the token/body or touching adapters.
        if enabled is not True:
            return reply("503 Service Unavailable", {"error": "disabled"})
        try:
            if env.get("QUERY_STRING") or env.get("HTTP_TRANSFER_ENCODING"):
                raise ValueError("invalid request")
            auth = env.get("HTTP_AUTHORIZATION", "")
            if not auth.startswith("Bearer ") or not 1 <= len(auth[7:]) <= 8192:
                raise Denied()
            token = auth[7:]
            method, route = env.get("REQUEST_METHOD"), env.get("PATH_INFO")
            if method == "GET" and env.get("CONTENT_LENGTH", "") not in ("", "0"):
                raise ValueError("unexpected GET body")
            if (method, route) == ("GET", PREFIX + "/head"):
                return reply("200 OK", service.head(token))
            if (method, route) == ("POST", PREFIX + "/reserve"):
                item = control(env, (
                    "generation", "consentEpoch", "expectedRevision", "requestId", "bytes", "sha256",
                ))
                return reply("200 OK", service.reserve(token, item))
            match = SNAPSHOT.fullmatch(route or "")
            if not match:
                return reply("404 Not Found", {"error": "not_found"})
            identifier, action = canonical_uuid(match[1]), match[2]
            if (method, action) == ("POST", "recover-upload"):
                control(env, ())
                return reply("200 OK", service.recover_upload(token, identifier))
            if (method, action) == ("POST", "commit"):
                item = control(env, ("versionId",))
                return reply("200 OK", service.commit(token, identifier, item["versionId"]))
            if (method, action) == ("GET", None):
                return reply("200 OK", service.get_manifest(token, identifier))
            if (method, action) == ("POST", "download"):
                item = control(env, ("generation", "revision", "versionId", "bytes", "sha256"))
                return reply("200 OK", service.download(token, identifier, item))
            return reply("405 Method Not Allowed", {"error": "method"})
        except Denied:
            return reply("403 Forbidden", {"error": "denied"})
        except TooLarge:
            return reply("413 Payload Too Large", {"error": "limit"})
        except Conflict:
            return reply("409 Conflict", {"error": "conflict"})
        except (ValueError, UnicodeError, TypeError, RecursionError, OverflowError):
            return reply("400 Bad Request", {"error": "invalid"})
        except Exception:
            # Don't echo provider exceptions: signed URL, locator or token could
            # occur in them. Host uses sanitized outcome-only monitoring.
            report_unavailable("http_operation")
            return reply("503 Service Unavailable", {"error": "unavailable"})
    return app


app = application()
