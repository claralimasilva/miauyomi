-- Only run against a disposable local Supabase PostgreSQL instance after migration.
\set ON_ERROR_STOP on
begin;
insert into auth.users (id) values
    ('deca0000-0000-4000-8000-000000000001'), ('deca0000-0000-4000-8000-000000000002');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"deca0000-0000-4000-8000-000000000001","role":"authenticated"}', true);
do $$
declare
    payload jsonb := '{"schema":1,"manga":[],"categories":[],"sources":[]}';
begin
    if public.miauyomi_save_library(0, payload) is distinct from 1 then raise exception 'create failed'; end if;
    if public.miauyomi_save_library(0, payload) is not null then raise exception 'duplicate create succeeded'; end if;
    if public.miauyomi_save_library(1, payload) is distinct from 2 then raise exception 'advance failed'; end if;
    if public.miauyomi_save_library(1, payload) is not null then raise exception 'stale write succeeded'; end if;
    if (select revision from public.miauyomi_library_sync) is distinct from 2 then
        raise exception 'revision mismatch';
    end if;

    begin
        perform public.miauyomi_save_library(2, payload || '{"files":[]}');
        raise exception 'extra key accepted';
    exception when check_violation then null;
    end;
    begin
        perform public.miauyomi_save_library(2, payload - 'sources');
        raise exception 'missing key accepted';
    exception when check_violation then null;
    end;
    begin
        perform public.miauyomi_save_library(2, jsonb_set(payload, '{manga}', jsonb_build_array(repeat('x', 2097152))));
        raise exception 'oversize accepted';
    exception when check_violation then null;
    end;
end $$;

select set_config('request.jwt.claims', '{"sub":"deca0000-0000-4000-8000-000000000002","role":"authenticated"}', true);
do $$
declare
    payload jsonb := '{"schema":1,"manga":[],"categories":[],"sources":[]}';
begin
    if exists (select from public.miauyomi_library_sync) then raise exception 'read leaked'; end if;
    if public.miauyomi_save_library(2, payload) is not null then raise exception 'write leaked'; end if;
    begin
        insert into public.miauyomi_library_sync (user_id, revision, payload)
        values ('deca0000-0000-4000-8000-000000000001', 1, payload);
        raise exception 'cross-account insert accepted';
    exception when insufficient_privilege then null;
    end;
    if public.miauyomi_save_library(0, payload) is distinct from 1 then raise exception 'second account failed'; end if;
end $$;

select set_config('request.jwt.claims', '{"sub":"deca0000-0000-4000-8000-000000000002","role":"authenticated","is_anonymous":true}', true);
do $$
begin
    if exists (select from public.miauyomi_library_sync) then raise exception 'anonymous sign-in read leaked'; end if;
    begin
        perform public.miauyomi_save_library(1, '{"schema":1,"manga":[],"categories":[],"sources":[]}');
        raise exception 'anonymous sign-in write accepted';
    exception when insufficient_privilege then null;
    end;
end $$;

reset role;
set local role anon;
do $$
begin
    if has_table_privilege(current_user, 'public.miauyomi_library_sync', 'select')
        or has_function_privilege(current_user, 'public.miauyomi_save_library(bigint,jsonb)', 'execute')
    then raise exception 'unauthenticated privilege granted'; end if;
end $$;

reset role;
delete from auth.users where id = 'deca0000-0000-4000-8000-000000000001';
do $$
begin
    if exists (
        select from public.miauyomi_library_sync where user_id = 'deca0000-0000-4000-8000-000000000001'
    ) then raise exception 'account deletion did not cascade'; end if;
end $$;
rollback;
