import unittest
from unittest.mock import Mock
from server.miauyomi_backup.vercel_host import make_app, allowed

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

if __name__ == "__main__":
    unittest.main()
