"""Metadata-only backup control plane. No import-time runtime or DB access."""
from contextlib import contextmanager
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from uuid import uuid4
import re

from .security import Denied, Conflict, TooLarge, canonical_uuid, opaque_version, report_unavailable
from .validation import MAX_COMPRESSED, validate_gzip, validate_snapshot


def revision(value):
    if type(value) is not str or not re.fullmatch(r"0|[1-9][0-9]{0,18}", value):
        raise ValueError("invalid revision")
    number = int(value)
    if number >= 2**63 - 1:
        raise ValueError("revision exhausted")
    return number


@dataclass(frozen=True)
class Scope:
    owner: str
    generation: str
    epoch: int
    revision: int
    active: str | None


@dataclass(frozen=True)
class Reservation:
    id: str
    epoch: int
    session: str
    expected: int
    size: int
    digest: str
    key: str
    expires: datetime
    upload_until: datetime | None
    version: str | None
    committed: int | None
    cleaned: datetime | None
    download_until: datetime | None
    retired: datetime | None
    purged: datetime | None


def manifest(scope, reservation):
    if reservation.committed is None or reservation.version is None:
        raise Conflict("not committed")
    return {
        "id": reservation.id, "generation": scope.generation,
        "revision": str(reservation.committed), "versionId": reservation.version,
        "bytes": reservation.size, "sha256": reservation.digest,
    }


