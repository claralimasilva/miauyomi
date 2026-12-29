"""Conservative PR scope classification; unrecognized changes keep Android CI."""
import argparse
from pathlib import Path
import re
import subprocess

BACKUP_WORKFLOW = ".github/workflows/miauyomi-large-backup.yml"
BACKUP_DIRS = (
    "supabase/tests/large_backup/",
    "server/miauyomi_backup/",
)


def covered_backup_paths(workflow_text):
    """Only skip Android if the dedicated workflow declares this path."""
    return {
        prefix
        for prefix in BACKUP_DIRS
        if re.search(
            r"(?m)^\s*-\s+['\"]?" + re.escape(prefix + "**") + r"['\"]?\s*$",
            workflow_text,
        )
    }


def needs_android(paths, covered):
    if not paths:
        return True
    for path in paths:
        if path.startswith("docs/") or ("/" not in path and path.endswith(".md")):
            continue
        if path == BACKUP_WORKFLOW and covered:
            continue
        if any(path.startswith(prefix) for prefix in covered):
            continue
        # Android, build/CI, unknown files or paths without a targeted workflow.
        return True
    return False


def changed_paths(base, cwd=None):
    if not re.fullmatch(r"[0-9a-f]{40}", base):
        raise ValueError("Expected a verified base commit SHA")
    # PR checkout is GitHub's merge candidate. Compare to its base and keep
    # both sides of renames so moving an Android file into docs cannot skip CI.
    result = subprocess.run(
        ["git", "diff", "--name-only", "-z", "--no-renames", base, "HEAD", "--"],
        cwd=cwd,
        check=True,
        stdout=subprocess.PIPE,
    )
    return [p.decode("utf-8", "surrogateescape") for p in result.stdout.split(b"\0") if p]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", required=True)
    args = parser.parse_args()
    workflow = Path(BACKUP_WORKFLOW)
    coverage = covered_backup_paths(workflow.read_text() if workflow.is_file() else "")
    required = needs_android(changed_paths(args.base), coverage)
    print("android=" + ("true" if required else "false"))


if __name__ == "__main__":
    main()
