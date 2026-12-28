-- Proposed metadata-plane schema, NOT a hosted migration. No direct app grants.
-- Deployment requires reviewed session/consent fence, separate migration approval.
create schema miauyomi_backup_v2;
revoke all on schema miauyomi_backup_v2 from public;
set search_path to miauyomi_backup_v2;

create table scope (
    owner uuid primary key,
    generation uuid not null unique,
    consent_epoch bigint not null check (consent_epoch > 0),
    consent boolean not null default false,
    revision bigint not null default 0 check (revision >= 0),
    active uuid,
    check ((revision = 0) = (active is null))
);

-- No cascading owner/generation FK: staging keys and version ledger survive
-- rotation/deletion of an account. Never reuse a reservation/key.
create table ledger (
    id uuid primary key,
    owner uuid not null,
    generation uuid not null,
    consent_epoch bigint not null check (consent_epoch > 0),
    session_id uuid not null,
    request_id uuid not null,
    expected_revision bigint not null check (expected_revision >= 0),
    packed_bytes integer not null check (packed_bytes between 1 and 6291456),
    digest text not null check (digest ~ '^[0-9a-f]{64}$'),
    object_key text not null unique check (object_key = 'miauyomi-v2/' || id::text || '.json.gz'),
    expires_at timestamptz not null default (clock_timestamp() + interval '10 minutes'),
    upload_until timestamptz,
    version_id text,
    committed_revision bigint,
    cleaned_at timestamptz,
    download_until timestamptz,
    retired_at timestamptz,
    purged_at timestamptz,
    unique (owner, generation, consent_epoch, request_id),
    unique (owner, generation, committed_revision),
    unique (owner, generation, id, committed_revision),
    check ((version_id is null) = (committed_revision is null)),
    check (committed_revision = expected_revision + 1),
    check (version_id is null or (octet_length(version_id) between 1 and 1024 and version_id <> 'null')),
    check (upload_until is null or upload_until <= expires_at),
    check (cleaned_at is null or committed_revision is null),
    check (download_until is null or committed_revision is not null),
    check (retired_at is null or committed_revision is not null),
    check (purged_at is null or retired_at is not null)
);
alter table scope add foreign key (owner, generation, active, revision)
    references ledger (owner, generation, id, committed_revision);

-- Intentionally no cleanup SQL/function or automatic deletion. Uncommitted
-- reservations count toward quota until reconciled by a separately reviewed GC.
-- No application role can directly select/update these tables.
revoke all on all tables in schema miauyomi_backup_v2 from public;

-- Supabase may have deployment-specific default grants. Refuse direct app
-- access even if its default-privilege policy would grant these roles access.
do $$
declare role_name text;
begin
    foreach role_name in array array['anon','authenticated','service_role'] loop
        if exists (select 1 from pg_roles where rolname = role_name) then
            execute format('revoke all on schema miauyomi_backup_v2 from %I', role_name);
            execute format('revoke all on all tables in schema miauyomi_backup_v2 from %I', role_name);
        end if;
    end loop;
end
$$;
