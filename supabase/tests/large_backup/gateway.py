"""Disposable HTTP boundary; never deploy this fixture.
An application factory only. No network listener, hosted identity, AWS or
environment-supplied configuration. Production data plane is a separate gate.
"""
import json
import re
from uuid import UUID
import zlib

from protocol import Conflict, Manifest, MAX_COMPRESSED

MAX_CONTROL = 2048
PREFIX = "/v1/miauyomi/backups"
SNAPSHOT = re.compile(r"^" + PREFIX + r"/([0-9a-f-]{36})(?:/(upload|commit|download))?$")


def uuid(value):
    if type(value) is not str or str(UUID(value)) != value:
        raise ValueError("invalid identifier")
    return value


def rev(value):
    if type(value) is not int or not 0 <= value < 2**63 - 1:
        raise ValueError("invalid revision")
    return value


def body(env, limit, mime):
    if env.get("CONTENT_TYPE") != mime or env.get("HTTP_TRANSFER_ENCODING"):
        raise ValueError("invalid body encoding")
    value = env.get("CONTENT_LENGTH", "")
    if not re.fullmatch(r"[1-9][0-9]{0,8}", value):
        raise ValueError("invalid content length")
    length = int(value)
    if length > limit:
        raise TooLarge()
    data = env["wsgi.input"].read(length)
    if len(data) != length:
        raise ValueError("incomplete body")
    return data


def control(env, fields):
    def unique(pairs):
        result = dict(pairs)
        if len(result) != len(pairs):
            raise ValueError("duplicate field")
        return result
    result = json.loads(body(env, MAX_CONTROL, "application/json"), object_pairs_hook=unique)
    if type(result) is not dict or result.keys() != set(fields):
        raise ValueError("invalid fields")
    return result


class TooLarge(ValueError):
    pass


def manifest_json(m):
    return {"generation": m.generation, "revision": m.revision,
            "id": m.snapshot_id, "version": m.version,
            "bytes": m.size, "sha256": m.digest}


def application(backup):
    def app(env, start_response):
        def reply(status, value, mime="application/json"):
            if mime == "application/json":
                value = json.dumps(value, separators=(",", ":")).encode()
            start_response(status, [("Content-Type", mime), ("Content-Length", str(len(value))),
                                    ("Cache-Control", "no-store"), ("X-Content-Type-Options", "nosniff")])
            return [value]
        try:
            auth = env.get("HTTP_AUTHORIZATION", "")
            if not auth.startswith("Bearer "):
                raise PermissionError()
            try:
                token = uuid(auth[7:])
            except (ValueError, AttributeError):
                raise PermissionError() from None
            # Owner, client and consent derive only from the fixture token mapping.
            backup.head(token)
            if env.get("QUERY_STRING"):
                raise ValueError("query not allowed")
            route, method = env.get("PATH_INFO"), env.get("REQUEST_METHOD")
            if (method, route) == ("GET", PREFIX + "/head"):
                generation, revision = backup.head(token)
                return reply("200 OK", {"generation": generation, "revision": revision})
            if (method, route) == ("POST", PREFIX + "/reserve"):
                item = control(env, ("generation", "revision", "bytes", "sha256"))
                size = item["bytes"]
                if type(size) is not int or size <= 0:
                    raise ValueError("invalid bytes")
                if size > MAX_COMPRESSED:
                    raise TooLarge()
                if type(item["sha256"]) is not str or not re.fullmatch(r"[0-9a-f]{64}", item["sha256"]):
                    raise ValueError("invalid digest")
                snapshot = backup.reserve(token, (uuid(item["generation"]), rev(item["revision"])),
                                          size, item["sha256"])
                return reply("201 Created", {"id": snapshot, **item})
            match = SNAPSHOT.fullmatch(route or "")
            if not match:
                return reply("404 Not Found", {"error":"not_found"})
            snapshot, action = uuid(match[1]), match[2]
            if (method, action) == ("PUT", "upload"):
                # Synthetic byte transfer only. Production must use scoped private S3
                # object authorization or an ingress proven for 6 MiB; never this proxy.
                data = body(env, MAX_COMPRESSED, "application/gzip")
                return reply("200 OK", {"version": backup.upload(token, snapshot, data)})
            if (method, action) == ("POST", "commit"):
                item = control(env, ("version",))
                result = backup.commit(token, snapshot, uuid(item["version"]))
                return reply("200 OK", manifest_json(result))
            if (method, action) == ("GET", None):
                return reply("200 OK", manifest_json(backup.manifest(token, snapshot)))
            if (method, action) == ("POST", "download"):
                item = control(env, ("generation", "revision", "version", "bytes", "sha256"))
                current = backup.manifest(token, snapshot)
                if type(item["bytes"]) is not int or item["bytes"] <= 0:
                    raise ValueError("invalid bytes")
                expected = Manifest(uuid(item["generation"]), rev(item["revision"]), snapshot,
                                    uuid(item["version"]), item["bytes"], item["sha256"])
                return reply("200 OK", backup.download(token, expected), "application/gzip")
            return reply("405 Method Not Allowed", {"error":"method"})
        except PermissionError:
            return reply("403 Forbidden", {"error":"denied"})
        except TooLarge:
            return reply("413 Payload Too Large", {"error":"limit"})
        except Conflict:
            return reply("409 Conflict", {"error":"conflict"})
        except (ValueError, UnicodeError, zlib.error, OverflowError, RecursionError):
            return reply("400 Bad Request", {"error":"invalid"})
    return app
