"""Opt-in exact-version cleanup port; no storage calls while unconfigured."""
import re
from .security import canonical_uuid, opaque_version

_KEY = re.compile(r"miauyomi-v2/([0-9a-f-]{36})\.json\.gz")
MAX_PAGES = 5


class ExactVersionCleanup:
    """Called only after MetadataPlane confirms retirement and grace under locks.

    This is not an HTTP endpoint. A dedicated, request-bound role supplies the
    client. No key-only delete, anonymous prefix listing, or implicit GC.
    """
    def __init__(self, client_factory, bucket, expected_owner):
        self.client_factory = client_factory
        self.bucket = bucket
        self.owner = expected_owner

    def _presence(self, client, key, version):
        params = {"Bucket": self.bucket, "ExpectedBucketOwner": self.owner,
                  "Prefix": key, "MaxKeys": 100}
        seen_markers = set()
        found = False
        for _ in range(MAX_PAGES):
            result = client.list_object_versions(**params)
            if type(result.get("IsTruncated")) is not bool:
                raise ValueError("ambiguous listing")
            for field in ("Versions", "DeleteMarkers"):
                items = result.get(field, [])
                if type(items) is not list:
                    raise ValueError("ambiguous listing")
                for item in items:
                    returned_key, returned_version = item["Key"], item["VersionId"]
                    if (not isinstance(returned_key, str) or not returned_key.startswith(key)
                            or not isinstance(returned_version, str) or not returned_version):
                        raise ValueError("unexpected listing")
                    if returned_key == key and returned_version == version:
                        if field != "Versions" or found:
                            raise ValueError("ambiguous object identity")
                        found = True
            if not result["IsTruncated"]:
                return found
            marker = (result.get("NextKeyMarker"), result.get("NextVersionIdMarker"))
            if (not all(isinstance(part, str) and part for part in marker)
                    or marker in seen_markers or not marker[0].startswith(key)):
                raise ValueError("ambiguous pagination")
            seen_markers.add(marker)
            params["KeyMarker"], params["VersionIdMarker"] = marker
        raise ValueError("listing limit")

    def __call__(self, key, version):
        try:
            match = _KEY.fullmatch(key)
            if not match:
                return False
            canonical_uuid(match[1])
            opaque_version(version)
            client = self.client_factory()
            # Absence confirmed by a complete authorized listing makes replay
            # safe even if a previous delete succeeded but its SQL rolled back.
            if not self._presence(client, key, version):
                return True
            response = client.delete_object(Bucket=self.bucket, Key=key,
                VersionId=version, ExpectedBucketOwner=self.owner)
            if response.get("DeleteMarker") is True or response.get("VersionId") != version:
                return False
            return not self._presence(client, key, version)
        except Exception:
            # Access denied, timeout, malformed/partial listing: no confirmation.
            # Do not expose provider errors or retry here.
            return False
