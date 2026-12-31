"""Mirror only immutable verified official APKs; never clobber a published release."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import urllib.request
import urllib.error
import urllib.parse
import zipfile

SOURCE = "claralimasilva/miauyomi"
DEST = "claralimasilva/miauyomi-downloads"
PACKAGE = "app.clarals.mangaswipe"
ABIS = ("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
MARKER = "APKs oficiais do Miauyomi para Android."
CREDITS = "\n\nMiauyomi é um fork independente do Komikku, baseado também em Mihon e TachiyomiSY. Apache-2.0. Consulte LICENSE e NOTICE no repositório de downloads."
MAX_BYTES = 200 * 1024 * 1024

def version(tag):
    if not re.fullmatch(r"v(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})", tag):
        raise ValueError("Invalid stable tag")
    return tuple(map(int, tag[1:].split(".")))

def expected_files(directory, tag):
    version(tag)
    files = {f"Miauyomi-{tag}.apk": set(ABIS)}
    files.update({f"Miauyomi-{abi}-{tag}.apk": {abi} for abi in ABIS})
    result = {}
    for name in files:
        item = directory / name
        size = item.stat().st_size
        if not 0 < size <= MAX_BYTES:
            raise ValueError("Invalid APK size")
        with item.open("rb") as source:
            result[name] = (size, "sha256:" + hashlib.file_digest(source, "sha256").hexdigest())
    return result, files

def verify_apks(directory, tag, code, cert):
    expected, abis = expected_files(directory, tag)
    cert = cert.lower()
    if not re.fullmatch(r"[0-9a-f]{64}", cert) or not 0 < code <= 2100000000:
        raise ValueError("Invalid signing config or version code")
    tools = Path(os.environ["ANDROID_HOME"]) / "build-tools" / "35.0.1"
    for name, acceptable in abis.items():
        apk = directory / name
        sign = subprocess.check_output([str(tools / "apksigner"), "verify", "--print-certs", str(apk)], text=True)
        fingers = re.findall(r"(?m)^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$", sign)
        if [x.lower() for x in fingers] != [cert]:
            raise ValueError("APK signing certificate mismatch")
        badging = subprocess.check_output([str(tools / "aapt"), "dump", "badging", str(apk)], text=True)
        if not re.search(r"(?m)^package: name='" + re.escape(PACKAGE) +
                         rf"' versionCode='{code}' versionName='{re.escape(tag[1:])}'(?: |$)", badging):
            raise ValueError("APK package or version mismatch")
        with zipfile.ZipFile(apk) as z:
            actual = {p.split("/")[1] for p in z.namelist() if p.startswith("lib/") and p.endswith(".so")}
        if actual != acceptable:
            raise ValueError("APK ABI mismatch")
    return expected

def gh(*args):
    return subprocess.check_output(["gh", *args], text=True)

def releases(repo):
    return [r for page in json.loads(gh("api", "--paginate", "--slurp", f"repos/{repo}/releases?per_page=100")) for r in page]

def lookup(repo, tag):
    same = [r for r in releases(repo) if r["tag_name"] == "miauyomi-" + tag]
    if len(same) > 1:
        raise ValueError("Duplicate release")
    return same[0] if same else None

def wait_for_release(repo, tag, predicate, error):
    # GitHub's write API may succeed before the releases listing catches up.
    # Retry reads only: never repeat creation, upload, or publication writes.
    for delay in (0, 1, 2, 4, 8, 16, 30):
        if delay:
            time.sleep(delay)
        release = lookup(repo, tag)
        if release is not None and predicate(release):
            return release
    raise ValueError(error)

def plan(release, tag, expected, marker=None):
    if release["tag_name"] != "miauyomi-" + tag or release["prerelease"]:
        raise ValueError("Release is not official")
    seen = set()
    for a in release["assets"]:
        n = a["name"]
        if n in seen or n not in expected:
            raise ValueError("Unexpected public release asset")
        if (a["state"], a.get("size"), a.get("digest")) != ("uploaded", *expected[n]):
            raise ValueError("Asset digest/size mismatch; never overwrite")
        seen.add(n)
    missing = set(expected) - seen
    if missing and not release["draft"]:
        raise ValueError("Published release incomplete")
    if release["draft"] and marker is not None and release.get("body") != marker:
        raise ValueError("Draft is not owned by this mirror")
    return missing

def source_plan(tag, directory):
    expected, _ = expected_files(directory, tag)
    existing = lookup(SOURCE, tag)
    if existing and (existing["draft"] or plan(existing, tag, expected)):
        raise ValueError("Existing official release is incomplete")
    with open(os.environ["GITHUB_OUTPUT"], "a") as output:
        output.write(f"create={'false' if existing else 'true'}\n")

def verify_source(tag, directory, code, cert):
    expected = verify_apks(directory, tag, code, cert)
    existing = lookup(SOURCE, tag)
    if not existing or existing["draft"] or plan(existing, tag, expected):
        raise ValueError("Signed private source release is not verified")
    ref = gh("api", f"repos/{SOURCE}/git/ref/tags/miauyomi-{tag}", "--jq", ".object.sha").strip()
    if ref != os.environ["GITHUB_SHA"]:
        raise ValueError("Source release references another build")

def mirror(tag, directory, code, cert):
    expected = verify_apks(directory, tag, code, cert)
    repo = json.loads(gh("api", f"repos/{DEST}"))
    if repo.get("full_name") != DEST or repo.get("private") is not False or repo.get("fork") is not False or repo.get("default_branch") != "main":
        raise ValueError("Mirror must be the dedicated public downloads repo")
    tree = json.loads(gh("api", f"repos/{DEST}/contents?ref=main"))
    if set(x["name"] for x in tree) != {"README.md", "LICENSE", "NOTICE"} or any(x["type"] != "file" for x in tree):
        raise ValueError("Mirror must contain only README, LICENSE and NOTICE")
    notes = MARKER + CREDITS
    # Only own PT-BR changelog, never autogenerated private GitHub release notes.
    changelog = Path(__file__).parent.parent / "app/src/main/assets/miauyomi-changelog.md"
    helper = Path(__file__).parent / "qa/miauyomi_release_notes.py"
    if changelog.is_file() and helper.is_file():
        notes = subprocess.check_output([sys.executable, str(helper), tag, str(changelog)], text=True).strip() + "\n\n## Créditos e distribuição\n" + notes
    for rel in releases(DEST):
        if rel["tag_name"] == "miauyomi-" + tag:
            continue
        if rel["prerelease"] or not rel["tag_name"].startswith("miauyomi-") or version(rel["tag_name"][9:]) >= version(tag):
            raise ValueError("Unexpected or newer mirror release")
    target = gh("api", f"repos/{DEST}/git/ref/heads/main", "--jq", ".object.sha").strip()
    if not re.fullmatch(r"[0-9a-f]{40}", target):
        raise ValueError("Invalid downloads-only target")
    dest = lookup(DEST, tag)
    if dest:
        if dest["draft"] and dest.get("target_commitish") != target:
            raise ValueError("Draft targets an unexpected commit")
        missing = plan(dest, tag, expected, notes)
        if not dest["draft"]:
            return
    else:
        gh("release", "create", "miauyomi-" + tag, "--repo", DEST, "--draft", "--target", target, "--title", "Miauyomi " + tag[1:], "--notes", notes)
        dest = wait_for_release(DEST, tag, lambda rel: rel["draft"], "Draft was not visible after bounded retry")
        if dest.get("target_commitish") != target:
            raise ValueError("Draft targets an unexpected commit")
        missing = plan(dest, tag, expected, notes)
    for name in sorted(missing):
        gh("release", "upload", "miauyomi-" + tag, str(directory / name), "--repo", DEST)
    dest = wait_for_release(DEST, tag, lambda rel: rel["draft"] and not plan(rel, tag, expected, notes), "Draft remains incomplete")
    if dest.get("target_commitish") != target:
        raise ValueError("Draft targets an unexpected commit")
    gh("release", "edit", "miauyomi-" + tag, "--repo", DEST, "--draft=false", "--latest")
    wait_for_release(DEST, tag, lambda rel: not rel["draft"] and not plan(rel, tag, expected), "Mirror publication not verified")

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None

def anonymous_get(url, headers):
    # No GH_TOKEN passed to urllib, no alternate credentials/proxy auth injected.
    return urllib.request.build_opener(NoRedirect()).open(
        urllib.request.Request(url, headers={"User-Agent": "Miauyomi-release-verifier", **headers}), timeout=30)

def verify_public(tag, directory):
    expected, _ = expected_files(directory, tag)
    try:
        with anonymous_get(f"https://api.github.com/repos/{DEST}/releases/tags/miauyomi-{tag}", {"Accept": "application/vnd.github+json"}) as response:
            release = json.load(response)
        if release["draft"] or plan(release, tag, expected):
            raise ValueError("Public release is not stable and complete")
    except urllib.error.HTTPError as e:
        if e.code not in (403, 429):
            raise
        print(f"Skipping anonymous GitHub API check due to HTTP {e.code}; verifying direct public downloads.")
    for name, (size, _) in expected.items():
        url = f"https://github.com/{DEST}/releases/download/miauyomi-{tag}/{name}"
        try:
            response = anonymous_get(url, {"Range": "bytes=0-1"})
        except urllib.error.HTTPError as e:
            if e.code not in (301, 302, 303, 307, 308):
                raise
            location = e.headers["Location"]
            u = urllib.parse.urlsplit(location)
            if u.scheme != "https" or u.hostname not in ("release-assets.githubusercontent.com", "objects.githubusercontent.com") or u.port not in (None, 443) or u.username or u.password:
                raise ValueError("Unexpected CDN redirect")
            response = anonymous_get(location, {"Range": "bytes=0-1"})
        with response:
            if response.status == 206:
                if response.headers.get("Content-Range") != f"bytes 0-1/{size}":
                    raise ValueError("Unexpected public range")
            elif response.status != 200 or int(response.headers.get("Content-Length", "0")) != size:
                raise ValueError("Unexpected public size")
            if response.read(2) != b"PK":
                raise ValueError("Public object is not an APK ZIP")
    # GitHub computed SHA-256 metadata checked for every exact public asset above.
    print("Anonymous public release verified")

if __name__ == "__main__":
    mode, tag, directory, *rest = sys.argv[1:]
    path = Path(directory)
    if mode == "source-plan":
        source_plan(tag, path)
    elif mode == "verify-source":
        verify_source(tag, path, int(rest[0]), rest[1])
    elif mode == "mirror":
        mirror(tag, path, int(rest[0]), rest[1])
    elif mode == "verify-public":
        verify_public(tag, path)
    else:
        raise SystemExit("Unexpected mode")
