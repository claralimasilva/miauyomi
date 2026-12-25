"""Disabled backup handler. PostgreSQL transactions and private S3 adapter only.

Tokens in this fixture represent already verified Conta Miau sessions. There is
no HTTP listener, AWS SDK, service role, production DSN or JWT verification here.
"""
from contextlib import contextmanager
from dataclasses import dataclass
from hashlib import sha256
import json
import threading
from uuid import uuid4
import zlib

MIB = 1024 * 1024
MAX_COMPRESSED = 6 * MIB
MAX_EXPANDED = 24 * MIB


class Conflict(ValueError):
    pass


@dataclass(frozen=True)
class Manifest:
    generation: str
    revision: int
    snapshot_id: str
    version: str
    size: int
    digest: str


def validate_gzip(data, size, digest):
    if not 0 < size <= MAX_COMPRESSED or len(data) != size or sha256(data).hexdigest() != digest:
        raise ValueError("object integrity")
    if data[:4] != bytes((31, 139, 8, 0)):
        raise ValueError("gzip header")
    decoder = zlib.decompressobj(wbits=31)
    raw = decoder.decompress(data, MAX_EXPANDED + 1)
    if len(raw) > MAX_EXPANDED or not decoder.eof or decoder.unused_data:
        raise ValueError("gzip boundary")

    def unique_fields(pairs):
        fields = dict(pairs)
        if len(fields) != len(pairs):
            raise ValueError("duplicate JSON field")
        return fields

    payload = json.loads(raw.decode("utf-8"), object_pairs_hook=unique_fields)
    if (
        type(payload) is not dict or payload.keys() != {"schema", "manga", "categories", "sources"}
        or type(payload["schema"]) is not int or payload["schema"] != 1
        or any(type(payload[name]) is not list for name in ("manga", "categories", "sources"))
    ):
        raise ValueError("snapshot shape")
    return payload


# Only synthetic identities and fake objects: no AWS or hosted Auth adapter.
FIXTURE_CLIENT = "fixture-miauyomi"

class PrivateS3:
    """In-memory object store. Only the handler holds this adapter."""

    def __init__(self):
        self._lock = threading.Lock()
        self._objects = {}

    def put(self, owner, key, data):
        with self._lock:
            current = self._objects.get(key)
            if current is not None:
                if (current[0], current[2]) != (owner, data):
                    raise Conflict("immutable object")
                return current[1]
            version = str(uuid4())
            self._objects[key] = (owner, version, bytes(data))
            return version

    def get(self, owner, key, version):
        with self._lock:
            current = self._objects.get(key)
            if current is None or current[:2] != (owner, version):
                raise PermissionError("unknown object version")
            return current[2]


    def drop_staged(self, owner, key):
        """Fixture only: no versions from another owner may be removed."""
        with self._lock:
            current = self._objects.get(key)
            if current is not None:
                if current[0] != owner:
                    raise PermissionError("unknown object")
                del self._objects[key]


