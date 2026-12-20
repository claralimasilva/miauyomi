begin;

create table public.miauyomi_library_sync (
    user_id uuid primary key default auth.uid() references auth.users(id) on delete cascade,
    revision bigint not null check (revision > 0),
    payload jsonb not null,
    updated_at timestamptz not null default statement_timestamp(),
    constraint miauyomi_library_snapshot_limit check (
        octet_length(payload::text) <= 2097152
    ),
    constraint miauyomi_library_snapshot_schema check (
        coalesce(
            jsonb_typeof(payload) = 'object'
            and payload -> 'schema' = '1'::jsonb
            and jsonb_typeof(payload -> 'manga') = 'array'
            and jsonb_typeof(payload -> 'categories') = 'array'
            and jsonb_typeof(payload -> 'sources') = 'array'
            and payload - array['schema', 'manga', 'categories', 'sources']::text[] = '{}'::jsonb,
            false
        )
    )
);

alter table public.miauyomi_library_sync enable row level security;
revoke all on public.miauyomi_library_sync from public, anon, authenticated, service_role;
grant select on public.miauyomi_library_sync to authenticated;
grant insert (user_id, revision, payload), update (revision, payload, updated_at)
    on public.miauyomi_library_sync to authenticated;

create policy miauyomi_read_own_snapshot on public.miauyomi_library_sync
    for select to authenticated
    using (
        (select auth.uid()) = user_id
        and coalesce((select auth.jwt() ->> 'is_anonymous'), 'false') = 'false'
    );

create policy miauyomi_insert_own_snapshot on public.miauyomi_library_sync
    for insert to authenticated
    with check (
        (select auth.uid()) = user_id
        and coalesce((select auth.jwt() ->> 'is_anonymous'), 'false') = 'false'
    );

create policy miauyomi_update_own_snapshot on public.miauyomi_library_sync
    for update to authenticated
    using (
        (select auth.uid()) = user_id
        and coalesce((select auth.jwt() ->> 'is_anonymous'), 'false') = 'false'
    )
    with check (
        (select auth.uid()) = user_id
        and coalesce((select auth.jwt() ->> 'is_anonymous'), 'false') = 'false'
    );

create function public.miauyomi_save_library(expected_revision bigint, snapshot jsonb)
returns bigint
language plpgsql
security invoker
set search_path = ''
as $$
declare
    account_id uuid := auth.uid();
    saved_revision bigint;
begin
    if account_id is null or coalesce(auth.jwt() ->> 'is_anonymous', 'false') <> 'false' then
        raise exception 'Conta Miau authentication required' using errcode = '42501';
    end if;

    if expected_revision is null or expected_revision < 0 or snapshot is null then
        raise exception 'Invalid Miauyomi snapshot or revision' using errcode = '22023';
    end if;

    if expected_revision = 0 then
        insert into public.miauyomi_library_sync (user_id, revision, payload)
        values (account_id, 1, snapshot)
        on conflict (user_id) do nothing
        returning revision into saved_revision;
    else
        update public.miauyomi_library_sync
           set revision = revision + 1,
               payload = snapshot,
               updated_at = statement_timestamp()
         where user_id = account_id and revision = expected_revision
        returning revision into saved_revision;
    end if;

    return saved_revision;
end;
$$;

revoke all on function public.miauyomi_save_library(bigint, jsonb)
    from public, anon, authenticated, service_role;
grant execute on function public.miauyomi_save_library(bigint, jsonb) to authenticated;

commit;
