-- Candidate only; requires explicit deployment approval. Run once as a
-- reviewed migration administrator AFTER schema.sql and auth.sessions exist.
-- Dedicated NOLOGIN roles: no membership in the definer role for runtime.
create role miauyomi_backup_session_fence_owner nologin noinherit;
create role miauyomi_backup_runtime nologin noinherit;

create table miauyomi_backup_v2.session_fence_config (
    singleton boolean primary key default true check (singleton),
    oauth_client_id uuid not null
);
revoke all on miauyomi_backup_v2.session_fence_config from public;
-- Initially empty: disabled until a deployment administrator configures the
-- verified dedicated OAuth client UUID. Never infer this from JWT/input.

grant usage on schema miauyomi_backup_v2, auth to miauyomi_backup_session_fence_owner;
grant select (singleton, oauth_client_id), update (singleton) on miauyomi_backup_v2.session_fence_config
    to miauyomi_backup_session_fence_owner;
-- PostgreSQL requires UPDATE privilege on at least one column for row locks.
-- The NOLOGIN definer is not granted to any runtime or application role.
grant select (owner, consent), update (owner) on miauyomi_backup_v2.scope
    to miauyomi_backup_session_fence_owner;
grant select (id, user_id, oauth_client_id, not_after), update (id) on auth.sessions
    to miauyomi_backup_session_fence_owner;
grant select (id, client_type, deleted_at), update (id) on auth.oauth_clients
    to miauyomi_backup_session_fence_owner;
grant select (id, user_id, client_id, revoked_at), update (id) on auth.oauth_consents
    to miauyomi_backup_session_fence_owner;

-- Hosted auth.sessions has RLS enabled and no existing policies. Permit
-- only the sealed definer to see/lock sessions for the configured app
-- and explicitly consenting scope. UPDATE USING is necessary for row
-- locks; WITH CHECK false prevents actual UPDATE through this role.
create policy miauyomi_backup_fence_select on auth.sessions for select
    to miauyomi_backup_session_fence_owner
    using (
        oauth_client_id = (select c.oauth_client_id from miauyomi_backup_v2.session_fence_config c where c.singleton)
        and exists (select 1 from miauyomi_backup_v2.scope s where s.owner = user_id and s.consent)
    );
create policy miauyomi_backup_fence_lock on auth.sessions for update
    to miauyomi_backup_session_fence_owner
    using (
        oauth_client_id = (select c.oauth_client_id from miauyomi_backup_v2.session_fence_config c where c.singleton)
        and exists (select 1 from miauyomi_backup_v2.scope s where s.owner = user_id and s.consent)
    )
    with check (false);

create function miauyomi_backup_v2.lock_live_session(
    p_session uuid, p_owner uuid, p_client uuid
) returns boolean
language plpgsql
security definer
set search_path = pg_catalog, pg_temp
as $function$
declare
    configured_client uuid;
    session_expiry timestamptz;
    client_kind text;
    client_deleted timestamptz;
    active_grants bigint;
begin
    if p_session is null or p_owner is null or p_client is null then
        return false;
    end if;
    -- Preserve scope then session lock order, even on direct invocation.
    perform 1 from miauyomi_backup_v2.scope s
    where s.owner = p_owner and s.consent
    for share;
    if not found then
        return false;
    end if;
    -- Lock the configuration row before comparing. Rotation cannot race a
    -- successful operation; administrators should still rotate only while OFF.
    select c.oauth_client_id into configured_client
    from miauyomi_backup_v2.session_fence_config c
    where c.singleton
    for share;
    if not found or configured_client is distinct from p_client then
        return false;
    end if;

    -- A valid JWT/session is not itself proof of an active OAuth grant.
    -- Lock the exact public client and all active grants for this owner and
    -- client; absence, deletion, revocation or ambiguity denies the request.
    select c.client_type::text, c.deleted_at into client_kind, client_deleted
    from auth.oauth_clients c where c.id = p_client for share;
    if not found or client_kind is distinct from 'public' or client_deleted is not null then
        return false;
    end if;
    select count(*) into active_grants from (
        select g.id from auth.oauth_consents g
        where g.user_id = p_owner and g.client_id = p_client and g.revoked_at is null
        for share
    ) as locked_grants;
    if active_grants <> 1 then
        return false;
    end if;

    -- Lock the exact identity first, regardless of expiry. A time predicate
    -- evaluated before waiting for a row lock can become stale while waiting.
    select a.not_after into session_expiry from auth.sessions a
    where a.id = p_session and a.user_id = p_owner and a.oauth_client_id = p_client
    for share;
    if not found then
        return false;
    end if;
    return session_expiry is null or session_expiry > pg_catalog.clock_timestamp();
end
$function$;

-- Transfer ownership, never execute as an admin or as the runtime owner.
grant create on schema miauyomi_backup_v2 to miauyomi_backup_session_fence_owner;
alter function miauyomi_backup_v2.lock_live_session(uuid, uuid, uuid)
    owner to miauyomi_backup_session_fence_owner;
revoke create on schema miauyomi_backup_v2 from miauyomi_backup_session_fence_owner;
revoke all on function miauyomi_backup_v2.lock_live_session(uuid, uuid, uuid) from public;
do $$
declare r text;
begin
    foreach r in array array['anon','authenticated','service_role'] loop
        if exists (select 1 from pg_catalog.pg_roles where rolname=r) then
            execute pg_catalog.format('revoke all on function miauyomi_backup_v2.lock_live_session(uuid,uuid,uuid) from %I', r);
            execute pg_catalog.format('revoke all on miauyomi_backup_v2.session_fence_config from %I', r);
        end if;
    end loop;
end
$$;
grant usage on schema miauyomi_backup_v2 to miauyomi_backup_runtime;
grant execute on function miauyomi_backup_v2.lock_live_session(uuid, uuid, uuid)
    to miauyomi_backup_runtime;
-- No direct auth-table privileges for runtime. Dedicated login and
-- scope/ledger DML grants remain separate, reviewed provisioning steps.
-- The Auth-table policies and minimal UPDATE(id) grants are for row locks
-- only, not writable operations. The definer is sealed, not assumed by
-- runtime. No BYPASSRLS, no existing Auth policy changes. If the hosted
-- administrator cannot create the narrow policies, stop; never bypass RLS.
