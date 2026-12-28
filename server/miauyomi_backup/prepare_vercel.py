"""Assemble the existing miauyomi site and gateway without network or deployment."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil

from .http import PREFIX

HERE = Path(__file__).resolve().parent
# Vercel source file UIDs (SHA-1 of bytes) for the verified READY production
# deployment. They identify the exact existing source, not a signing mechanism.
SITE = {
    "fonts/Nunito-OFL.txt": "c23418cb6db19973a9098a696cbf9a9e91d83885",
    "fonts/Nunito.ttf": "93fb144fa244ecb1cd82d20cbe19561b09e09e72",
    "fonts/Quicksand-OFL.txt": "eb6ab40b7533c7f269f3d8c151e6259cf6b8aab8",
    "fonts/Quicksand.ttf": "2a7ecea786b3b4f75108427c053fab41403cbbe3",
    "icons/yomi-app.webp": "a7b40170884a955b32a2ae68c870a6c49feb2de7",
    "index.html": "4d3f9905a94e835ca695d98957da8223a97e3dd0",
    "release.js": "2ddbf6ca7ce28d9ad58fc477ce1b1fd54b91b616",
    "style.css": "491352ef78c47fda17e27983175f46c4c66512ce",
    "vercel.json": "b1329518543f7e88ca1443dbf63c401f37ef3cb3",
}
SNAPSHOT_PATH = "/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
GATEWAY_PATHS = (
    ("GET", "/head"), ("POST", "/reserve"), ("GET", SNAPSHOT_PATH),
    ("POST", SNAPSHOT_PATH + "/commit"), ("POST", SNAPSHOT_PATH + "/download"),
    ("POST", SNAPSHOT_PATH + "/recover-upload"),
)
FUNCTION = "/api/miauyomi_backup"
RUNTIME = ("__init__.py", "cleanup.py", "http.py", "plane.py", "runtime.py",
           "security.py", "validation.py", "vercel_host.py")


def assemble(site, output, *, manifest=SITE):
    site = site.resolve(strict=True)
    output = output.resolve()
    if output.exists() or output.is_relative_to(site):
        raise ValueError("output must be a new directory outside the site source")

    files = {}
    for source in site.rglob("*"):
        if source.is_symlink() or not (source.is_file() or source.is_dir()):
            raise ValueError("site contains a symlink or nonregular file")
        if source.is_file():
            files[source.relative_to(site).as_posix()] = source
    if files.keys() != manifest.keys():
        raise ValueError("site does not match the verified nine-file inventory")
    contents = {name: path.read_bytes() for name, path in files.items()}
    if any(hashlib.sha1(data, usedforsecurity=False).hexdigest() != manifest[name]
           for name, data in contents.items()):
        raise ValueError("site differs from the verified source deployment")

    original = contents.pop("vercel.json")
    config = json.loads(original)
    if set(config) != {"headers"}:
        raise ValueError("unexpected original site routing configuration")
    # Low-level routes preserve the global response headers and match exact
    # methods without exported captures that could become query parameters.
    headers = [{"src": row["source"], "continue": True,
                "headers": {item["key"]: item["value"] for item in row["headers"]}}
               for row in config["headers"]]
    config = {
        "framework": None,
        "outputDirectory": "public",
        "functions": {"api/miauyomi_backup.py": {"maxDuration": 60}},
        "routes": headers + [
            {"src": r"^/api/miauyomi_backup(?:\.py)?/?$", "status": 404},
            *({"src": "^" + PREFIX + suffix + "$", "methods": [method], "dest": FUNCTION}
              for method, suffix in GATEWAY_PATHS),
            {"src": "^/$", "dest": "/index.html"},
            {"handle": "filesystem"},
        ],
    }
    output.mkdir()
    for name, data in contents.items():
        destination = output / "public" / name
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(data)
    # Keep an exact copy of the original config outside the CDN output.
    (output / "site-source").mkdir()
    (output / "site-source" / "vercel.json").write_bytes(original)
    (output / "vercel.json").write_text(json.dumps(config, indent=2) + "\n", encoding="utf-8")
    package = output / "server" / "miauyomi_backup"
    package.mkdir(parents=True)
    for name in RUNTIME:
        shutil.copyfile(HERE / name, package / name)
    template = HERE / "deploy_template"
    (output / "api").mkdir()
    shutil.copyfile(template / "api" / "miauyomi_backup.py", output / "api" / "miauyomi_backup.py")
    shutil.copyfile(template / "requirements.txt", output / "requirements.txt")
    (output / ".python-version").write_text("3.12\n", encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, help="extracted src/ from the verified site deployment")
    parser.add_argument("output", type=Path, help="new directory for the complete Vercel source package")
    args = parser.parse_args()
    assemble(args.source, args.output)
