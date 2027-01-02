-- Candidate only; requires explicit deployment approval. Run once as a
-- reviewed postgres migration administrator AFTER schema.sql and auth tables.
-- On hosted Supabase postgres already has Auth access; custom roles cannot
-- be granted auth schema USAGE by postgres. Follow official KB option 1:
-- postgres-owned narrow private SECURITY DEFINER, NOLOGIN runtime separately.
-- https://supabase.com/kb/troubleshooting/permission-errors-when-granting-custom-roles-access-to-the-auth-schema-9e32e7
-- No Auth grants, policies or ownership changes.
create role miauyomi_backup_runtime nologin noinherit nosuperuser nocreatedb nocreaterole noreplication nobypassrls;

create table miauyomi_backup_v2.session_fence_config (
    singleton boolean primary key default true check (singleton),
    oauth_client_id uuid not null
);
revoke all on miauyomi_backup_v2.session_fence_config from public;
-- Initially empty: disabled until a deployment administrator configures the
-- verified dedicated OAuth client UUID. Never infer this from JWT/input.

-- Function owner is the reviewed migration actor (postgres on hosted).
-- It uses the existing Auth privileges only; runtime cannot access Auth.
create function miauyomi_backup_v2.lock_live_session(
    p_session uuid, p_owner uuid, p_client uuid
) returns boolean
language plpgsql
security definer
set search_path = ''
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

-- Retain the migration actor's ownership; never grant membership in that
-- role to the gateway. Both schema and function are private. No dynamic SQL
-- in the function, only fully qualified reads/locks and a boolean result.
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
-- No direct Auth-table/schema privileges or membership for runtime.
-- Dedicated login and scope/ledger DML grants remain separate. No RLS,
-- table grants, Auth data, or role permissions changed on hosted Auth.
