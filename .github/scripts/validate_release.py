#!/usr/bin/env python3
"""Pre-flight checks for the signed release workflow.

The workflow must never publish on the strength of a failed lookup. This script fetches the
currently published latest.json and decides whether the requested release is a safe successor:

* the previous metadata must be retrievable AND valid; a network error, an API error, a 5xx, bad
  JSON or a missing field aborts the release. Only an explicit HTTP 404, together with the
  operator ticking "first_release", is accepted as "there is no previous release";
* versionCode must be strictly higher than the published one (duplicates and downgrades fail);
* versionName must be strictly higher too, so name and code cannot disagree;
* the tag for this version must not already exist in the updates repository, so an existing release
  can never be overwritten.

Exit status 0 means "safe to continue"; anything else fails the job with a message.
"""
import argparse
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request

SEMVER = re.compile(r"^(\d+)\.(\d+)\.(\d+)(?:[.-]([0-9A-Za-z.-]+))?$")
HEX64 = re.compile(r"^[0-9a-f]{64}$")


class ReleaseError(Exception):
    """The release must not proceed."""


def parse_version(name):
    """(major, minor, patch, is_final, pre) so that a final release sorts above its pre-releases."""
    match = SEMVER.match(name or "")
    if not match:
        raise ReleaseError("version name %r is not major.minor.patch[-suffix]" % (name,))
    major, minor, patch, pre = match.groups()
    return (int(major), int(minor), int(patch), pre is None, pre or "")


def validate_previous(previous):
    """Rejects metadata that cannot be trusted as the baseline for the version comparison."""
    if not isinstance(previous, dict):
        raise ReleaseError("published latest.json is not a JSON object")
    code = previous.get("versionCode")
    if isinstance(code, bool) or not isinstance(code, int) or code <= 0:
        raise ReleaseError("published latest.json has no valid integer versionCode")
    parse_version(previous.get("versionName"))
    if not HEX64.match(str(previous.get("sha256", "")).lower()):
        raise ReleaseError("published latest.json has no valid sha256")
    if not str(previous.get("apkUrl", "")).startswith("https://"):
        raise ReleaseError("published latest.json has no valid apkUrl")


def check_new_release(version_name, version_code, previous, first_release_ok):
    """Raises ReleaseError unless (version_name, version_code) safely follows `previous`."""
    new_version = parse_version(version_name)
    if not re.fullmatch(r"[1-9]\d*", str(version_code)):
        raise ReleaseError("version_code must be a positive integer")
    code = int(version_code)
    if previous is None:
        if not first_release_ok:
            raise ReleaseError("no published release was found and first_release was not confirmed")
        return
    validate_previous(previous)
    if code == previous["versionCode"]:
        raise ReleaseError("version_code %d duplicates the published release" % code)
    if code < previous["versionCode"]:
        raise ReleaseError(
            "version_code %d is lower than the published versionCode %d" % (code, previous["versionCode"])
        )
    old_version = parse_version(previous["versionName"])
    if new_version == old_version:
        raise ReleaseError("version_name %s duplicates the published release" % version_name)
    if new_version < old_version:
        raise ReleaseError(
            "version_name %s is lower than the published %s" % (version_name, previous["versionName"])
        )


def http_get(url, token=None, accept="application/vnd.github.raw", attempts=3):
    """(status, body). Retries transient failures; a final failure raises ReleaseError.

    404 is returned as a status (the only answer that can mean "not there"); every other non-200
    outcome, and every network error, is an error for the caller to refuse on.
    """
    headers = {"Accept": accept, "User-Agent": "gamedesk-release-check"}
    if token:
        headers["Authorization"] = "Bearer " + token
    last = "unknown error"
    for attempt in range(attempts):
        try:
            request = urllib.request.Request(url, headers=headers)
            with urllib.request.urlopen(request, timeout=30) as response:
                return response.status, response.read().decode("utf-8")
        except urllib.error.HTTPError as error:
            if error.code == 404:
                return 404, ""
            last = "HTTP %d" % error.code
            if error.code < 500 and error.code != 429:
                break
        except (urllib.error.URLError, TimeoutError, OSError) as error:
            last = "network error: %s" % error
        time.sleep(2 * (attempt + 1))
    raise ReleaseError("could not read %s (%s)" % (url, last))


def fetch_previous(repo, token):
    """The published latest.json as a dict, or None for a confirmed 404. Anything else raises."""
    status, body = http_get(
        "https://api.github.com/repos/%s/contents/latest.json?ref=main" % repo, token
    )
    if status == 404:
        return None, ""
    try:
        return json.loads(body), body
    except ValueError:
        raise ReleaseError("published latest.json is not valid JSON")


def tag_exists(repo, tag, token):
    status, _ = http_get(
        "https://api.github.com/repos/%s/releases/tags/%s" % (repo, tag), token,
        accept="application/vnd.github+json",
    )
    return status != 404


def main(argv=None):
    parser = argparse.ArgumentParser()
    parser.add_argument("--repo", required=True)
    parser.add_argument("--name", required=True)
    parser.add_argument("--code", required=True)
    parser.add_argument("--first-release", default="false")
    parser.add_argument("--save-previous", required=True, help="where to store the validated previous latest.json")
    parser.add_argument("--github-output", default=os.environ.get("GITHUB_OUTPUT"))
    args = parser.parse_args(argv)
    token = os.environ.get("GH_TOKEN") or None
    try:
        previous, raw = fetch_previous(args.repo, token)
        check_new_release(args.name, args.code, previous, args.first_release.lower() == "true")
        if tag_exists(args.repo, "v" + args.name, token):
            raise ReleaseError("a release tagged v%s already exists in %s; refusing to overwrite it" % (args.name, args.repo))
    except ReleaseError as error:
        print("::error::Release pre-check failed: %s" % error)
        return 1
    if previous is not None:
        with open(args.save_previous, "w", encoding="utf-8") as handle:
            handle.write(raw)
    if args.github_output:
        with open(args.github_output, "a", encoding="utf-8") as handle:
            handle.write("had_previous=%s\n" % ("true" if previous is not None else "false"))
    if previous is None:
        print("First release confirmed: no published latest.json (HTTP 404) and first_release=true")
    else:
        print("Release %s (%s) safely follows published %s (%s)" % (
            args.name, args.code, previous["versionName"], previous["versionCode"]))
    return 0


if __name__ == "__main__":
    sys.exit(main())