class MetadataPlane:
    """PostgreSQL metadata service with injected auth fence and S3 adapter.

    lock_live(cursor, session) MUST lock the authoritative active session row
    (owner, session_id, dedicated client), in this very transaction. A JWT
    signature, cached remote check, or asynchronous mirror alone is insufficient.
    Account/consent/rotation writers must use the same scope-then-session locks.
    """

    def __init__(self, connect, verifier, lock_live, storage, allowed_client, *,
                 max_committed, retain_latest=None, cleanup_version=None,
                 cleanup_grace_seconds=None):
        if not allowed_client or type(max_committed) is not int or not 1 <= max_committed <= 100:
            raise ValueError("missing dedicated client or approved bounded quota")
        self.connect = connect
        self.verifier = verifier
        self.lock_live = lock_live
        self.storage = storage
        self.allowed_client = allowed_client
        self.max_committed = max_committed
        if retain_latest is not None and (
            type(retain_latest) is not int or retain_latest != 3
            or max_committed != retain_latest + 1 or not callable(cleanup_version)
            or type(cleanup_grace_seconds) is not int or cleanup_grace_seconds < 60
        ):
            raise ValueError("retention requires approved bounded cleanup and grace")
        self.retain_latest = retain_latest
        self.cleanup_version = cleanup_version
        self.cleanup_grace_seconds = cleanup_grace_seconds

    @contextmanager
    def transaction(self, token):
        who = self.verifier.verify(token)
        if who.client_id != self.allowed_client:
            raise Denied()
        connection = self.connect()
        stage = "db_scope"
        try:
            with connection, connection.cursor() as cursor:
                cursor.execute(
                    """select generation::text,consent_epoch,revision,active::text
                       from miauyomi_backup_v2.scope
                       where owner=%s and consent for update""",
                    (who.owner,),
                )
                row = cursor.fetchone()
                stage = "db_session_fence"
                if row is None or not self.lock_live(cursor, who):
                    raise Denied()
                stage = "db_clock"
                cursor.execute("select clock_timestamp()")
                now = cursor.fetchone()[0]
                if now.timestamp() >= who.expires_at:
                    raise Denied()
                stage = "db_transaction"
                yield cursor, Scope(who.owner, *row), who, now
        except (Denied, Conflict, TooLarge):
            raise
        except (ValueError, UnicodeError, TypeError, RecursionError, OverflowError):
            if stage != "db_transaction":
                report_unavailable(stage)
            raise
        except Exception:
            report_unavailable(stage)
            raise
        finally:
            connection.close()

    @staticmethod
    def _lookup(cursor, scope, identifier=None, request=None):
        selection = "id=%s" if identifier is not None else "request_id=%s and consent_epoch=%s"
        params = (identifier,) if identifier is not None else (request, scope.epoch)
        cursor.execute(
            """select id::text,consent_epoch,session_id::text,expected_revision,
                      packed_bytes,digest,object_key,expires_at,upload_until,
                      version_id,committed_revision,cleaned_at,download_until,retired_at,purged_at
               from miauyomi_backup_v2.ledger
               where owner=%s and generation=%s and """ + selection,
            (scope.owner, scope.generation, *params),
        )
        row = cursor.fetchone()
        if row is None:
            return None
        result = Reservation(*row)
        if result.key != f"miauyomi-v2/{result.id}.json.gz":
            raise Conflict("invalid staged key")
        return result

    @staticmethod
    def _bound(scope, who, reservation, now):
        if reservation is None:
            raise Denied()
        if (
            reservation.epoch != scope.epoch or reservation.session != who.session_id
            or reservation.cleaned is not None
        ):
            raise Denied()
        if reservation.committed is None and reservation.expires <= now:
            raise Conflict("staging expired")
        return reservation

    def head(self, token):
        with self.transaction(token) as (_, scope, _, _):
            return {
                "generation": scope.generation, "consentEpoch": str(scope.epoch),
                "revision": str(scope.revision), "activeId": scope.active,
            }

    def _published_quota(self, cursor, scope):
        retained_filter = " and purged_at is null" if self.retain_latest is not None else ""
        cursor.execute(
            """select count(*) from miauyomi_backup_v2.ledger
               where owner=%s and committed_revision is not null""" + retained_filter,
            (scope.owner,),
        )
        if cursor.fetchone()[0] >= self.max_committed:
            raise Conflict("published quota; no implicit deletion")

    def _cleanup_one_retired(self, cursor, scope, now):
        if self.retain_latest is None or scope.active is None:
            return
        # Scope/session locks are held. Only a retired immutable object in this
        # same generation is eligible, never the active manifest or a staging key.
        # The extra 60s covers older GET grants issued before tracking existed.
        cursor.execute(
            """select id::text,object_key,version_id from miauyomi_backup_v2.ledger
               where owner=%s and generation=%s and id<>%s
                 and committed_revision is not null and retired_at is not null
                 and purged_at is null
                 and greatest(retired_at + interval '60 seconds',
                              coalesce(download_until,retired_at),
                              coalesce(upload_until,retired_at))
                       + (%s * interval '1 second') <= %s
               order by committed_revision limit 1""",
            (scope.owner, scope.generation, scope.active, self.cleanup_grace_seconds, now),
        )
        row = cursor.fetchone()
        if row is None:
            return
        identifier, key, version = row
        if key != f"miauyomi-v2/{canonical_uuid(identifier)}.json.gz":
            raise Conflict("invalid cleanup key")
        # This separately injected port must confirm exact-version absence,
        # including idempotent replay if the SQL transaction previously failed.
        # No S3 deletion adapter is enabled by this candidate.
        if self.cleanup_version(key, opaque_version(version)) is not True:
            raise Conflict("retired cleanup not confirmed")
        cursor.execute(
            """update miauyomi_backup_v2.ledger set purged_at=clock_timestamp()
               where owner=%s and generation=%s and id=%s and version_id=%s
                 and retired_at is not null and purged_at is null and id<>%s""",
            (scope.owner, scope.generation, identifier, version, scope.active),
        )
        if cursor.rowcount != 1:
            raise Conflict("retired cleanup receipt stale")

    def reserve(self, token, item):
        generation = canonical_uuid(item["generation"])
        epoch = revision(item["consentEpoch"])
        expected = revision(item["expectedRevision"])
        request_id = canonical_uuid(item["requestId"])
        size = item["bytes"]
        digest = item["sha256"]
        if type(size) is not int or size <= 0:
            raise ValueError("invalid size")
        if size > MAX_COMPRESSED:
            raise TooLarge()
        if type(digest) is not str or not re.fullmatch(r"[0-9a-f]{64}", digest):
            raise ValueError("invalid digest")
        with self.transaction(token) as (cursor, scope, who, now):
            if generation != scope.generation or epoch != scope.epoch:
                raise Denied()
            prior = self._lookup(cursor, scope, request=request_id)
            if prior:
                self._bound(scope, who, prior, now)
                if (prior.expected, prior.size, prior.digest) != (expected, size, digest):
                    raise Conflict("request reused")
                if prior.committed is not None:
                    return {"state": "committed", "manifest": manifest(scope, prior)}
                if expected != scope.revision:
                    raise Conflict("stale revision")
                reservation = prior
            else:
                if expected != scope.revision:
                    raise Conflict("stale revision")
                # Include expired/old-grant/old-generation unpublished keys until
                # reconciled by independently proven GC. Never silently free quota.
                cursor.execute(
                    """select count(*) from miauyomi_backup_v2.ledger
                       where owner=%s and committed_revision is null and cleaned_at is null""",
                    (scope.owner,),
                )
                if cursor.fetchone()[0] >= 2:
                    raise Conflict("staging quota")
                self._cleanup_one_retired(cursor, scope, now)
                self._published_quota(cursor, scope)
                snapshot = str(uuid4())
                key = f"miauyomi-v2/{snapshot}.json.gz"
                cursor.execute(
                    """insert into miauyomi_backup_v2.ledger
                       (id,owner,generation,consent_epoch,session_id,request_id,expected_revision,
                        packed_bytes,digest,object_key)
                       values (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)""",
                    (snapshot, scope.owner, generation, epoch, who.session_id, request_id,
                     expected, size, digest, key),
                )
                reservation = self._lookup(cursor, scope, identifier=snapshot)
            deadline = min(reservation.expires, now + timedelta(seconds=120),
                           datetime.fromtimestamp(who.expires_at, timezone.utc))
            ttl = int((deadline - now).total_seconds())
            if ttl < 1:
                raise Conflict("grant expired")
            grant = self.storage.put_grant(reservation.key, size, digest, ttl, deadline)
            expires = datetime.fromisoformat(grant["expiresAt"])
            if not now < expires <= deadline:
                raise Conflict("grant expiration mismatch")
            cursor.execute(
                """update miauyomi_backup_v2.ledger
                   set upload_until=greatest(coalesce(upload_until,clock_timestamp()),%s)
                   where id=%s""",
                (expires, reservation.id),
            )
            return {
                "state": "reserved", "id": reservation.id, "generation": generation,
                "consentEpoch": str(epoch), "expectedRevision": str(expected),
                "bytes": size, "sha256": digest, "upload": grant,
            }

    def recover_upload(self, token, identifier):
        canonical_uuid(identifier)
        with self.transaction(token) as (cursor, scope, who, now):
            before = self._bound(scope, who, self._lookup(cursor, scope, identifier=identifier), now)
            if before.committed is not None:
                return {"versionId": before.version}
            if before.expected != scope.revision:
                raise Conflict("stale revision")
            identity = (scope.owner, scope.generation, scope.epoch, who.session_id)
        version = opaque_version(self.storage.recover_version(before.key, before.size, before.digest))
        with self.transaction(token) as (cursor, scope, who, now):
            if (scope.owner, scope.generation, scope.epoch, who.session_id) != identity:
                raise Denied()
            after = self._bound(scope, who, self._lookup(cursor, scope, identifier=identifier), now)
            if after.committed is not None:
                if after.version != version:
                    raise Conflict("different object version")
            elif after != before or after.expected != scope.revision:
                raise Conflict("stale staging")
            return {"versionId": version}

    def commit(self, token, identifier, version):
        canonical_uuid(identifier)
        opaque_version(version)
        with self.transaction(token) as (cursor, scope, who, now):
            before = self._bound(scope, who, self._lookup(cursor, scope, identifier=identifier), now)
            if before.committed is not None:
                if before.version != version:
                    raise Conflict("different object version")
                return manifest(scope, before)
            if before.expected != scope.revision:
                raise Conflict("stale revision")
            identity = (scope.owner, scope.generation, scope.epoch, who.session_id)

        # Exact immutable object, outside writer lock. Storage only returns
        # bounded bytes after checking the actual object version and checksum.
        data = self.storage.read_version(before.key, version, before.size, before.digest)
        validate_snapshot(validate_gzip(data, before.size, before.digest))

        # Reauthenticate and reacquire authoritative locks before publishing.
        with self.transaction(token) as (cursor, scope, who, now):
            if (scope.owner, scope.generation, scope.epoch, who.session_id) != identity:
                raise Denied()
            after = self._bound(scope, who, self._lookup(cursor, scope, identifier=identifier), now)
            if after.committed is not None:
                if after.version != version:
                    raise Conflict("different object version")
                return manifest(scope, after)
            if (
                after != before or scope.revision != after.expected
                or after.expected >= 2**63 - 2
            ):
                raise Conflict("stale staging")
            self._published_quota(cursor, scope)
            next_revision = scope.revision + 1
            cursor.execute(
                """update miauyomi_backup_v2.ledger
                   set version_id=%s, committed_revision=%s
                   where id=%s and committed_revision is null
                   and cleaned_at is null and expires_at > clock_timestamp()
                   and clock_timestamp() < to_timestamp(%s)""",
                (version, next_revision, identifier, who.expires_at),
            )
            if cursor.rowcount != 1:
                raise Conflict("staging expired")
            cursor.execute(
                """update miauyomi_backup_v2.scope set revision=%s,active=%s
                   where owner=%s and generation=%s and consent_epoch=%s
                   and consent and revision=%s""",
                (next_revision, identifier, scope.owner, scope.generation,
                 scope.epoch, scope.revision),
            )
            if cursor.rowcount != 1:
                raise Conflict("stale revision")
            if self.retain_latest is not None:
                # Atomic with successful publication. Retire only revisions
                # older than the latest three in this generation. Keep receipts.
                cursor.execute(
                    """update miauyomi_backup_v2.ledger set retired_at=clock_timestamp()
                       where owner=%s and generation=%s and id<>%s
                         and committed_revision <= %s and retired_at is null""",
                    (scope.owner, scope.generation, identifier,
                     next_revision - self.retain_latest),
                )
            return {
                "id": identifier, "generation": scope.generation,
                "revision": str(next_revision), "versionId": version,
                "bytes": after.size, "sha256": after.digest,
            }

    def get_manifest(self, token, identifier):
        canonical_uuid(identifier)
        with self.transaction(token) as (cursor, scope, _, _):
            reservation = self._lookup(cursor, scope, identifier=identifier)
            if reservation is None or reservation.retired is not None:
                raise Denied()
            return manifest(scope, reservation)

    def download(self, token, identifier, item):
        canonical_uuid(identifier)
        canonical_uuid(item["generation"])
        revision(item["revision"])
        opaque_version(item["versionId"])
        with self.transaction(token) as (cursor, scope, who, now):
            reservation = self._lookup(cursor, scope, identifier=identifier)
            if reservation is None or reservation.retired is not None:
                raise Denied()
            expected = manifest(scope, reservation)
            if type(item["bytes"]) is not int or {"id": identifier, **item} != expected:
                raise Conflict("manifest mismatch")
            deadline = min(now + timedelta(seconds=60),
                           datetime.fromtimestamp(who.expires_at, timezone.utc))
            ttl = int((deadline - now).total_seconds())
            if ttl < 1:
                raise Denied()
            grant = self.storage.get_grant(reservation.key, reservation.version, ttl, deadline)
            expires = datetime.fromisoformat(grant["expiresAt"])
            if not now < expires <= deadline:
                raise Conflict("grant expiration mismatch")
            cursor.execute(
                """update miauyomi_backup_v2.ledger
                   set download_until=greatest(coalesce(download_until,%s),%s)
                   where id=%s and retired_at is null""",
                (expires, expires, reservation.id),
            )
            if cursor.rowcount != 1:
                raise Conflict("download retired")
            return {"manifest": expected, "download": grant}
