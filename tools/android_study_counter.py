"""Preserve only Eloise's study counter around device tests; never read credentials.

adb exec-out does not reliably propagate the remote exit status. Check existence
with shell v2, then validate the actual preferences protobuf before saving/restoring.
"""
from pathlib import Path
import argparse
import datetime
import hashlib
import json
import re
import subprocess
import uuid

PACKAGE = "com.eloise.app"
RELATIVE = "files/datastore/conversation_study.preferences_pb"


def varint(data, offset):
    value = 0
    for shift in range(0, 70, 7):
        if offset >= len(data):
            raise ValueError("Truncated preferences protobuf")
        byte = data[offset]
        offset += 1
        value |= (byte & 127) << shift
        if byte < 128:
            return value, offset
    raise ValueError("Invalid preferences protobuf varint")


def message(data, offset, tag):
    actual, offset = varint(data, offset)
    if actual != tag:
        raise ValueError("Unexpected study-counter protobuf field")
    size, offset = varint(data, offset)
    end = offset + size
    if end > len(data):
        raise ValueError("Truncated study-counter protobuf field")
    return data[offset:end], end


def validate(data):
    if len(data) > 4 * 1024 * 1024:
        raise ValueError("Study counter is unexpectedly large")
    entries = {}
    offset = 0
    while offset < len(data):
        entry, offset = message(data, offset, 10)  # PreferenceMap.preferences
        name, cursor = message(entry, 0, 10)  # map key
        value, cursor = message(entry, cursor, 18)  # map value
        if cursor != len(entry) or not value or value[0] != 32:  # Value.long
            raise ValueError("Study counter must contain only long preferences")
        number, end = varint(value, 1)
        key = name.decode("utf-8", errors="strict")
        if end != len(value) or number > 2**63 - 1 or key in entries:
            raise ValueError("Invalid study-counter value")
        if key != "total_ms":
            if not re.fullmatch(r"day_\d{4}-\d{2}-\d{2}", key):
                raise ValueError("Unexpected study-counter key")
            datetime.date.fromisoformat(key[4:])
        entries[key] = number
    total = entries.get("total_ms", 0)
    if sum(value for key, value in entries.items() if key != "total_ms") != total:
        raise ValueError("Study-counter daily and total values do not match")
    return total


def adb_run(adb, *args, check=True):
    return subprocess.run([adb, *args], capture_output=True, check=check, timeout=30)


def snapshot(adb, folder):
    exists = adb_run(adb, "shell", "run-as", PACKAGE, "test", "-f", RELATIVE, check=False)
    if exists.returncode not in (0, 1) or exists.stdout.strip() or exists.stderr.strip():
        raise RuntimeError("Cannot check the device study-counter file")
    present = exists.returncode == 0
    data = adb_run(adb, "exec-out", "run-as", PACKAGE, "cat", RELATIVE).stdout if present else b""
    total = validate(data)
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "counter.pb").write_bytes(data)
    metadata = dict(version=1, existed=present, sha256=hashlib.sha256(data).hexdigest(), totalMs=total)
    (folder / "counter.json").write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")
    return metadata


def restore(adb, folder):
    metadata = json.loads((folder / "counter.json").read_text(encoding="utf-8"))
    data = (folder / "counter.pb").read_bytes()
    if metadata.get("version") != 1 or not isinstance(metadata.get("existed"), bool):
        raise ValueError("Invalid study-counter snapshot metadata")
    if hashlib.sha256(data).hexdigest() != metadata["sha256"] or validate(data) != metadata["totalMs"]:
        raise ValueError("Invalid study-counter snapshot bytes")
    if not metadata["existed"] and data:
        raise ValueError("Absent study counter cannot have data")
    adb_run(adb, "shell", "am", "force-stop", PACKAGE)
    base = adb_run(adb, "shell", "run-as", PACKAGE, "pwd").stdout.decode().strip()
    if base != "/data/user/0/" + PACKAGE:
        raise ValueError("Unexpected application data directory")
    target = base + "/" + RELATIVE
    if metadata["existed"]:
        temporary = "/data/local/tmp/eloise-study-" + uuid.uuid4().hex + ".pb"
        try:
            adb_run(adb, "push", str(folder / "counter.pb"), temporary)
            adb_run(adb, "shell", "chmod", "644", temporary)
            adb_run(adb, "shell", "run-as", PACKAGE, "mkdir", "-p", "files/datastore")
            adb_run(adb, "shell", "run-as", PACKAGE, "cp", temporary, target)
            copied = adb_run(adb, "exec-out", "run-as", PACKAGE, "cat", RELATIVE).stdout
            if copied != data or validate(copied) != metadata["totalMs"]:
                raise ValueError("Restored study counter does not match snapshot")
        finally:
            adb_run(adb, "shell", "rm", "-f", temporary)
    else:
        adb_run(adb, "shell", "run-as", PACKAGE, "rm", "-f", target)
        if adb_run(adb, "shell", "run-as", PACKAGE, "test", "-e", RELATIVE, check=False).returncode != 1:
            raise ValueError("Test study counter was not removed")
    return metadata


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("snapshot", "restore"))
    parser.add_argument("folder", type=Path)
    parser.add_argument("--adb", default="adb")
    args = parser.parse_args()
    result = globals()[args.action](args.adb, args.folder)
    print(json.dumps(dict(action=args.action, validated=True, **result)))


if __name__ == "__main__":
    main()