class BackupProtocol:
    def __init__(self, connect, storage, validate_snapshot):
        self.connect = connect
        self.storage = storage
        self.validate_snapshot = validate_snapshot

    @contextmanager
    def _authorized(self, token, write=False):
        connection = self.connect()
        try:
            with connection, connection.cursor() as cursor:
                cursor.execute("set local search_path to miauyomi_backup_fixture")
                cursor.execute(
                    "select owner, generation from session where token = %s and client_id = %s and not revoked",
                    (token, FIXTURE_CLIENT),
                )
                identity = cursor.fetchone()
                if identity is None:
                    raise PermissionError("invalid session")
                cursor.execute(
                    "select revision from account where owner = %s and generation = %s and consent"
                    + (" for update" if write else " for share"),
                    identity,
                )
                account = cursor.fetchone()
                if account is None:
                    raise PermissionError("invalid generation")
                cursor.execute(
                    """select 1 from session where token = %s and owner = %s and generation = %s
                       and client_id = %s and not revoked for share""",
                    (token, *identity, FIXTURE_CLIENT),
                )
                if cursor.fetchone() is None:
                    raise PermissionError("invalid session")
                yield cursor, identity, account[0]
        finally:
            connection.close()

    def head(self, token):
        with self._authorized(token) as (_, identity, revision):
            return identity[1], revision

    def reserve(self, token, head, size, digest):
        if not 0 < size <= MAX_COMPRESSED or len(digest) != 64 or set(digest) - set("0123456789abcdef"):
            raise ValueError("invalid size or digest")
        with self._authorized(token, write=True) as (cursor, identity, revision):
            if head != (identity[1], revision):
                raise Conflict("stale head")
            cursor.execute(
                """select count(*) from snapshot where owner = %s and generation = %s
                   and revision is null and expires_at > clock_timestamp()""",
                identity,
            )
            if cursor.fetchone()[0] >= 2:
                raise Conflict("staging quota")
            snapshot_id = str(uuid4())
            cursor.execute(
                "insert into snapshot (id, owner, generation, expected, bytes, sha256) values (%s,%s,%s,%s,%s,%s)",
                (snapshot_id, *identity, revision, size, digest),
            )
            return snapshot_id

    @staticmethod
    def _snapshot(cursor, identity, snapshot_id):
        cursor.execute(
            """select expected, bytes, sha256, version, revision, expires_at > clock_timestamp()
               from snapshot where owner = %s and generation = %s and id = %s""",
            (*identity, snapshot_id),
        )
        row = cursor.fetchone()
        if row is None:
            raise PermissionError("unknown snapshot")
        return row

    @staticmethod
    def _key(snapshot_id):
        return f"miauyomi/{snapshot_id}.json.gz"

    def upload(self, token, snapshot_id, data):
        with self._authorized(token, write=True) as (cursor, identity, _):
            _, size, digest, _, committed, live = self._snapshot(cursor, identity, snapshot_id)
            if committed is not None or not live:
                raise Conflict("staging closed")
            if len(data) != size or sha256(data).hexdigest() != digest:
                raise ValueError("upload integrity")
            return self.storage.put(identity, self._key(snapshot_id), data)

    def commit(self, token, snapshot_id, version):
        # Reads/validates an immutable version before taking the writer lock.
        with self._authorized(token) as (cursor, identity, _):
            _, size, digest, stored_version, committed, live = self._snapshot(cursor, identity, snapshot_id)
            if committed is not None and stored_version == version:
                return Manifest(identity[1], committed, snapshot_id, version, size, digest)
            if committed is not None or not live:
                raise Conflict("staging closed")
            verified_identity = identity
        data = self.storage.get(verified_identity, self._key(snapshot_id), version)
        self.validate_snapshot(validate_gzip(data, size, digest))

        with self._authorized(token, write=True) as (cursor, identity, revision):
            staged, size, digest, stored_version, committed, live = self._snapshot(cursor, identity, snapshot_id)
            if identity != verified_identity:
                raise PermissionError("session changed")
            if committed is not None and stored_version == version:
                return Manifest(identity[1], committed, snapshot_id, version, size, digest)
            if committed is not None or not live or revision != staged:
                raise Conflict("stale or expired staging")
            cursor.execute(
                """update snapshot set revision = %s, version = %s
                   where owner = %s and generation = %s and id = %s
                   and revision is null and expires_at > clock_timestamp()""",
                (revision + 1, version, *identity, snapshot_id),
            )
            if cursor.rowcount != 1:
                raise Conflict("staging expired")
            cursor.execute(
                """update account set revision = revision + 1, active = %s
                   where owner = %s and generation = %s and revision = %s""",
                (snapshot_id, *identity, revision),
            )
            if cursor.rowcount != 1:
                raise Conflict("stale head")
            return Manifest(identity[1], revision + 1, snapshot_id, version, size, digest)

    def _manifest(self, cursor, identity, snapshot_id):
        _, size, digest, version, revision, _ = self._snapshot(cursor, identity, snapshot_id)
        if revision is None:
            raise Conflict("staging is private")
        return Manifest(identity[1], revision, snapshot_id, version, size, digest)

    def manifest(self, token, snapshot_id):
        with self._authorized(token) as (cursor, identity, _):
            return self._manifest(cursor, identity, snapshot_id)

    def download(self, token, manifest):
        with self._authorized(token) as (cursor, identity, _):
            if manifest != self._manifest(cursor, identity, manifest.snapshot_id):
                raise Conflict("manifest changed")
            data = self.storage.get(identity, self._key(manifest.snapshot_id), manifest.version)
            if len(data) != manifest.size or sha256(data).hexdigest() != manifest.digest:
                raise ValueError("restore integrity")
            return data

    def cleanup_expired(self, maximum=32):
        """Retryable GC for expired, uncommitted fixture reservations only.

        Keep reservation rows as immutable tombstones. Lock in the same order
        as writers, recheck under lock and record completion only after deletion.
        Never delete a committed version, including an older manifest.
        """
        connection = self.connect()
        try:
            with connection, connection.cursor() as cursor:
                cursor.execute("set local search_path to miauyomi_backup_fixture")
                cursor.execute(
                    """select id,owner,generation from snapshot where revision is null
                       and expires_at <= clock_timestamp() and cleaned_at is null
                       order by expires_at limit %s""", (maximum,),
                )
                candidates = cursor.fetchall()
        finally:
            connection.close()
        cleaned = 0
        for snapshot, owner, generation in candidates:
            connection = self.connect()
            try:
                with connection, connection.cursor() as cursor:
                    cursor.execute("set local search_path to miauyomi_backup_fixture")
                    cursor.execute(
                        "select 1 from account where owner=%s and generation=%s for update",
                        (owner, generation),
                    )
                    if cursor.fetchone() is None:
                        continue
                    cursor.execute(
                        """select 1 from snapshot where id=%s and owner=%s and generation=%s
                           and revision is null and expires_at <= clock_timestamp()
                           and cleaned_at is null for update""", (snapshot, owner, generation),
                    )
                    if cursor.fetchone() is None:
                        continue
                    self.storage.drop_staged((str(owner), str(generation)), self._key(str(snapshot)))
                    cursor.execute("update snapshot set cleaned_at=clock_timestamp() where id=%s", (snapshot,))
                    cleaned += 1
            finally:
                connection.close()
        return cleaned
