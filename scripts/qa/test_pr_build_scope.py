import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from pr_build_scope import BACKUP_WORKFLOW, changed_paths, covered_backup_paths, needs_android


class ScopeTest(unittest.TestCase):
    def setUp(self):
        self.coverage = covered_backup_paths(
            "      - 'supabase/tests/large_backup/**'\n"
            "      - 'server/miauyomi_backup/**'\n"
        )

    def test_backend_with_own_checks_skips_android(self):
        self.assertFalse(needs_android(
            ["server/miauyomi_backup/test.py", "supabase/tests/large_backup/test_protocol.py",
             BACKUP_WORKFLOW, "docs/backup.md"], self.coverage
        ))

    def test_mixed_android_and_backend_requires_android(self):
        self.assertTrue(needs_android(
            ["server/miauyomi_backup/test.py", "app/src/main/AndroidManifest.xml"], self.coverage
        ))

    def test_unknown_or_uncovered_paths_never_skip(self):
        for path in ["server/other/test.py", "server/miauyomi_backup/test.py",
                     ".agents/environment.json", "build.gradle.kts", "gradle/libs.versions.toml",
                     ".github/workflows/build_pull_request.yml", "app/src/main/res/a.xml",
                     "domain/src/Test.kt", "app/src/main/assets/license.md", "scripts/qa/test_other.py"]:
            with self.subTest(path=path):
                self.assertTrue(needs_android([path], set()))
        self.assertTrue(needs_android([], self.coverage))

    def test_dedicated_path_must_be_present(self):
        self.assertEqual(covered_backup_paths("      - 'supabase/tests/large_backup/**'\n"),
                         {"supabase/tests/large_backup/"})
        self.assertEqual(covered_backup_paths("# - 'server/miauyomi_backup/**'\n"), set())

    def test_docs_only_skips_android(self):
        self.assertFalse(needs_android(["README.md", "docs/guide.png"], set()))

    def test_rename_preserves_android_source_path(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            def git(*args):
                return subprocess.check_output(["git", "-C", directory, *args], stderr=subprocess.DEVNULL).decode().strip()
            git("init", "-q")
            git("config", "user.email", "fixture@example.invalid")
            git("config", "user.name", "Fixture")
            (root / "app").mkdir()
            (root / "app/File.kt").write_text("fixture")
            git("add", ".")
            git("commit", "-qm", "base")
            base = git("rev-parse", "HEAD")
            (root / "docs").mkdir()
            git("mv", "app/File.kt", "docs/File.kt")
            git("commit", "-qm", "rename")
            paths = changed_paths(base, directory)
            self.assertEqual(set(paths), {"app/File.kt", "docs/File.kt"})
            self.assertTrue(needs_android(paths, self.coverage))

    def test_bad_base_or_git_failure_does_not_produce_skip(self):
        with self.assertRaises(ValueError):
            changed_paths("--not-a-sha")
        with patch("pr_build_scope.subprocess.run", side_effect=subprocess.CalledProcessError(1, "git")):
            with self.assertRaises(subprocess.CalledProcessError):
                changed_paths("1" * 40)


if __name__ == "__main__":
    unittest.main()
