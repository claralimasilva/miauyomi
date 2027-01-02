-- Reviewed provisioning input only. Apply after schema.sql and
-- session_fence.sql, in a separate authorized change while the gateway is OFF.
begin;

-- Start sealed. Set a SCRAM credential and enable LOGIN separately through
-- approved database administration. Never write a credential in this file.
create role miauyomi_backup_gateway_login
    nologin noinherit nosuperuser nocreatedb nocreaterole noreplication nobypassrls;
grant miauyomi_backup_runtime to miauyomi_backup_gateway_login with inherit false, set true;

grant select (owner, generation, consent_epoch, consent, revision, active),
      update (revision, active) on miauyomi_backup_v2.scope to miauyomi_backup_runtime;
grant select on miauyomi_backup_v2.ledger to miauyomi_backup_runtime;
grant insert (id, owner, generation, consent_epoch, session_id, request_id,
              expected_revision, packed_bytes, digest, object_key),
      update (upload_until, version_id, committed_revision, download_until, retired_at, purged_at)
    on miauyomi_backup_v2.ledger to miauyomi_backup_runtime;

commit;
