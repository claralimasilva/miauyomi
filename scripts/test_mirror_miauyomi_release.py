import unittest
from unittest.mock import patch

from mirror_miauyomi_release import wait_for_release

class ReleaseVisibilityTest(unittest.TestCase):
    def test_wait_for_draft_when_listing_lags(self):
        draft = {"draft": True}
        with patch("mirror_miauyomi_release.lookup", side_effect=[None, None, draft]) as lookup, patch("mirror_miauyomi_release.time.sleep") as sleep:
            self.assertEqual(wait_for_release("repo", "v2.0.3", lambda r: r["draft"], "missing"), draft)
            self.assertEqual(lookup.call_count, 3)
            self.assertEqual([c.args[0] for c in sleep.call_args_list], [1, 2])

    def test_bound_wait_when_not_visible(self):
        with patch("mirror_miauyomi_release.lookup", return_value=None) as lookup, patch("mirror_miauyomi_release.time.sleep"):
            with self.assertRaisesRegex(ValueError, "missing"):
                wait_for_release("repo", "v2.0.3", lambda r: r["draft"], "missing")
            self.assertEqual(lookup.call_count, 7)

    def test_mismatched_payload_fails_without_writing(self):
        with patch("mirror_miauyomi_release.lookup", return_value={"draft": True}) as lookup:
            def invalid(_):
                raise ValueError("Asset digest/size mismatch")
            with self.assertRaisesRegex(ValueError, "digest"):
                wait_for_release("repo", "v2.0.3", invalid, "missing")
            self.assertEqual(lookup.call_count, 1)

if __name__ == "__main__":
    unittest.main()
