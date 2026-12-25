-- Schema exclusively for the disposable PostgreSQL gate.
create schema miauyomi_backup_fixture;
revoke all on schema miauyomi_backup_fixture from public;
set search_path to miauyomi_backup_fixture;

create table account (
    owner uuid primary key,
    generation uuid not null unique,
    consent boolean not null default false,
    revision bigint not null default 0 check (revision >= 0),
    active uuid,
    unique (owner, generation),
    check ((revision = 0) = (active is null))
);

create table session (
    token uuid primary key,
    owner uuid not null,
    generation uuid not null,
    client_id text not null,
    revoked boolean not null default false,
    foreign key (owner, generation) references account (owner, generation) on delete cascade
);

create table snapshot (
    id uuid primary key,
    owner uuid not null,
    generation uuid not null,
    expected bigint not null check (expected >= 0),
    bytes integer not null check (bytes between 1 and 6291456),
    sha256 text not null check (sha256 ~ '^[0-9a-f]{64}$'),
    expires_at timestamptz not null default (clock_timestamp() + interval '10 minutes'),
    cleaned_at timestamptz,
    version uuid,
    revision bigint,
    foreign key (owner, generation) references account (owner, generation) on delete cascade,
    unique (owner, generation, revision),
    unique (owner, generation, id, revision),
    check ((version is null) = (revision is null)),
    check (revision = expected + 1),
    check (cleaned_at is null or revision is null)
);

alter table account add foreign key (owner, generation, active, revision)
    references snapshot (owner, generation, id, revision);
