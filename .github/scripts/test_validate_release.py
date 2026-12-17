import json
import os
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(__file__))
import validate_release as vr  # noqa: E402

GOOD = {
    "versionName": "0.3.0",
    "versionCode": 3,
    "apkUrl": "https://github.com/x/y/releases/download/v0.3.0/GameDesk-0.3.0.apk",
    "sha256": "a" * 64,
    "sizeBytes": 1000,
}


class CheckNewRelease(unittest.TestCase):
    def ok(self, name, code, previous=GOOD, first=False):
        vr.check_new_release(name, code, previous, first)

    def bad(self, name, code, previous=GOOD, first=False):
        with self.assertRaises(vr.ReleaseError):
            vr.check_new_release(name, code, previous, first)

    def test_higher_name_and_code_pass(self):
        self.ok("0.4.0", "4")
        self.ok("0.3.1", "10")
        self.ok("1.0.0", "11")

    def test_duplicate_or_lower_code_fail(self):
        self.bad("0.4.0", "3")
        self.bad("0.4.0", "2")

    def test_duplicate_or_lower_name_fail(self):
        self.bad("0.3.0", "4")
        self.bad("0.2.9", "4")

    def test_prerelease_sorts_below_its_final_release(self):
        self.bad("0.3.0-beta", "4")
        self.ok("0.4.0-beta", "4")

    def test_malformed_inputs_fail(self):
        self.bad("v0.4.0", "4")
        self.bad("0.4", "4")
        self.bad("0.4.0", "0")
        self.bad("0.4.0", "04")
        self.bad("0.4.0", "four")

    def test_unusable_previous_metadata_fails_instead_of_being_ignored(self):
        for broken in (
            {},
            {**GOOD, "versionCode": "3"},
            {**GOOD, "versionCode": True},
            {**GOOD, "versionCode": 0},
            {**GOOD, "versionName": "latest"},
            {**GOOD, "sha256": "zz"},
            {**GOOD, "apkUrl": "http://insecure/x.apk"},
            [],
        ):
            self.bad("9.9.9", "99", previous=broken, first=True)

    def test_first_release_needs_explicit_confirmation(self):
        self.bad("0.1.0", "1", previous=None, first=False)
        self.ok("0.1.0", "1", previous=None, first=True)


class Fetching(unittest.TestCase):
    def test_404_is_the_only_missing_answer(self):
        with mock.patch.object(vr, "http_get", return_value=(404, "")):
            self.assertEqual((None, ""), vr.fetch_previous("o/r", None))

    def test_invalid_json_is_an_error_not_a_first_release(self):
        with mock.patch.object(vr, "http_get", return_value=(200, "<html>")):
            with self.assertRaises(vr.ReleaseError):
                vr.fetch_previous("o/r", None)

    def test_network_errors_are_errors_not_a_first_release(self):
        import urllib.error

        with mock.patch("urllib.request.urlopen", side_effect=urllib.error.URLError("down")), \
                mock.patch("time.sleep"):
            with self.assertRaises(vr.ReleaseError):
                vr.http_get("https://api.github.com/x")

    def test_server_and_rate_limit_errors_are_errors(self):
        import urllib.error

        for code in (403, 429, 500, 502):
            err = urllib.error.HTTPError("u", code, "m", {}, None)
            with mock.patch("urllib.request.urlopen", side_effect=err), mock.patch("time.sleep"):
                with self.assertRaises(vr.ReleaseError):
                    vr.http_get("https://api.github.com/x")


class Main(unittest.TestCase):
    def run_main(self, previous, tag_present, first="false", name="0.4.0", code="4"):
        with tempfile.TemporaryDirectory() as tmp:
            out = os.path.join(tmp, "out")
            saved = os.path.join(tmp, "prev.json")
            raw = "" if previous is None else json.dumps(previous)
            with mock.patch.object(vr, "fetch_previous", return_value=(previous, raw)), \
                    mock.patch.object(vr, "tag_exists", return_value=tag_present):
                status = vr.main([
                    "--repo", "o/r", "--name", name, "--code", code, "--first-release", first,
                    "--save-previous", saved, "--github-output", out,
                ])
            return status, os.path.exists(saved), open(out).read() if os.path.exists(out) else ""

    def test_safe_release_saves_the_previous_metadata(self):
        status, saved, output = self.run_main(GOOD, tag_present=False)
        self.assertEqual((0, True), (status, saved))
        self.assertIn("had_previous=true", output)

    def test_existing_tag_is_never_overwritten(self):
        status, saved, _ = self.run_main(GOOD, tag_present=True)
        self.assertEqual((1, False), (status, saved))

    def test_unconfirmed_first_release_is_refused(self):
        status, _, _ = self.run_main(None, tag_present=False)
        self.assertEqual(1, status)

    def test_confirmed_first_release_records_no_previous(self):
        status, saved, output = self.run_main(None, tag_present=False, first="true", name="0.1.0", code="1")
        self.assertEqual((0, False), (status, saved))
        self.assertIn("had_previous=false", output)


if __name__ == "__main__":
    unittest.main()
