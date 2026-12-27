"""Offline unit checks; no network, SDK or database."""
from datetime import datetime, timedelta, timezone
import io
import json
import unittest
from urllib.parse import urlencode, quote
from uuid import uuid4

from server.miauyomi_backup.http import application, PREFIX
from server.miauyomi_backup.security import DirectS3, JwtVerifier, Denied, Conflict, opaque_version


class FakeJwt:
    class exceptions:
        class InvalidTokenError(Exception):
            pass

    def __init__(self):
        self.header = {"kid": "fixture", "alg": "RS256"}
        self.claims = {
            "sub": str(uuid4()), "session_id": str(uuid4()), "client_id": "fixture-yomi",
            "exp": 2000000000, "iat": 1700000000,
            "aud": "fixture", "iss": "https://auth.invalid",
        }

    def get_unverified_header(self, token):
        return self.header

    def decode(self, token, **options):
        assert token == "a.b.c"
        assert options["algorithms"] == ["RS256"]
        assert options["key"] == "fixture-public-key"
        assert options["audience"] == self.claims["aud"]
        assert options["issuer"] == self.claims["iss"]
        assert "session_id" in options["options"]["require"]
        return self.claims


class FakeS3Client:
    def __init__(self):
        self.signed_headers = "content-length;content-type;host;if-none-match;x-amz-checksum-sha256"
        self.signed_at = datetime(2026, 12, 26, 0, 0, tzinfo=timezone.utc)
        self.calls = []

    def generate_presigned_url(self, operation, Params, ExpiresIn, HttpMethod):
        assert Params["Bucket"] == "fixture"
        self.calls.append((operation, Params, ExpiresIn, HttpMethod))
        query = {
            "X-Amz-Algorithm": "AWS4-HMAC-SHA256",
            "X-Amz-Date": self.signed_at.strftime("%Y%m%dT%H%M%SZ"),
            "X-Amz-SignedHeaders": self.signed_headers if HttpMethod == "PUT" else "host",
            "X-Amz-Expires": ExpiresIn,
            "X-Amz-Signature": "synthetic",
        }
        if HttpMethod == "GET":
            query["versionId"] = Params["VersionId"]
        return "https://fixture.s3.invalid/" + quote(Params["Key"]) + "?" + urlencode(query)

    def head_object(self, **params):
        assert params["ChecksumMode"] == "ENABLED"
        return {"ContentLength": 3, "VersionId": "opaque/+id", "ChecksumSHA256": DirectS3.digest_header("1" * 64)}

    def get_object(self, **params):
        self.calls.append(params)
        return {
            "Body": io.BytesIO(b"abc"), "ContentLength": 3,
            "VersionId": "fixture/+version", "ChecksumSHA256": "a" * 44,
        }


def wsgi(handler, method, path, value=None, token="synthetic"):
    raw = b"" if value is None else json.dumps(value).encode()
    env = {
        "PATH_INFO": path, "REQUEST_METHOD": method, "QUERY_STRING": "",
        "HTTP_AUTHORIZATION": "Bearer " + token,
        "CONTENT_LENGTH": str(len(raw)), "CONTENT_TYPE": "application/json",
        "wsgi.input": io.BytesIO(raw),
    }
    status = []
    data = b"".join(handler(env, lambda code, headers: status.append((code, dict(headers)))))
    return status[0], json.loads(data)


class TestPorts(unittest.TestCase):
    def test_off_before_auth_and_no_upload_route(self):
        class Bomb:
            def __getattr__(self, name):
                raise AssertionError(name)
        code, body = wsgi(application(Bomb()), "GET", PREFIX + "/head")
        self.assertEqual(code[0], "503 Service Unavailable")
        self.assertEqual(code[1]["Cache-Control"], "no-store")
        self.assertEqual(body, {"error": "disabled"})
        code, body = wsgi(application(Bomb(), enabled=True), "PUT",
                          PREFIX + "/" + str(uuid4()) + "/upload")
        self.assertEqual(code[0], "404 Not Found")
        self.assertEqual(body, {"error": "not_found"})

    def test_jwt_claim_binding_and_algorithm(self):
        fake = FakeJwt()
        verifier = JwtVerifier(fake, {"fixture": ("RS256", "fixture-public-key")},
                               "https://auth.invalid", "fixture", "fixture-yomi")
        self.assertEqual(verifier.verify("a.b.c").owner, fake.claims["sub"])
        fake.claims["client_id"] = "another-app"
        with self.assertRaises(Denied):
            verifier.verify("a.b.c")
        fake.claims["client_id"] = "fixture-yomi"
        fake.header["alg"] = "none"
        with self.assertRaises(Denied):
            verifier.verify("a.b.c")

    def test_put_requires_expected_headers_origin_and_actual_expiry(self):
        client = FakeS3Client()
        signer = DirectS3(client, "fixture", "https://fixture.s3.invalid")
        key = "miauyomi-v2/" + str(uuid4()) + ".json.gz"
        digest = "1" * 64
        deadline = client.signed_at + timedelta(seconds=120)
        grant = signer.put_grant(key, 3, digest, 120, deadline)
        self.assertEqual(grant["headers"]["If-None-Match"], "*")
        self.assertEqual(grant["headers"]["Content-Length"], "3")
        self.assertEqual(client.calls[0][1]["ChecksumSHA256"], grant["headers"]["x-amz-checksum-sha256"])
        self.assertEqual(grant["expiresAt"], deadline.isoformat())
        client.signed_headers = "host;content-type"
        with self.assertRaises(Conflict):
            signer.put_grant(key, 3, digest, 120, deadline)
        client.signed_headers = "content-length;content-type;host;if-none-match;x-amz-checksum-sha256"
        with self.assertRaises(Conflict):
            signer.put_grant(key, 3, digest, 120, deadline - timedelta(seconds=1))
        version = "opaque/+version=="
        self.assertEqual(opaque_version(version), version)
        get_grant = signer.get_grant(key, version, 60, deadline)
        self.assertIn("versionId=opaque%2F%2Bversion%3D%3D", get_grant["url"])
        with self.assertRaises(ValueError):
            signer.get_grant(key, "null", 60, deadline)

    def test_lost_upload_recovery_checks_checksum_and_opaque_version(self):
        signer = DirectS3(FakeS3Client(), "fixture", "https://fixture.s3.invalid")
        key = "miauyomi-v2/test.json.gz"
        self.assertEqual(signer.recover_version(key, 3, "1" * 64), "opaque/+id")
        with self.assertRaises(Conflict):
            signer.recover_version(key, 3, "2" * 64)

    def test_wrong_stored_version_rejected_before_body(self):
        client = FakeS3Client()
        signer = DirectS3(client, "fixture", "https://fixture.s3.invalid")
        with self.assertRaises(Conflict):
            signer.read_version("miauyomi-v2/test.json.gz", "another/version", 3, "1" * 64)

    def test_strict_metadata_only(self):
        handler = application(object(), enabled=True)
        code, body = wsgi(handler, "POST", PREFIX + "/reserve", {"owner": "untrusted"})
        self.assertEqual(code[0], "400 Bad Request")
        code, body = wsgi(handler, "POST", PREFIX + "/reserve", {"x": "a" * 3000})
        self.assertEqual(code[0], "413 Payload Too Large")
        self.assertEqual(body, {"error": "limit"})


if __name__ == "__main__":
    unittest.main()
