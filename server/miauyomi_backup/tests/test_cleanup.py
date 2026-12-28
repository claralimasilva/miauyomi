import unittest
from unittest.mock import Mock, call
from server.miauyomi_backup.cleanup import ExactVersionCleanup

KEY = "miauyomi-v2/00000000-0000-0000-0000-000000000001.json.gz"
VERSION = "opaque-version"
BUCKET = "fixture-private-bucket"
OWNER = "123456789012"

def listing(*items, **extra):
    return {"IsTruncated": False, "Versions": list(items), **extra}

def object_version(key=KEY, version=VERSION):
    return {"Key": key, "VersionId": version}

class CleanupTest(unittest.TestCase):
    def setUp(self):
        self.client = Mock()
        self.factory = Mock(return_value=self.client)
        self.cleanup = ExactVersionCleanup(self.factory, BUCKET, OWNER)

    def test_reconcile_exact_version_only(self):
        self.client.list_object_versions.side_effect = [
            listing(object_version(), object_version(version="another-version")),
            listing(object_version(version="another-version"),
                    object_version(key=KEY+"-other-prefix")),
        ]
        self.client.delete_object.return_value = {"VersionId": VERSION}
        self.assertTrue(self.cleanup(KEY, VERSION))
        self.client.delete_object.assert_called_once_with(
            Bucket=BUCKET, ExpectedBucketOwner=OWNER, Key=KEY, VersionId=VERSION)
        self.assertEqual(self.client.list_object_versions.call_args_list, [
            call(Bucket=BUCKET, ExpectedBucketOwner=OWNER, Prefix=KEY, MaxKeys=100),
            call(Bucket=BUCKET, ExpectedBucketOwner=OWNER, Prefix=KEY, MaxKeys=100),
        ])

    def test_absence_replay_is_noop(self):
        self.client.list_object_versions.return_value = listing(object_version(version="different"))
        self.assertTrue(self.cleanup(KEY, VERSION))
        self.client.delete_object.assert_not_called()

    def test_pagination_required_before_delete(self):
        self.client.list_object_versions.side_effect = [
            listing(object_version(version="older"), IsTruncated=True,
                    NextKeyMarker=KEY, NextVersionIdMarker="older"),
            listing(object_version()),
            listing(),
        ]
        self.client.delete_object.return_value = {"VersionId": VERSION}
        self.assertTrue(self.cleanup(KEY, VERSION))
        self.assertEqual(self.client.list_object_versions.call_args_list[1].kwargs,
            {"Bucket":BUCKET, "ExpectedBucketOwner":OWNER, "Prefix":KEY, "MaxKeys":100,
             "KeyMarker":KEY, "VersionIdMarker":"older"})

    def test_no_confirmation_for_unauthorized_or_partial_list(self):
        self.client.list_object_versions.side_effect = PermissionError("opaque")
        self.assertFalse(self.cleanup(KEY, VERSION))
        self.client.delete_object.assert_not_called()
        self.client.list_object_versions.side_effect = None
        self.client.list_object_versions.return_value = {"IsTruncated": True}
        self.assertFalse(self.cleanup(KEY, VERSION))
        self.client.delete_object.assert_not_called()

    def test_post_delete_confirmation_required(self):
        self.client.list_object_versions.return_value = listing(object_version())
        self.client.delete_object.return_value = {"VersionId": VERSION}
        self.assertFalse(self.cleanup(KEY, VERSION))
        self.client.delete_object.assert_called_once()

    def test_reject_invalid_key_version_and_marker(self):
        self.assertFalse(self.cleanup("other/" + KEY, VERSION))
        self.assertFalse(self.cleanup(KEY, "null"))
        self.factory.assert_not_called()
        self.client.list_object_versions.return_value = listing(DeleteMarkers=[object_version()])
        self.assertFalse(self.cleanup(KEY, VERSION))
        self.client.delete_object.assert_not_called()

if __name__ == "__main__":
    unittest.main()
