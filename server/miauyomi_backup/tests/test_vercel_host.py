import unittest
from contextlib import redirect_stdout
from io import StringIO
from datetime import datetime, timedelta, timezone
import json
from pathlib import Path
from unittest.mock import MagicMock, Mock, call
from server.miauyomi_backup.vercel_host import make_app, allowed, open_database
from server.miauyomi_backup.security import report_unavailable

class HostTest(unittest.TestCase):
    def call(self, app, path="/v2/miauyomi/backups/head"):
        start = Mock()
        body = b"".join(app({"REQUEST_METHOD": "GET", "PATH_INFO": path}, start))
        return start.call_args.args[0], body

    def test_default_off_no_dependencies(self):
        loader = Mock(side_effect=AssertionError("provider touched"))
        self.assertEqual(self.call(make_app({}, load=loader)),
                         ("503 Service Unavailable", b'{"error":"disabled"}'))
        loader.assert_not_called()

    def test_missing_config_and_preview_do_not_load(self):
        loader = Mock(side_effect=AssertionError("provider touched"))
        for env in ("production", "preview"):
            app = make_app({"VERCEL":"1","VERCEL_ENV":env,
                "MIAUYOMI_BACKUP_ENABLED":"true",
                "MIAUYOMI_BACKUP_DATABASE_URL":"postgres://secret"}, load=loader)
            self.assertEqual(self.call(app),
                             ("503 Service Unavailable", b'{"error":"unavailable"}'))
        loader.assert_not_called()

    def test_non_gateway_path_is_not_mounted(self):
        self.assertEqual(self.call(make_app({}), "/version.json"),
                         ("404 Not Found", b'{"error":"not_found"}'))
        self.assertFalse(allowed({"REQUEST_METHOD":"GET",
            "PATH_INFO":"/v2/miauyomi/backups/invalid"}))
        self.assertTrue(allowed({"REQUEST_METHOD":"POST",
            "PATH_INFO":"/v2/miauyomi/backups/00000000-0000-0000-0000-000000000001/commit"}))

    def configured(self):
        account = "123456789012"  # synthetic only
        client = "00000000-0000-0000-0000-000000000003"
        role = f"arn:aws:iam::{account}:role/MiauyomiGateway"
        key = {"kid": "fixture-key", "alg": "RS256", "kty": "RSA", "n": "synthetic", "e": "AQAB"}
        settings = {"VERCEL": "1", "VERCEL_ENV": "production",
                    "MIAUYOMI_BACKUP_ENABLED": "true"}
        values = {
            "DATABASE_URL": "postgresql://fixture:fake-password@db.invalid/fixture",
            "DATABASE_CA_PEM": "fixture CA",
            "SUPABASE_URL": "https://fixture.supabase.co",
            "OAUTH_CLIENT_ID": client,
            "PILOT_OWNER": "00000000-0000-0000-0000-000000000001",
            "JWKS_JSON": json.dumps({"keys": [key]}),
            "AWS_BUCKET": "fixture-private-bucket", "AWS_OWNER": account,
            "AWS_REGION": "us-east-2", "AWS_ROLE_ARN": role, "MAX_COMMITTED": "3",
        }
        settings.update({"MIAUYOMI_BACKUP_" + k: v for k, v in values.items()})
        env = {"REQUEST_METHOD": "GET", "PATH_INFO": "/v2/miauyomi/backups/head",
               "HTTP_X_VERCEL_OIDC_TOKEN": "synthetic.vercel.token",
               "HTTP_AUTHORIZATION": "Bearer synthetic.conta.token"}
        jwt = Mock()
        jwt.exceptions.InvalidTokenError = type("SyntheticInvalidToken", (Exception,), {})
        jwt.get_unverified_header.return_value = {"kid": "fixture-key", "alg": "RS256"}
        jwt.decode.return_value = {
            "sub": "00000000-0000-0000-0000-000000000001",
            "session_id": "00000000-0000-0000-0000-000000000002",
            "client_id": client, "exp": 2147483647, "is_anonymous": False,
        }
        boto, pg, config = Mock(), Mock(), Mock()
        sts, s3 = Mock(), Mock()
        boto.client.side_effect = [sts, s3]
        sts.assume_role_with_web_identity.return_value = {"Credentials": {
            "AccessKeyId": "synthetic-access", "SecretAccessKey": "synthetic-secret",
            "SessionToken": "synthetic-session",
            "Expiration": datetime.now(timezone.utc) + timedelta(minutes=15),
        }}
        load = Mock(return_value=(boto, jwt, pg, "UNSIGNED", config))
        return settings, values, env, boto, jwt, pg, config, sts, s3, load

    def test_configured_gateway_uses_request_oidc_and_explicit_temporary_credentials(self):
        settings, values, env, boto, jwt, pg, config, sts, s3, load = self.configured()
        def forwarded(environ, start):
            start("200 OK", [])
            return [b'{"activeId":null}']
        gateway = Mock(side_effect=forwarded)
        compose = Mock(return_value=gateway)
        start = Mock()
        body = b"".join(make_app(settings, load=load, compose=compose)(env, start))
        self.assertEqual(body, b'{"activeId":null}')
        start.assert_called_once_with("200 OK", [])
        gateway.assert_called_once_with(env, start)
        sts.assume_role_with_web_identity.assert_called_once_with(
            RoleArn=values["AWS_ROLE_ARN"], RoleSessionName="MiauyomiGateway",
            WebIdentityToken=env["HTTP_X_VERCEL_OIDC_TOKEN"], DurationSeconds=900)
        self.assertEqual(config.call_args_list, [
            call(signature_version="UNSIGNED", connect_timeout=3, read_timeout=8,
                 retries={"total_max_attempts": 1}),
            call(signature_version="s3v4", s3={"addressing_style": "virtual"},
                 connect_timeout=3, read_timeout=15, retries={"total_max_attempts": 1}),
        ])
        self.assertEqual(boto.client.call_args_list, [
            call("sts", region_name="us-east-2",
                 endpoint_url="https://sts.us-east-2.amazonaws.com",
                 aws_access_key_id="unused", aws_secret_access_key="unused",
                 config=config.return_value),
            call("s3", region_name="us-east-2",
                 endpoint_url="https://s3.us-east-2.amazonaws.com",
                 aws_access_key_id="synthetic-access", aws_secret_access_key="synthetic-secret",
                 aws_session_token="synthetic-session", config=config.return_value),
        ])
        jwt.decode.assert_called_once()
        self.assertEqual(jwt.decode.call_args.args[0], env["HTTP_AUTHORIZATION"][7:])
        self.assertEqual(jwt.decode.call_args.kwargs["issuer"], values["SUPABASE_URL"] + "/auth/v1")
        self.assertEqual(jwt.decode.call_args.kwargs["audience"], "authenticated")
        self.assertEqual(compose.call_count, 1)
        kwargs = compose.call_args.kwargs
        self.assertEqual(set(kwargs), {"enabled", "connect", "jwt_module", "signing_keys",
            "supabase_url", "oauth_client_id", "pilot_owner", "s3", "bucket", "region",
            "expected_bucket_owner", "max_committed"})
        self.assertIs(kwargs["enabled"], True)
        self.assertIs(kwargs["s3"], s3)
        self.assertIs(kwargs["jwt_module"], jwt)
        self.assertEqual(kwargs["bucket"], values["AWS_BUCKET"])
        self.assertEqual(kwargs["region"], "us-east-2")
        self.assertEqual(kwargs["expected_bucket_owner"], values["AWS_OWNER"])
        self.assertEqual(kwargs["oauth_client_id"], values["OAUTH_CLIENT_ID"])
        self.assertEqual(kwargs["pilot_owner"], values["PILOT_OWNER"])
        self.assertEqual(kwargs["supabase_url"], values["SUPABASE_URL"])
        self.assertEqual(kwargs["max_committed"], 3)
        self.assertEqual(kwargs["signing_keys"], {"fixture-key": ("RS256", jwt.PyJWK.from_dict.return_value.key)})
        pg.connect.assert_not_called()
        connection = MagicMock()
        cursor = connection.cursor.return_value.__enter__.return_value
        cursor.fetchone.return_value = ("miauyomi_backup_gateway_login",) * 2
        def connect(dsn, **options):
            self.assertEqual(dsn, values["DATABASE_URL"])
            self.assertEqual(options["sslmode"], "verify-full")
            self.assertEqual(options["gssencmode"], "disable")
            self.assertEqual(options["connect_timeout"], 5)
            self.assertEqual(Path(options["sslrootcert"]).read_text(), values["DATABASE_CA_PEM"])
            return connection
        pg.connect.side_effect = connect
        self.assertIs(kwargs["connect"](), connection)
        self.assertFalse(Path(pg.connect.call_args.kwargs["sslrootcert"]).exists())
        self.assertIn(call("set local role miauyomi_backup_runtime"), cursor.execute.call_args_list)

    def test_wrong_database_login_closes_connection(self):
        pg = MagicMock()
        connection = pg.connect.return_value
        cursor = connection.cursor.return_value.__enter__.return_value
        cursor.fetchone.return_value = ("postgres", "postgres")
        with self.assertRaisesRegex(ValueError, "unexpected database login"):
            open_database(pg, {"DATABASE_URL": "fixture", "DATABASE_CA_PEM": "fixture"})
        connection.close.assert_called_once()
        self.assertNotIn(call("set local role miauyomi_backup_runtime"), cursor.execute.call_args_list)

    def test_invalid_conta_miau_jwt_never_calls_sts(self):
        settings, _, env, boto, jwt, pg, _, sts, _, load = self.configured()
        jwt.decode.side_effect = jwt.exceptions.InvalidTokenError("synthetic-secret-error")
        compose, start = Mock(), Mock()
        body = b"".join(make_app(settings, load=load, compose=compose)(env, start))
        self.assertEqual(body, b'{"error":"denied"}')
        self.assertEqual(start.call_args.args[0], "403 Forbidden")
        boto.client.assert_not_called()
        sts.assume_role_with_web_identity.assert_not_called()
        pg.connect.assert_not_called()
        compose.assert_not_called()

    def test_required_single_pilot_owner_is_fail_closed_before_loading(self):
        for invalid in (None, "", "00000000-0000-0000-0000-000000000000",
                        "AAAAAAAA-0000-0000-0000-000000000001",
                        "00000000-0000-0000-0000-000000000001,00000000-0000-0000-0000-000000000002"):
            with self.subTest(owner=invalid):
                settings, _, env, boto, _, pg, _, sts, _, load = self.configured()
                name = "MIAUYOMI_BACKUP_PILOT_OWNER"
                if invalid is None:
                    del settings[name]
                else:
                    settings[name] = invalid
                compose, start = Mock(), Mock()
                body = b"".join(make_app(settings, load=load, compose=compose)(env, start))
                self.assertEqual(body, b'{"error":"unavailable"}')
                self.assertEqual(start.call_args.args[0], "503 Service Unavailable")
                load.assert_not_called()
                boto.client.assert_not_called()
                sts.assume_role_with_web_identity.assert_not_called()
                pg.connect.assert_not_called()
                compose.assert_not_called()

    def test_valid_other_owner_denied_before_any_storage_or_database_on_all_routes(self):
        identity = "00000000-0000-0000-0000-000000000004"
        routes = [
            ("GET", "/v2/miauyomi/backups/head"),
            ("POST", "/v2/miauyomi/backups/reserve"),
            ("GET", f"/v2/miauyomi/backups/{identity}"),
            ("POST", f"/v2/miauyomi/backups/{identity}/commit"),
            ("POST", f"/v2/miauyomi/backups/{identity}/download"),
            ("POST", f"/v2/miauyomi/backups/{identity}/recover-upload"),
        ]
        for method, path in routes:
            with self.subTest(method=method, path=path):
                settings, _, env, boto, jwt, pg, _, sts, _, load = self.configured()
                jwt.decode.return_value["sub"] = identity
                env.update(REQUEST_METHOD=method, PATH_INFO=path)
                compose, start = Mock(), Mock()
                body = b"".join(make_app(settings, load=load, compose=compose)(env, start))
                self.assertEqual(body, b'{"error":"denied"}')
                self.assertEqual(start.call_args.args[0], "403 Forbidden")
                jwt.decode.assert_called_once()
                boto.client.assert_not_called()
                sts.assume_role_with_web_identity.assert_not_called()
                pg.connect.assert_not_called()
                compose.assert_not_called()

    def test_opt_in_cleanup_uses_separate_lazy_role(self):
        settings, values, env, boto, jwt, pg, config, sts, s3, load = self.configured()
        cleanup_role = f"arn:aws:iam::{values['AWS_OWNER']}:role/MiauyomiBackupCleanup"
        settings.update({"MIAUYOMI_BACKUP_RETENTION_ENABLED": "true",
            "MIAUYOMI_BACKUP_MAX_COMMITTED": "4",
            "MIAUYOMI_BACKUP_CLEANUP_ROLE_ARN": cleanup_role,
            "MIAUYOMI_BACKUP_CLEANUP_GRACE_SECONDS": "120"})
        clean = Mock()
        clean.list_object_versions.return_value = {"IsTruncated": False}
        boto.client.side_effect = [sts, s3, clean]
        sts.assume_role_with_web_identity.side_effect = [
            sts.assume_role_with_web_identity.return_value,
            {"Credentials": {"AccessKeyId": "clean-access", "SecretAccessKey": "clean-secret",
              "SessionToken": "clean-session", "Expiration": datetime.now(timezone.utc) + timedelta(minutes=15)}},
        ]
        gateway = Mock(return_value=[b"ok"])
        compose = Mock(return_value=gateway)
        self.assertEqual(b"".join(make_app(settings, load=load, compose=compose)(env, Mock())), b"ok")
        self.assertEqual(sts.assume_role_with_web_identity.call_count, 1)
        self.assertEqual(boto.client.call_count, 2)
        kwargs = compose.call_args.kwargs
        self.assertEqual(kwargs["retain_latest"], 3)
        self.assertEqual(kwargs["max_committed"], 4)
        self.assertEqual(kwargs["cleanup_grace_seconds"], 120)
        key = "miauyomi-v2/00000000-0000-0000-0000-000000000001.json.gz"
        self.assertTrue(kwargs["cleanup_version"](key, "opaque-version"))
        self.assertEqual(sts.assume_role_with_web_identity.call_args, call(
            RoleArn=cleanup_role, RoleSessionName="MiauyomiBackupCleanup",
            WebIdentityToken=env["HTTP_X_VERCEL_OIDC_TOKEN"], DurationSeconds=900))
        self.assertEqual(boto.client.call_args.kwargs["aws_access_key_id"], "clean-access")
        self.assertEqual(boto.client.call_args.kwargs["aws_secret_access_key"], "clean-secret")
        self.assertEqual(boto.client.call_args.kwargs["aws_session_token"], "clean-session")
        clean.delete_object.assert_not_called()
        s3.delete_object.assert_not_called()

    def test_diagnostics_fixed_stages_only_and_response_unchanged(self):
        for stage in ("host_config", "host_oidc", "host_dependencies", "host_jwks",
                      "host_jwt", "host_sts", "host_s3_client", "host_compose", "s3_versioning",
                      "db_connect_tls", "db_role", "db_scope", "db_session_fence",
                      "db_clock", "db_transaction"):
            with self.subTest(stage=stage):
                settings, _, env, boto, jwt, pg, _, sts, s3, load = self.configured()
                secret = "fixture-password https://example.invalid/?token=synthetic-secret"
                failure = RuntimeError(secret)
                s3.get_bucket_versioning.return_value = {"Status": "Enabled"}
                connection = MagicMock()
                cursor = connection.cursor.return_value.__enter__.return_value
                cursor.fetchone.side_effect = [
                    ("miauyomi_backup_gateway_login",) * 2,
                    ("00000000-0000-0000-0000-000000000004", 1, 0, None),
                    (True,), (datetime.now(timezone.utc),),
                ]
                pg.connect.return_value = connection
                if stage == "host_config":
                    del settings["MIAUYOMI_BACKUP_DATABASE_URL"]
                elif stage == "host_oidc":
                    del env["HTTP_X_VERCEL_OIDC_TOKEN"]
                elif stage == "host_dependencies":
                    load.side_effect = failure
                elif stage == "host_jwks":
                    jwt.PyJWK.from_dict.side_effect = failure
                elif stage == "host_jwt":
                    jwt.decode.side_effect = failure
                elif stage == "host_sts":
                    sts.assume_role_with_web_identity.side_effect = failure
                elif stage == "host_s3_client":
                    boto.client.side_effect = [sts, failure]
                elif stage == "s3_versioning":
                    s3.get_bucket_versioning.side_effect = failure
                elif stage == "db_connect_tls":
                    pg.connect.side_effect = failure
                elif stage == "db_role":
                    cursor.execute.side_effect = failure
                elif stage in ("db_scope", "db_session_fence", "db_clock"):
                    needle = {"db_scope":"from miauyomi_backup_v2.scope",
                              "db_session_fence":"lock_live_session",
                              "db_clock":"select clock_timestamp()"}[stage]
                    def execute(sql, *args):
                        if needle in sql:
                            raise failure
                    cursor.execute.side_effect = execute
                elif stage == "db_transaction":
                    connection.__exit__.side_effect = failure
                start = Mock()
                logs = StringIO()
                with redirect_stdout(logs):
                    if stage == "host_compose":
                        app = make_app(settings, load=load, compose=Mock(side_effect=failure))
                    else:
                        app = make_app(settings, load=load)
                    body = b"".join(app(env, start))
                self.assertEqual(start.call_args.args[0], "503 Service Unavailable")
                self.assertEqual(body, b'{"error":"unavailable"}')
                lines = logs.getvalue().splitlines()
                self.assertIn("miauyomi_backup_failure stage=" + stage, lines)
                permitted = {"miauyomi_backup_failure stage=" + item
                             for item in (stage, "host_compose", "http_operation")}
                if stage == "s3_versioning":
                    permitted.add("miauyomi_backup_s3_versioning detail=other code=none http=none")
                self.assertTrue(all(line in permitted for line in lines), lines)
                self.assertNotIn(secret, logs.getvalue())

    def test_diagnostic_no_untrusted_stage_or_off_or_denied_logging(self):
        settings, _, env, boto, jwt, _, _, _, _, load = self.configured()
        logs = StringIO()
        with redirect_stdout(logs):
            report_unavailable("untrusted fixture secret")
            self.assertEqual(self.call(make_app({}, load=load)),
                             ("503 Service Unavailable", b'{"error":"disabled"}'))
            jwt.decode.return_value["sub"] = "00000000-0000-0000-0000-000000000005"
            start = Mock()
            body = b"".join(make_app(settings, load=load)(env, start))
            self.assertEqual(start.call_args.args[0], "403 Forbidden")
            self.assertEqual(body, b'{"error":"denied"}')
        self.assertEqual(logs.getvalue(), "")
        boto.client.assert_not_called()


if __name__ == "__main__":
    unittest.main()
