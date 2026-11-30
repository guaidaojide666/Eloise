"""Reject private credential paths and known local credentials without printing values."""
from pathlib import Path
import argparse
import re
import subprocess
import sys


def git(*args):
    result = subprocess.run(["git", *args], capture_output=True, check=True)
    return result.stdout


def private_path(path):
    name = path.lower().replace("\\", "/")
    return name.startswith(("docs/", "test-evidence/", "rive/", "resource/", "character-art/")) or "apikey" in Path(name).name or name.endswith(
        (".secret", ".pem", ".key", ".jks", ".keystore")
    ) or Path(name).name in (".env", "local.properties")


def local_secrets(root):
    secrets = set()
    api = root / "apikey.txt"
    if api.is_file():
        value = api.read_bytes().strip()
        if value:
            secrets.add(value)
    account = root / "rive" / "账号.txt"
    if account.is_file():
        for line in account.read_text(encoding="utf-8-sig").splitlines():
            value = re.sub(r"^(?:账号|用户名|邮箱|密码|username|email|password)\s*[:：=]\s*", "", line.strip(), flags=re.I)
            if value:
                secrets.add(value.encode("utf-8"))
    return secrets


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tracked", action="store_true", help="Scan the full index instead of staged changes only")
    args = parser.parse_args()
    root = Path(git("rev-parse", "--show-toplevel").decode().strip())
    all_paths = [p.decode("utf-8", errors="surrogateescape") for p in git("ls-files", "-z").split(b"\0") if p]
    bad_paths = [p for p in all_paths if private_path(p)]
    paths = all_paths if args.tracked else [p.decode("utf-8", errors="surrogateescape") for p in git(
        "diff", "--cached", "--name-only", "--diff-filter=ACMR", "-z").split(b"\0") if p]
    secrets = local_secrets(root)
    leaked = []
    for path in paths:
        blob = git("show", ":" + path)
        if any(secret in blob for secret in secrets):
            leaked.append(path)
    if bad_paths or leaked:
        print("Commit blocked: private credential path or local credential found.", file=sys.stderr)
        for path in sorted(set(bad_paths + leaked)):
            print("  " + path, file=sys.stderr)
        print("Unstage the private file or remove the credential before committing. Credential values are never printed.", file=sys.stderr)
        return 1
    print("Credential guard passed: no private paths or known local credentials in the checked Git index.")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, UnicodeError, subprocess.CalledProcessError):
        print("Credential guard could not finish; commit blocked. No credential values were printed.", file=sys.stderr)
        raise SystemExit(2)
