import gzip
import io
import json
import random
import threading
import unittest
import zlib
from concurrent.futures import ThreadPoolExecutor
from dataclasses import replace
from hashlib import sha256
from pathlib import Path
from uuid import uuid4

import psycopg2

from protocol import BackupProtocol, Conflict, MAX_COMPRESSED, MAX_EXPANDED, MIB, PrivateS3
from validation import validate_snapshot
from gateway import application, PREFIX


def connect():
    # This runner accepts no external DSN or environment-supplied credentials.
    return psycopg2.connect(
        host="127.0.0.1", port=55432, dbname="miauyomi_backup_fixture",
        user="postgres", password="fixture-local-only", connect_timeout=3,
    )


def sql(statement, args=()):
    connection = connect()
    try:
        with connection, connection.cursor() as cursor:
            cursor.execute(statement, args)
            return cursor.fetchall() if cursor.description else None
    finally:
        connection.close()


def fixture():
    rng = random.Random(104729)
    manga = [
        {
            "sourceId": "123", "locator": f"/obra/{w}", "title": f"Obra fictícia {w}",
            "favorite": True, "favoriteChangedAt": 100 + w, "addedAt": 10 + w, "categories": ["Lendo"],
            "chapters": [
                {
                    "locator": f"/obra/{w}/cap/{c}/" + rng.randbytes(80).hex(),
                    "title": f"Capítulo {c}", "read": c % 2 == 0, "page": c % 3,
                    "version": c, "number": c, "order": c,
                }
                for c in range(100)
            ],
        }
        for w in range(500)
    ]
    return json.dumps(
        {"schema": 1, "manga": manga, "categories": ["Lendo"], "sources": [{"id": "123", "name": "Synthetic"}]},
        ensure_ascii=False, separators=(",", ":"),
    ).encode()


class BackupProtocolTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        sql(Path(__file__).with_name("schema.sql").read_text())
        cls.raw = fixture()
        cls.large = gzip.compress(cls.raw, mtime=0)

    def setUp(self):
        sql("truncate miauyomi_backup_fixture.account, miauyomi_backup_fixture.session, miauyomi_backup_fixture.snapshot")
        self.backup = BackupProtocol(connect, PrivateS3(), validate_snapshot)
        self.a, self.owner, self.generation = self.session()
        self.b, _, _ = self.session()

    def session(self, owner=None):
        token, generation = str(uuid4()), str(uuid4())
        owner = owner or str(uuid4())
        sql(
            """insert into miauyomi_backup_fixture.account (owner, generation, consent) values (%s,%s,true);
               insert into miauyomi_backup_fixture.session (token, owner, generation, client_id) values (%s,%s,%s,'fixture-miauyomi')""",
            (owner, generation, token, owner, generation),
        )
        return token, owner, generation

    def stage(self, data, token=None):
        token = token or self.a
        snapshot_id = self.backup.reserve(token, self.backup.head(token), len(data), sha256(data).hexdigest())
        return snapshot_id, self.backup.upload(token, snapshot_id, data)

    def test_full_large_library_and_restore_exact_bytes(self):
        self.assertGreater(len(self.raw), 6 * MIB)
        self.assertGreater(len(self.large), 4 * MIB)
        self.assertLessEqual(len(self.large), MAX_COMPRESSED)
        snapshot, version = self.stage(self.large)
        with self.assertRaises(Conflict):
            self.backup.manifest(self.a, snapshot)
        manifest = self.backup.commit(self.a, snapshot, version)
        self.assertEqual(manifest, self.backup.commit(self.a, snapshot, version))
        self.assertEqual(manifest, self.backup.manifest(self.a, snapshot))
        self.assertEqual(self.raw, gzip.decompress(self.backup.download(self.a, manifest)))
        with self.assertRaises(PermissionError):
            self.backup.download(self.b, manifest)
        with self.assertRaises(Conflict):
            self.backup.download(self.a, replace(manifest, version=str(uuid4())))

    def test_concurrent_writers_one_cas_and_old_manifest_stays_readable(self):
        packed = gzip.compress(b'{"schema":1,"manga":[],"categories":[],"sources":[]}', mtime=0)
        first = self.backup.commit(self.a, *self.stage(packed))
        x, y = self.stage(packed), self.stage(packed)
        barrier = threading.Barrier(2, timeout=10)

        def validate(payload):
            validate_snapshot(payload)
            barrier.wait()

        self.backup.validate_snapshot = validate

        def contender(stage):
            try:
                return self.backup.commit(self.a, *stage).revision
            except Conflict:
                return None

        with ThreadPoolExecutor(max_workers=2) as executor:
            self.assertCountEqual(list(executor.map(contender, (x, y))), [2, None])
        self.assertEqual((self.generation, 2), self.backup.head(self.a))
        self.assertEqual(packed, self.backup.download(self.a, first))

    def test_pg_commit_failure_rolls_back_manifest_and_allows_retry(self):
        packed = gzip.compress(b'{"schema":1,"manga":[],"categories":[],"sources":[]}', mtime=0)
        snapshot, version = self.stage(packed)
        sql("alter table miauyomi_backup_fixture.account add constraint forced_failure check (revision = 0)")
        try:
            with self.assertRaises(psycopg2.errors.CheckViolation):
                self.backup.commit(self.a, snapshot, version)
            self.assertEqual((self.generation, 0), self.backup.head(self.a))
            with self.assertRaises(Conflict):
                self.backup.manifest(self.a, snapshot)
        finally:
            sql("alter table miauyomi_backup_fixture.account drop constraint forced_failure")
        self.assertEqual(1, self.backup.commit(self.a, snapshot, version).revision)

    def test_upload_integrity_expiry_revocation_and_generation(self):
        packed = gzip.compress(b'{"schema":1,"manga":[],"categories":[],"sources":[]}', mtime=0)
        head = self.backup.head(self.a)
        snapshot = self.backup.reserve(self.a, head, len(packed), sha256(packed).hexdigest())
        with self.assertRaises(ValueError):
            self.backup.upload(self.a, snapshot, bytes(len(packed)))
        with self.assertRaises(PermissionError):
            self.backup.upload(self.b, snapshot, packed)
        version = self.backup.upload(self.a, snapshot, packed)
        self.assertEqual(version, self.backup.upload(self.a, snapshot, packed))
        with self.assertRaises(PermissionError):
            self.backup.commit(self.a, snapshot, str(uuid4()))
        sql("update miauyomi_backup_fixture.snapshot set expires_at = clock_timestamp() where id = %s", (snapshot,))
        with self.assertRaises(Conflict):
            self.backup.commit(self.a, snapshot, version)

        snapshot, version = self.stage(packed)

        def revoke_after_validation(payload):
            validate_snapshot(payload)
            sql("update miauyomi_backup_fixture.session set revoked = true where token = %s", (self.a,))

        self.backup.validate_snapshot = revoke_after_validation
        with self.assertRaises(PermissionError):
            self.backup.commit(self.a, snapshot, version)
        sql("delete from miauyomi_backup_fixture.account where owner = %s", (self.owner,))
        new_token, _, _ = self.session(self.owner)
        with self.assertRaises(Conflict):
            self.backup.reserve(new_token, head, len(packed), sha256(packed).hexdigest())
        with self.assertRaises(PermissionError):
            self.backup.manifest(new_token, snapshot)

    def test_limits_corruption_and_invalid_snapshot_leave_revision_zero(self):
        head = self.backup.head(self.a)
        with self.assertRaises(ValueError):
            self.backup.reserve(self.a, head, MAX_COMPRESSED + 1, "0" * 64)
        self.backup.reserve(self.b, self.backup.head(self.b), MAX_COMPRESSED, "0" * 64)
        plain = b'{"schema":1,"manga":[],"categories":[],"sources":[]}'
        complete = gzip.compress(plain, mtime=0)
        invalid = [
            complete[:-1],
            complete + b"trailing",
            complete[:-8] + bytes(8),
            gzip.compress(plain + b" " * (MAX_EXPANDED + 1 - len(plain)), mtime=0),
            gzip.compress(b'{"schema":1,"manga":[],"categories":[],"sources":[{"id":"1","name":"A","token":"fake"}]}'),
        ]
        for packed in invalid:
            snapshot, version = self.stage(packed)
            with self.assertRaises((ValueError, zlib.error)):
                self.backup.commit(self.a, snapshot, version)
            self.assertEqual(head, self.backup.head(self.a))
            sql("update miauyomi_backup_fixture.snapshot set expires_at = clock_timestamp() where id = %s", (snapshot,))

    def request(self, method, path, payload=None, token=None, length=None, mime=None):
        encoded = payload if isinstance(payload, bytes) else json.dumps(payload).encode() if payload is not None else b""
        env = {"REQUEST_METHOD": method, "PATH_INFO": PREFIX + path, "QUERY_STRING": "",
               "HTTP_AUTHORIZATION": "Bearer " + (token or self.a), "wsgi.input": io.BytesIO(encoded),
               "CONTENT_LENGTH": str(len(encoded) if length is None else length),
               "CONTENT_TYPE": mime or ("application/gzip" if isinstance(payload, bytes) else "application/json")}
        status = []
        response = b"".join(application(self.backup)(env, lambda s, h: status.append((s, dict(h)))))
        self.assertEqual(status[0][1]["Cache-Control"], "no-store")
        if status[0][1]["Content-Type"] == "application/json":
            response = json.loads(response)
        return int(status[0][0].split()[0]), response

    def test_http_backup_restore_consent_and_stale_revision(self):
        code, head = self.request("GET", "/head")
        self.assertEqual(200, code)
        request = {**head, "bytes": len(self.large), "sha256": sha256(self.large).hexdigest()}
        code, first = self.request("POST", "/reserve", request)
        self.assertEqual(201, code)
        path = "/" + first["id"]
        self.assertEqual(403, self.request("PUT", path + "/upload", self.large, token=self.b)[0])
        self.assertEqual(413, self.request("PUT", path + "/upload", b"x", length=MAX_COMPRESSED+1)[0])
        self.assertEqual(400, self.request("PUT", path + "/upload", b"x")[0])
        code, upload = self.request("PUT", path + "/upload", self.large)
        self.assertEqual(200, code)
        self.assertEqual(409, self.request("GET", path)[0])
        code, manifest = self.request("POST", path + "/commit", upload)
        self.assertEqual(200, code)
        self.assertEqual((200, manifest), self.request("POST", path + "/commit", upload))
        self.assertEqual((200, manifest), self.request("GET", path))
        download = {k:v for k,v in manifest.items() if k != "id"}
        self.assertEqual((200, self.large), self.request("POST", path + "/download", download))
        self.assertEqual(403, self.request("POST", path + "/download", download, token=self.b)[0])
        self.assertEqual(409, self.request("POST", "/reserve", request)[0])
        self.assertEqual(400, self.request("POST", "/reserve", {**request, "owner": self.owner})[0])
        sql("update miauyomi_backup_fixture.account set consent=false where owner=%s", (self.owner,))
        self.assertEqual(403, self.request("GET", path)[0])
        sql("update miauyomi_backup_fixture.account set consent=true where owner=%s", (self.owner,))
        sql("update miauyomi_backup_fixture.session set client_id='fixture-other' where token=%s", (self.a,))
        self.assertEqual(403, self.request("GET", path)[0])
        sql("update miauyomi_backup_fixture.session set client_id='fixture-miauyomi', revoked=true where token=%s", (self.a,))
        self.assertEqual(403, self.request("GET", path)[0])

    def test_consent_revoked_during_validation(self):
        packed = gzip.compress(b'{"schema":1,"manga":[],"categories":[],"sources":[]}', mtime=0)
        snapshot, version = self.stage(packed)

        def revoke(payload):
            validate_snapshot(payload)
            sql("update miauyomi_backup_fixture.account set consent=false where owner=%s", (self.owner,))

        self.backup.validate_snapshot = revoke
        self.assertEqual(403, self.request("POST", "/" + snapshot + "/commit", {"version":version})[0])
        sql("update miauyomi_backup_fixture.account set consent=true where owner=%s", (self.owner,))
        self.assertEqual((self.generation, 0), self.backup.head(self.a))
        self.assertEqual(409, self.request("GET", "/" + snapshot)[0])

    def test_cleanup_crash_retry_does_not_delete_committed_objects(self):
        packed = gzip.compress(b'{"schema":1,"manga":[],"categories":[],"sources":[]}', mtime=0)
        first = self.backup.commit(self.a, *self.stage(packed))
        current = self.backup.commit(self.a, *self.stage(packed))
        orphan, version = self.stage(packed)
        sql("update miauyomi_backup_fixture.snapshot set expires_at=clock_timestamp()")
        original = self.backup.storage.drop_staged

        def interrupted(owner, key):
            original(owner, key)
            raise RuntimeError("synthetic crash after object deletion")

        self.backup.storage.drop_staged = interrupted
        with self.assertRaises(RuntimeError):
            self.backup.cleanup_expired()
        self.backup.storage.drop_staged = original
        self.assertEqual(1, self.backup.cleanup_expired())
        self.assertEqual(0, self.backup.cleanup_expired())
        self.assertEqual(packed, self.backup.download(self.a, first))
        self.assertEqual(packed, self.backup.download(self.a, current))
        with self.assertRaises(Conflict):
            self.backup.commit(self.a, orphan, version)
        with self.assertRaises(Conflict):
            self.backup.upload(self.a, orphan, packed)


if __name__ == "__main__":
    unittest.main()
