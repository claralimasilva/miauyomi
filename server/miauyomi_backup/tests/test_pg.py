"""Only the fixed disposable #24 PostgreSQL service; no external DSN."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
from hashlib import sha256
import gzip
import json
import random
import threading
import time
from queue import Queue
from pathlib import Path
import unittest
from uuid import uuid4

import psycopg2

from server.miauyomi_backup.http import PREFIX
from server.miauyomi_backup.plane import MetadataPlane
from server.miauyomi_backup.runtime import create_gateway
from server.miauyomi_backup.vercel_host import restrict_connection
from test_ports import FakeJwt, wsgi
from server.miauyomi_backup.security import Denied, Conflict, VerifiedSession


def connect():
    return psycopg2.connect(
        host="127.0.0.1", port=55432, dbname="miauyomi_backup_fixture",
        user="postgres", password="fixture-local-only", connect_timeout=3,
    )


def restricted_fixture_connection():
    connection = connect()
    try:
        with connection.cursor() as cursor:
            cursor.execute("set session authorization miauyomi_backup_gateway_login")
        restrict_connection(connection)
        return connection
    except Exception:
        connection.close()
        raise


def sql(statement, args=()):
    connection = connect()
    try:
        with connection, connection.cursor() as cursor:
            if args:
                cursor.execute(statement, args)
            else:
                cursor.execute(statement)
            return cursor.fetchall() if cursor.description else None
    finally:
        connection.close()


class Verifier:
    def __init__(self):
        self.sessions = {}

    def verify(self, token):
        if token not in self.sessions:
            raise Denied()
        return self.sessions[token]


def lock_live(cursor, who):
    # Fixture only: same transaction lock used by synthetic revocation.
    cursor.execute(
        """select 1 from miauyomi_backup_v2.fixture_session
           where id=%s and owner=%s and client_id=%s and not revoked for share""",
        (who.session_id, who.owner, who.client_id),
    )
    return cursor.fetchone() is not None


class Storage:
    def __init__(self):
        self.grants = {}
        self.objects = {}
        self.lock = threading.Lock()
        self.on_read = None

    def put_grant(self, key, size, digest, ttl, deadline):
        self.grants[key] = (size, digest)
        return {"key": key, "expiresAt": deadline.isoformat(), "method": "PUT"}

    def upload_fixture(self, grant, data):
        key = grant["key"]
        with self.lock:
            if self.grants[key] != (len(data), sha256(data).hexdigest()) or key in self.objects:
                raise Conflict("immutable fixture key")
            version = "opaque/+" + str(uuid4()) + "=="
            self.objects[key] = (version, data)
            return version

    def read_version(self, key, version, size, digest):
        actual, data = self.objects[key]
        if (actual, len(data), sha256(data).hexdigest()) != (version, size, digest):
            raise Conflict("fixture checksum/version")
        if self.on_read:
            self.on_read()
        return data

    def recover_version(self, key, size, digest):
        actual, data = self.objects[key]
        if (len(data), sha256(data).hexdigest()) != (size, digest):
            raise Conflict("fixture recovery mismatch")
        return actual

    def get_grant(self, key, version, ttl, deadline):
        if self.objects[key][0] != version:
            raise Conflict("fixture version")
        return {"key": key, "versionId": version, "expiresAt": deadline.isoformat(), "method": "GET"}


def packed_large():
    # Reuse #24 synthetic shape: deterministic 500 works × 100 chapters.
    rng = random.Random(104729)
    payload = {
        "schema": 1, "categories": ["Fixture"], "sources": [{"id": "123", "name": "Synthetic"}],
        "manga": [
            {
                "sourceId": "123", "locator": f"/obra/{work}", "title": f"Obra fictícia {work}",
                "favorite": True, "favoriteChangedAt": 100 + work, "addedAt": 10 + work,
                "categories": ["Fixture"],
                "chapters": [
                    {"locator": f"/obra/{work}/cap/{chapter}/" + rng.randbytes(80).hex(),
                     "title": f"Capítulo {chapter}", "read": chapter % 2 == 0,
                     "page": chapter % 3, "version": chapter, "number": chapter, "order": chapter}
                    for chapter in range(100)
                ],
            }
            for work in range(500)
        ],
    }
    return gzip.compress(json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode(), mtime=0)


EMPTY = gzip.compress(b'{"schema":1,"manga":[],"categories":[],"sources":[]}', mtime=0)


class TestMetadataPg(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        # Superuser prepares fixture Auth schema; migrations run with a
        # different non-superuser CREATEROLE actor with existing Auth access
        # (including BYPASSRLS as verified for hosted postgres), no ownership,
        # no Auth grant option and no membership in the Auth owner.
        sql("""create schema auth;
               create table auth.sessions (
                   id uuid primary key, user_id uuid not null,
                   oauth_client_id uuid not null, not_after timestamptz
               );
               alter table auth.sessions enable row level security;
               create table auth.oauth_clients (
                   id uuid primary key, client_type text not null, deleted_at timestamptz
               );
               create table auth.oauth_consents (
                   id uuid primary key, user_id uuid not null,
                   client_id uuid not null, revoked_at timestamptz
               );
               create role miauyomi_fixture_migration_owner nologin nosuperuser
                   createrole nocreatedb bypassrls;
               grant create on database miauyomi_backup_fixture to miauyomi_fixture_migration_owner;
               grant usage on schema auth to miauyomi_fixture_migration_owner;
               grant select (id,user_id,oauth_client_id,not_after), update (id)
                   on auth.sessions to miauyomi_fixture_migration_owner;
               grant select (id,client_type,deleted_at), update (id)
                   on auth.oauth_clients to miauyomi_fixture_migration_owner;
               grant select (id,user_id,client_id,revoked_at), update (id)
                   on auth.oauth_consents to miauyomi_fixture_migration_owner;
               do $roles$
               declare r text;
               begin
                   foreach r in array array['anon','authenticated','service_role'] loop
                     if not exists(select 1 from pg_roles where rolname=r) then
                       execute format('create role %I nologin',r);
                     end if;
                   end loop;
               end
               $roles$;""")
        for name in ("schema.sql", "session_fence.sql", "postgres_gateway.sql"):
            sql("set role miauyomi_fixture_migration_owner;\n" +
                Path(__file__).parents[1].joinpath(name).read_text())
        sql("""create table miauyomi_backup_v2.fixture_session (
            id uuid primary key, owner uuid not null, client_id text not null,
            revoked boolean not null default false
        )""")

    def setUp(self):
        sql("truncate miauyomi_backup_v2.scope, miauyomi_backup_v2.ledger, miauyomi_backup_v2.fixture_session, miauyomi_backup_v2.session_fence_config, auth.sessions, auth.oauth_clients, auth.oauth_consents")
        self.verify = Verifier()
        self.storage = Storage()
        self.service = MetadataPlane(connect, self.verify, lock_live, self.storage, "fixture-yomi", max_committed=8)
        self.a = self.add_owner()
        self.b = self.add_owner()

    def add_oauth_grant(self, owner, client):
        sql("insert into auth.oauth_clients(id,client_type) values(%s,'public')", (client,))
        sql("insert into auth.oauth_consents(id,user_id,client_id) values(%s,%s,%s)",
            (str(uuid4()), owner, client))

    def test_composed_gateway_fences_authoritative_oauth_session(self):
        class VersionedBucket:
            def get_bucket_versioning(self, **params):
                if params != {"Bucket": "fixture", "ExpectedBucketOwner": "000000000000"}:
                    raise AssertionError(params)
                return {"Status": "Enabled"}

        session = self.verify.sessions[self.a]
        client_id = str(uuid4())
        jwt = FakeJwt()
        jwt.claims.update(sub=session.owner, session_id=session.session_id, client_id=client_id)
        jwt.claims.update(aud="authenticated", iss="https://fixture.supabase.co/auth/v1")
        sql("insert into auth.sessions(id,user_id,oauth_client_id) values(%s,%s,%s)",
            (session.session_id, session.owner, str(uuid4())))

        config = dict(
            enabled=True, connect=restricted_fixture_connection, jwt_module=jwt,
            signing_keys={"fixture": ("RS256", "fixture-public-key")},
            supabase_url="https://fixture.supabase.co", oauth_client_id=client_id,
            pilot_owner=session.owner,
            s3=VersionedBucket(), bucket="fixture", region="us-east-2",
            expected_bucket_owner="000000000000", max_committed=8,
        )
        sql("insert into miauyomi_backup_v2.session_fence_config(oauth_client_id) values(%s)",(client_id,))
        gateway = create_gateway(**config)

        def head():
            return wsgi(gateway, "GET", PREFIX + "/head", token="a.b.c")

        self.assertEqual(head()[0][0], "403 Forbidden")
        sql("update auth.sessions set oauth_client_id=%s where id=%s", (client_id, session.session_id))
        self.assertEqual(head()[0][0], "403 Forbidden")  # live session without grant
        self.add_oauth_grant(session.owner, client_id)
        self.assertEqual(head()[0][0], "200 OK")
        # The runtime repeats the pinned owner check, even bypassing the Vercel host.
        jwt.claims["sub"] = self.verify.sessions[self.b].owner
        self.assertEqual(head()[0][0], "403 Forbidden")
        jwt.claims["sub"] = session.owner
        sql("update auth.oauth_consents set revoked_at=clock_timestamp() where user_id=%s and client_id=%s",
            (session.owner, client_id))
        self.assertEqual(head()[0][0], "403 Forbidden")  # session still present
        sql("update auth.oauth_consents set revoked_at=null where user_id=%s and client_id=%s",
            (session.owner, client_id))
        sql("update auth.oauth_clients set deleted_at=clock_timestamp() where id=%s", (client_id,))
        self.assertEqual(head()[0][0], "403 Forbidden")
        sql("update auth.oauth_clients set deleted_at=null where id=%s", (client_id,))
        self.assertEqual(head()[0][0], "200 OK")
        sql("update auth.sessions set not_after=clock_timestamp() where id=%s", (session.session_id,))
        self.assertEqual(head()[0][0], "403 Forbidden")
        sql("delete from auth.sessions where id=%s", (session.session_id,))
        self.assertEqual(head()[0][0], "403 Forbidden")
        self.assertEqual(
            wsgi(create_gateway(), "GET", PREFIX + "/head")[1], {"error": "disabled"},
        )


    def test_deployment_role_writes_ledger_but_cannot_manage_consent(self):
        who = self.verify.sessions[self.a]
        client = str(uuid4())
        self.verify.sessions[self.a] = VerifiedSession(
            who.owner, who.session_id, client, who.expires_at)
        sql("insert into auth.sessions(id,user_id,oauth_client_id) values(%s,%s,%s)",
            (who.session_id, who.owner, client))
        sql("insert into miauyomi_backup_v2.session_fence_config(oauth_client_id) values(%s)", (client,))
        self.add_oauth_grant(who.owner, client)

        def live(cursor, session):
            cursor.execute("select miauyomi_backup_v2.lock_live_session(%s,%s,%s)",
                           (session.session_id, session.owner, session.client_id))
            return cursor.fetchone()[0]

        self.service = MetadataPlane(restricted_fixture_connection, self.verify, live,
                                     self.storage, client, max_committed=8)
        identifier, version = self.stage(self.a, EMPTY)
        manifest = self.service.commit(self.a, identifier, version)
        self.assertEqual(manifest["revision"], "1")
        request = {key: manifest[key] for key in
                   ("generation", "revision", "versionId", "bytes", "sha256")}
        self.assertEqual(self.service.download(self.a, identifier, request)["manifest"], manifest)

        self.assertEqual(sql("""
            select rolcanlogin, rolsuper, rolbypassrls, rolinherit
            from pg_roles where rolname='miauyomi_backup_gateway_login'
        """), [(False, False, False, False)])
        forbidden = (
            "select id from auth.sessions",
            "select id from auth.oauth_clients",
            "select id from auth.oauth_consents",
            "update auth.oauth_consents set revoked_at=clock_timestamp()",
            "update miauyomi_backup_v2.scope set consent=false",
            "delete from miauyomi_backup_v2.ledger",
            "select oauth_client_id from miauyomi_backup_v2.session_fence_config",
            "set role miauyomi_fixture_migration_owner",
        )
        for statement in forbidden:
            connection = restricted_fixture_connection()
            try:
                with self.assertRaises(psycopg2.errors.InsufficientPrivilege):
                    with connection, connection.cursor() as cursor:
                        cursor.execute(statement)
            finally:
                connection.close()

    def test_session_definer_runtime_grants_and_locks(self):
        who = self.verify.sessions[self.a]
        client_id = str(uuid4())
        args = (who.session_id, who.owner, client_id)
        call = "select miauyomi_backup_v2.lock_live_session(%s::uuid,%s::uuid,%s::uuid)"
        sql("insert into auth.sessions(id,user_id,oauth_client_id) values(%s,%s,%s)", args)
        self.assertEqual(sql(call, args), [(False,)])  # no approved app client
        sql("insert into miauyomi_backup_v2.session_fence_config(oauth_client_id) values(%s)",(client_id,))
        self.assertEqual(sql(call, (who.session_id, self.verify.sessions[self.b].owner, client_id)), [(False,)])
        self.assertEqual(sql(call, (who.session_id, who.owner, str(uuid4()))), [(False,)])
        self.add_oauth_grant(who.owner, client_id)
        # No new Auth policies, Auth table privileges, or public/app
        # function rights. The private owner mirrors hosted postgres.
        self.assertEqual(sql("""
            select r.rolsuper, r.rolbypassrls, p.prosecdef,
                   p.proconfig, pg_get_userbyid(p.proowner)
            from pg_proc p join pg_roles r on r.oid=p.proowner
            where p.oid='miauyomi_backup_v2.lock_live_session(uuid,uuid,uuid)'::regprocedure
        """), [(False, True, True, ['search_path=""'], 'miauyomi_fixture_migration_owner')])
        self.assertEqual(sql("select count(*) from pg_policies where schemaname='auth'"), [(0,)])
        self.assertEqual(sql("""
            select has_schema_privilege('miauyomi_fixture_migration_owner','auth','USAGE WITH GRANT OPTION'),
                   pg_has_role('miauyomi_fixture_migration_owner','postgres','MEMBER')
        """), [(False, False)])
        for role in ("anon", "authenticated", "service_role"):
            self.assertEqual(sql("""
                select has_schema_privilege(%s,'miauyomi_backup_v2','USAGE'),
                       has_function_privilege(%s,'miauyomi_backup_v2.lock_live_session(uuid,uuid,uuid)','EXECUTE')
            """, (role, role)), [(False, False)])
            direct = connect()
            try:
                with self.assertRaises(psycopg2.errors.InsufficientPrivilege):
                    with direct, direct.cursor() as cursor:
                        cursor.execute("set local role " + role)
                        cursor.execute(call, args)
            finally:
                direct.close()
        for role in ("miauyomi_backup_runtime", "miauyomi_backup_gateway_login"):
            self.assertEqual(sql("""
                select has_schema_privilege(%s,'auth','USAGE'),
                       has_column_privilege(%s,'auth.sessions','id','SELECT'),
                       has_column_privilege(%s,'auth.oauth_clients','id','SELECT'),
                       has_column_privilege(%s,'auth.oauth_consents','id','UPDATE')
            """, (role, role, role, role)), [(False, False, False, False)])
        sessions_oid = sql("select 'auth.sessions'::regclass::oid")[0][0]
        connection = connect()
        try:
            with connection, connection.cursor() as cursor:
                cursor.execute("set local role miauyomi_backup_runtime")
                cursor.execute("select has_column_privilege(current_user,%s::oid,'id','SELECT'), "
                               "has_column_privilege(current_user,%s::oid,'id','UPDATE'), "
                               "pg_has_role(current_user,'miauyomi_fixture_migration_owner','MEMBER')",
                               (sessions_oid,sessions_oid))
                self.assertEqual(cursor.fetchone(), (False, False, False))
                cursor.execute(call, args)
                self.assertEqual(cursor.fetchone(), (True,))
                # The helper's scope and auth row locks block concurrent revocation.
                for statement, parameters in (
                    ("update auth.sessions set not_after=clock_timestamp() where id=%s", (who.session_id,)),
                    ("update auth.oauth_consents set revoked_at=clock_timestamp() where user_id=%s and client_id=%s",
                     (who.owner, client_id)),
                    ("update auth.oauth_clients set deleted_at=clock_timestamp() where id=%s", (client_id,)),
                    ("update miauyomi_backup_v2.scope set consent=false where owner=%s", (who.owner,)),
                    ("update miauyomi_backup_v2.session_fence_config set oauth_client_id=%s", (str(uuid4()),)),
                ):
                    other = connect()
                    try:
                        with self.assertRaises(psycopg2.errors.LockNotAvailable):
                            with other, other.cursor() as writer:
                                writer.execute("set local lock_timeout='100ms'")
                                writer.execute(statement, parameters)
                    finally:
                        other.close()
        finally:
            connection.close()
        sql("update miauyomi_backup_v2.scope set consent=false where owner=%s", (who.owner,))
        self.assertEqual(sql(call, args), [(False,)])


    def test_session_expiry_after_waiting_for_row_lock(self):
        who = self.verify.sessions[self.a]
        client_id = str(uuid4())
        args = (who.session_id, who.owner, client_id)
        sql("insert into miauyomi_backup_v2.session_fence_config(oauth_client_id) values(%s)", (client_id,))
        self.add_oauth_grant(who.owner, client_id)
        expiry = sql("insert into auth.sessions(id,user_id,oauth_client_id,not_after) "
                     "values(%s,%s,%s,clock_timestamp()+interval '5 seconds') returning not_after", args)[0][0]
        blocker = connect()
        pids = Queue()
        def verify():
            conn = connect()
            try:
                with conn, conn.cursor() as cur:
                    cur.execute("set local statement_timeout='15s'")
                    cur.execute("set local role miauyomi_backup_runtime")
                    pids.put(conn.get_backend_pid())
                    cur.execute("select miauyomi_backup_v2.lock_live_session(%s::uuid,%s::uuid,%s::uuid)", args)
                    return cur.fetchone()
            finally:
                conn.close()

        try:
            with ThreadPoolExecutor(max_workers=1) as pool:
                with blocker.cursor() as cur:
                    cur.execute("select 1 from auth.sessions where id=%s for update", (who.session_id,))
                    result = pool.submit(verify)
                    try:
                        pid = pids.get(timeout=3)
                        until = time.monotonic() + 3
                        # Prove the verifier actually waits while expiry remains
                        # in the future. A fresh connection avoids stale stats snapshots.
                        while time.monotonic() < until:
                            waiting = sql("select wait_event_type='Lock',clock_timestamp()<%s "
                                          "from pg_stat_activity where pid=%s", (expiry,pid))
                            if waiting == [(True, True)]:
                                break
                            time.sleep(0.025)
                        else:
                            self.fail("session verifier did not block before expiration")
                        cur.execute("select pg_sleep(greatest(0,extract(epoch from "
                                    "(%s::timestamptz-clock_timestamp())))+0.05)", (expiry,))
                    finally:
                        blocker.rollback()
                    self.assertEqual(result.result(timeout=10), (False,))
        finally:
            blocker.close()

    def add_owner(self):
        owner, generation, session_id, token = map(str, (uuid4(), uuid4(), uuid4(), uuid4()))
        sql("""insert into miauyomi_backup_v2.scope(owner,generation,consent_epoch,consent) values(%s,%s,1,true);
               insert into miauyomi_backup_v2.fixture_session(id,owner,client_id) values(%s,%s,'fixture-yomi')""",
            (owner, generation, session_id, owner))
        expiry = int((datetime.now(timezone.utc) + timedelta(hours=1)).timestamp())
        self.verify.sessions[token] = VerifiedSession(owner, session_id, "fixture-yomi", expiry)
        return token

    def reserve(self, token, data, request=None):
        head = self.service.head(token)
        item = {
            "generation": head["generation"], "consentEpoch": head["consentEpoch"],
            "expectedRevision": head["revision"], "requestId": request or str(uuid4()),
            "bytes": len(data), "sha256": sha256(data).hexdigest(),
        }
        reservation = self.service.reserve(token, item)
        return reservation, item

    def stage(self, token, data):
        reservation, _ = self.reserve(token, data)
        version = self.storage.upload_fixture(reservation["upload"], data)
        return reservation["id"], version

    def test_large_round_trip_exact_version_and_owner(self):
        data = packed_large()
        self.assertGreater(len(data), 4 * 1024 * 1024)
        self.assertLessEqual(len(data), 6 * 1024 * 1024)
        identifier, version = self.stage(self.a, data)
        result = self.service.commit(self.a, identifier, version)
        self.assertEqual(result, self.service.commit(self.a, identifier, version))
        self.assertEqual(result, self.service.get_manifest(self.a, identifier))
        request = {key: value for key, value in result.items() if key != "id"}
        grant = self.service.download(self.a, identifier, request)["download"]
        self.assertEqual(self.storage.objects[grant["key"]], (version, data))
        with self.assertRaises(Conflict):
            self.service.download(self.a, identifier, {**request, "versionId": "wrong"})
        with self.assertRaises(Denied):
            self.service.get_manifest(self.b, identifier)

    def test_reserve_replay_binding_and_immutable_version(self):
        reservation, item = self.reserve(self.a, EMPTY)
        replay = self.service.reserve(self.a, item)
        self.assertEqual(reservation["id"], replay["id"])
        with self.assertRaises(Conflict):
            self.service.reserve(self.a, {**item, "sha256": "1" * 64})
        version = self.storage.upload_fixture(reservation["upload"], EMPTY)
        with self.assertRaises(Conflict):
            self.storage.upload_fixture(replay["upload"], EMPTY)
        self.assertEqual(self.service.recover_upload(self.a, reservation["id"]), {"versionId": version})
        with self.assertRaises(Conflict):
            self.service.commit(self.a, reservation["id"], "wrong")
        self.assertEqual("0", self.service.head(self.a)["revision"])
        manifest = self.service.commit(self.a, reservation["id"], version)
        self.assertEqual(self.service.reserve(self.a, item), {"state": "committed", "manifest": manifest})

    def test_cas_two_writers_and_prior_manifest(self):
        previous = self.service.commit(self.a, *self.stage(self.a, EMPTY))
        first = self.stage(self.a, EMPTY)
        second = self.stage(self.a, EMPTY)
        barrier = threading.Barrier(2, timeout=10)
        self.storage.on_read = lambda: barrier.wait()

        def commit(stage):
            try:
                return self.service.commit(self.a, *stage)["revision"]
            except Conflict:
                return None

        with ThreadPoolExecutor(max_workers=2) as pool:
            self.assertCountEqual(list(pool.map(commit, [first, second])), ["2", None])
        self.assertEqual(self.service.get_manifest(self.a, previous["id"]), previous)

    def test_revocation_after_object_read_prevents_commit_and_preserves_ledger(self):
        identifier, version = self.stage(self.a, EMPTY)
        user = self.verify.sessions[self.a]
        self.storage.on_read = lambda: sql(
            "update miauyomi_backup_v2.fixture_session set revoked=true where id=%s",
            (user.session_id,),
        )
        with self.assertRaises(Denied):
            self.service.commit(self.a, identifier, version)
        self.assertEqual(sql("select committed_revision from miauyomi_backup_v2.ledger where id=%s", (identifier,)), [(None,)])
        self.assertEqual(sql("select revision from miauyomi_backup_v2.scope where owner=%s", (user.owner,)), [(0,)])
        # Simulated account scope removal does not cascade to staging ledger.
        sql("delete from miauyomi_backup_v2.scope where owner=%s", (user.owner,))
        self.assertEqual(sql("select count(*) from miauyomi_backup_v2.ledger where id=%s", (identifier,)), [(1,)])

    def test_published_quota_never_deletes_prior_manifest(self):
        self.service.max_committed = 1
        manifest = self.service.commit(self.a, *self.stage(self.a, EMPTY))
        with self.assertRaises(Conflict):
            self.reserve(self.a, EMPTY)
        self.assertEqual(self.service.get_manifest(self.a, manifest["id"]), manifest)

    def test_opt_in_retention_keeps_receipts_and_three_latest(self):
        deleted = []

        def cleanup(key, version):
            self.assertEqual(self.storage.objects[key][0], version)
            deleted.append((key, version))
            del self.storage.objects[key]
            return True

        self.service = MetadataPlane(
            connect, self.verify, lock_live, self.storage, "fixture-yomi",
            max_committed=4, retain_latest=3, cleanup_version=cleanup,
            cleanup_grace_seconds=60,
        )
        first, request = self.reserve(self.a, EMPTY)
        first_version = self.storage.upload_fixture(first["upload"], EMPTY)
        first_manifest = self.service.commit(self.a, first["id"], first_version)
        dl_request = {k: v for k, v in first_manifest.items() if k != "id"}
        self.service.download(self.a, first["id"], dl_request)
        manifests = [first_manifest]
        for _ in range(3):
            manifests.append(self.service.commit(self.a, *self.stage(self.a, EMPTY)))
        self.assertEqual(self.service.head(self.a)["activeId"], manifests[-1]["id"])
        self.assertEqual(self.service.reserve(self.a, request),
                         {"state": "committed", "manifest": first_manifest})
        self.assertEqual(self.service.commit(self.a, first["id"], first_version), first_manifest)
        with self.assertRaises(Denied):
            self.service.get_manifest(self.a, first["id"])
        with self.assertRaises(Denied):
            self.service.download(self.a, first["id"], dl_request)
        for item in manifests[1:]:
            self.assertEqual(self.service.get_manifest(self.a, item["id"]), item)
        self.assertEqual(deleted, [])
        with self.assertRaises(Conflict):
            self.reserve(self.a, EMPTY)
        self.assertEqual(deleted, [])
        # Grace elapsed for the fixture's exact retired object.
        sql("""update miauyomi_backup_v2.ledger set
               retired_at=clock_timestamp() - interval '10 minutes',
               download_until=clock_timestamp() - interval '10 minutes',
               upload_until=clock_timestamp() - interval '10 minutes'
               where id=%s""", (first["id"],))
        self.service.cleanup_version = lambda key, version: False
        with self.assertRaises(Conflict):
            self.reserve(self.a, EMPTY)
        self.assertEqual(deleted, [])
        self.assertEqual(sql("select purged_at from miauyomi_backup_v2.ledger where id=%s",
                             (first["id"],)), [(None,)])
        self.service.cleanup_version = cleanup
        newest = self.service.commit(self.a, *self.stage(self.a, EMPTY))
        self.assertEqual(deleted, [(first["upload"]["key"], first_version)])
        self.assertEqual(self.service.head(self.a)["activeId"], newest["id"])
        self.assertEqual(self.service.reserve(self.a, request),
                         {"state": "committed", "manifest": first_manifest})
        self.assertEqual(sql("select purged_at is not null from miauyomi_backup_v2.ledger where id=%s",
                             (first["id"],)), [(True,)])
        self.assertEqual(sql("""select count(*) from miauyomi_backup_v2.ledger
                           where owner=%s and committed_revision is not null and retired_at is null""",
                             (self.verify.sessions[self.a].owner,)), [(3,)])

    def test_consent_change_and_expired_grants_do_not_reuse_staging(self):
        identifier, version = self.stage(self.a, EMPTY)
        user = self.verify.sessions[self.a]
        sql("update miauyomi_backup_v2.scope set consent_epoch=2 where owner=%s", (user.owner,))
        with self.assertRaises(Denied):
            self.service.commit(self.a, identifier, version)
        second, _ = self.reserve(self.a, EMPTY)
        sql("""update miauyomi_backup_v2.ledger set upload_until=null,
               expires_at=clock_timestamp() - interval '1 minute' where id=%s""", (second["id"],))
        with self.assertRaises(Conflict):
            self.reserve(self.a, EMPTY)
        self.assertEqual(sql("select count(*) from miauyomi_backup_v2.ledger where owner=%s", (user.owner,)), [(2,)])


if __name__ == "__main__":
    unittest.main()
