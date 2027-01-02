"""Offline diagnostics only: no boto3 dependency, account, or network."""
import contextlib
import io
import sys
import types
import unittest
from unittest.mock import Mock, patch

from server.miauyomi_backup.runtime import _require_versioned_bucket


class _SDK(Exception):
    pass


class _ClientError(Exception):
    def __init__(self, response):
        super().__init__("fixture private value")
        self.response = response


class VersioningDiagnostics(unittest.TestCase):
    def setUp(self):
        self.errors = types.ModuleType("botocore.exceptions")
        self.errors.ClientError = _ClientError
        self.errors.BotoCoreError = _SDK
        for name in ("ParamValidationError", "EndpointResolutionError", "ConnectTimeoutError",
                     "ReadTimeoutError", "SSLError", "ProxyConnectionError",
                     "EndpointConnectionError", "NoCredentialsError",
                     "PartialCredentialsError", "CredentialRetrievalError"):
            setattr(self.errors, name, type(name, (_SDK,), {}))
        self.botocore = types.ModuleType("botocore")
        self.botocore.exceptions = self.errors

    def run_case(self, *, response=None, error=None, expected=None):
        s3 = Mock()
        s3.get_bucket_versioning.return_value = response
        s3.get_bucket_versioning.side_effect = error
        logs = io.StringIO()
        with patch.dict(sys.modules, {"botocore": self.botocore,
                                      "botocore.exceptions": self.errors}), contextlib.redirect_stdout(logs):
            if error:
                with self.assertRaises(type(error)) as caught:
                    _require_versioned_bucket(s3, "fixture-bucket", "123456789012")
                self.assertIs(caught.exception, error)
            elif expected:
                with self.assertRaises(ValueError):
                    _require_versioned_bucket(s3, "fixture-bucket", "123456789012")
            else:
                _require_versioned_bucket(s3, "fixture-bucket", "123456789012")
        s3.get_bucket_versioning.assert_called_once_with(
            Bucket="fixture-bucket", ExpectedBucketOwner="123456789012")
        if expected:
            self.assertEqual(logs.getvalue(),
                "miauyomi_backup_failure stage=s3_versioning\n"
                "miauyomi_backup_s3_versioning " + expected + "\n")
        else:
            self.assertEqual(logs.getvalue(), "")

    def test_enabled_unchanged(self):
        self.run_case(response={"Status": "Enabled"})

    def test_not_versioned_or_malformed(self):
        for response, detail in (({}, "status_absent"), ({"Status":"Suspended"}, "status_suspended"),
                                 ({"Status":"private value"}, "status_other"), ([], "malformed_response")):
            with self.subTest(detail=detail):
                self.run_case(response=response, expected=f"detail={detail} code=none http=none")

    def test_transport_classes_and_unknown(self):
        for name, detail in (( "ParamValidationError", "parameter"),
                ("EndpointResolutionError", "endpoint_resolution"), ("ConnectTimeoutError", "connect_timeout"),
                ("ReadTimeoutError", "read_timeout"), ("SSLError", "tls"), ("ProxyConnectionError", "proxy"),
                ("EndpointConnectionError", "endpoint_connection"), ("NoCredentialsError", "credentials")):
            with self.subTest(name=name):
                self.run_case(error=getattr(self.errors,name)("fixture private value"),
                              expected=f"detail={detail} code=none http=none")
        self.run_case(error=RuntimeError("fixture secret"),expected="detail=other code=none http=none")
        self.run_case(error=_SDK("fixture secret"),expected="detail=sdk_other code=none http=none")

    def test_only_allowlisted_aws_response_values_logged(self):
        for code,http,ec,eh in (("AccessDenied",403,"AccessDenied","403"),
            ("fixture secret",999,"other","other"),("NoSuchBucket",404,"NoSuchBucket","404"),
            ({"arbitrary":"private"}, "private","other","other")):
            with self.subTest(ec=ec):
                self.run_case(error=_ClientError({"Error":{"Code":code,"Message":"fixture secret"},
                    "ResponseMetadata":{"HTTPStatusCode":http,"RequestId":"fixture private ID"}}),
                    expected=f"detail=aws_response code={ec} http={eh}")

if __name__=="__main__":
    unittest.main()
