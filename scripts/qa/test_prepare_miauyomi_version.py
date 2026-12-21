import unittest

from prepare_miauyomi_version import plan


def gradle(name, code):
    return f'android {{\n    versionCode = {code}\n    versionName = "{name}"\n}}\n'


class PreparePatchVersionTest(unittest.TestCase):
    def test_increments_patch_and_code_together(self):
        base = gradle("2.0.0", 83)
        updated, metadata = plan(base, base, "miauyomi-v2.0.0")
        self.assertEqual(updated, gradle("2.0.1", 84))
        self.assertEqual(metadata, {
            "tag": "miauyomi-v2.0.1", "versionName": "2.0.1", "versionCode": 84
        })

    def test_fails_on_pending_version_or_tag_mismatch(self):
        for new, tag in [("2.0.1", "miauyomi-v2.0.0"), ("2.0.0", "miauyomi-v2.0.1")]:
            with self.subTest(new=new, tag=tag), self.assertRaises(ValueError):
                plan(gradle(new, 83), gradle("2.0.0", 83), tag)

    def test_rejects_non_monotonic_or_duplicate_code(self):
        for current in (gradle("2.0.0", 82), gradle("2.0.0", 83) + "versionCode = 83\n"):
            with self.subTest(current=current), self.assertRaises(ValueError):
                plan(current, gradle("2.0.0", 83), "miauyomi-v2.0.0")
