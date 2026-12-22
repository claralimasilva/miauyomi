import unittest
from mirror_miauyomi_release import plan, version

TAG = "v2.0.2"
NAME = "Miauyomi-v2.0.2.apk"
EXPECTED = {NAME: (12, "sha256:" + "a" * 64)}

def release(draft=False, assets=None):
    return {"tag_name": "miauyomi-" + TAG, "draft": draft, "prerelease": False, "body": "owned",
            "assets": [{"name": NAME, "state": "uploaded", "size": 12, "digest": EXPECTED[NAME][1]}] if assets is None else assets}

class MirrorPlanTest(unittest.TestCase):
    def test_exact_release_idempotent(self):
        self.assertEqual(plan(release(), TAG, EXPECTED), set())

    def test_resume_owned_draft_only(self):
        self.assertEqual(plan(release(True, []), TAG, EXPECTED, "owned"), {NAME})
        with self.assertRaises(ValueError):
            plan(release(True, []), TAG, EXPECTED, "other")

    def test_refuses_incomplete_or_altered_public(self):
        with self.assertRaises(ValueError):
            plan(release(False, []), TAG, EXPECTED)
        bad = release()
        bad["assets"][0]["digest"] = "sha256:" + "b" * 64
        with self.assertRaises(ValueError):
            plan(bad, TAG, EXPECTED)
        extra = release()
        extra["assets"].append({"name": "debug.apk"})
        with self.assertRaises(ValueError):
            plan(extra, TAG, EXPECTED)

    def test_refuses_preview(self):
        with self.assertRaises(ValueError):
            version("v2.0.2-preview")
        bad = release()
        bad["prerelease"] = True
        with self.assertRaises(ValueError):
            plan(bad, TAG, EXPECTED)

if __name__ == "__main__":
    unittest.main()
