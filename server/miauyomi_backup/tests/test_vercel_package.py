"""Exercise the assembled Vercel source in a disposable directory, without credentials."""
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

from server.miauyomi_backup.prepare_vercel import assemble, FUNCTION, PREFIX, SITE


class VercelPackageTest(unittest.TestCase):
    def test_real_packager_preserves_site_and_dispatches_only_off_routes(self):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            site = root / "site"
            headers = {"headers": [{"source": "/(.*)", "headers": [
                {"key": "X-Content-Type-Options", "value": "nosniff"},
                {"key": "Referrer-Policy", "value": "no-referrer"},
                {"key": "Content-Security-Policy", "value": "default-src 'self'"},
            ]}]}
            assets = {name: ("fixture:" + name).encode() + b"\x00\xff" for name in SITE}
            assets["vercel.json"] = json.dumps(headers).encode()
            manifest = {name: hashlib.sha1(data, usedforsecurity=False).hexdigest()
                        for name, data in assets.items()}
            for name, data in assets.items():
                path = site / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(data)

            output = root / "package"
            with self.assertRaisesRegex(ValueError, "verified source deployment"):
                assemble(site, output)
            self.assertFalse(output.exists())
            assemble(site, output, manifest=manifest)

            public = output / "public"
            self.assertEqual({p.relative_to(public).as_posix(): p.read_bytes()
                              for p in public.rglob("*") if p.is_file()},
                             {k: v for k, v in assets.items() if k != "vercel.json"})
            self.assertEqual((output / "site-source/vercel.json").read_bytes(), assets["vercel.json"])
            self.assertFalse(list(output.rglob("*.sql")))
            self.assertFalse(list(output.rglob(".env*")))

            config = json.loads((output / "vercel.json").read_bytes())
            self.assertEqual(config["outputDirectory"], "public")
            self.assertEqual(config["routes"][0], {
                "src": "/(.*)", "continue": True,
                "headers": {h["key"]: h["value"] for h in headers["headers"][0]["headers"]},
            })
            routes = config["routes"][1:]

            def route(method, path):
                for rule in routes:
                    if rule.get("handle") == "filesystem":
                        return path if (public / path.lstrip("/")).is_file() else 404
                    if re.fullmatch(rule["src"], path) and method in rule.get("methods", [method]):
                        return rule.get("dest", rule.get("status"))
                return 404

            self.assertEqual(route("GET", "/"), "/index.html")
            for name in assets.keys() - {"vercel.json"}:
                self.assertEqual(route("GET", "/" + name), "/" + name)
            for path in ["/version.json", "/vercel.json", "/site-source/vercel.json",
                         "/requirements.txt", "/server/miauyomi_backup/http.py", FUNCTION,
                         FUNCTION + ".py", PREFIX + "/bad"]:
                self.assertEqual(route("GET", path), 404)

            snapshot = PREFIX + "/00000000-0000-0000-0000-000000000001"
            expected = [("GET", PREFIX + "/head"), ("POST", PREFIX + "/reserve"),
                        ("GET", snapshot), ("POST", snapshot + "/commit"),
                        ("POST", snapshot + "/download"), ("POST", snapshot + "/recover-upload")]
            for method, path in expected:
                self.assertEqual(route(method, path), FUNCTION)
                self.assertEqual(route("POST" if method == "GET" else "GET", path), 404)
                self.assertEqual(route(method, path + "/"), 404)

            # Use the packaged entrypoint in a new interpreter to catch missing
            # packaged imports. The fixture supplies the original request path.
            result = subprocess.run([sys.executable, "-B", "-c", """
import json, runpy, sys
module = runpy.run_path("api/miauyomi_backup.py")
for method, path in json.loads(sys.argv[1]):
    result = []
    response = module["app"]({"REQUEST_METHOD": method, "PATH_INFO": path},
                             lambda status, headers: result.extend((status, dict(headers))))
    assert result[0] == "503 Service Unavailable", result
    assert result[1]["Cache-Control"] == "no-store", result
    assert json.loads(b"".join(response)) == {"error": "disabled"}
""", json.dumps(expected)], cwd=output, env={}, capture_output=True, text=True, timeout=15)
            self.assertEqual(result.returncode, 0, result.stderr)


if __name__ == "__main__":
    unittest.main()
