"""Build a bounded offline reference from the same pinned ECDICT as the wordbooks."""
from pathlib import Path
import argparse
import collections
import csv
import hashlib
import json
import re

REVISION = "39cfb9672c0906b63569e0453c2e6abfb9ab182a"
CSV_SHA = "d1ecbdf9ee2b920afb6f430ca6b6bb9f559588cf0dff86e04bd255f9390843cc"
LICENSE_SHA = "f8552dd246f61a4e064569eae6194a01c6b3d63b03bf27c6ca863593c549ed0f"
FORM_KEYS = {"p", "d", "i", "3", "r", "t", "s", "0"}


def build(source_dir, root):
    source = source_dir / "ecdict.csv"
    assert (source_dir / "revision.txt").read_text().strip() == REVISION
    assert hashlib.sha256(source.read_bytes()).hexdigest() == CSV_SHA
    assert hashlib.sha256((source_dir / "LICENSE").read_bytes()).hexdigest() == LICENSE_SHA
    wordbooks = root / "app/src/main/assets/wordbooks"
    words = set()
    for name in ("cet4", "cet6", "ielts", "toefl", "graduate"):
        words.update(row["word"] for row in json.loads((wordbooks / (name + ".json")).read_text(encoding="utf-8")))
    entries = {}
    omitted_keys = collections.Counter()
    with source.open(encoding="utf-8-sig", newline="") as stream:
        for row in csv.DictReader(stream):
            word = row["word"].lower().strip()
            if word not in words or word in entries:
                continue
            assert re.fullmatch("[a-z]+(?:['-][a-z]+)*", word) and len(word) <= 60
            phonetic = row["phonetic"].strip()
            senses = [s.strip() for s in row["definition"].replace("\\n", "\n").splitlines() if s.strip()]
            forms = {}
            for part in row["exchange"].split("/"):
                if ":" not in part:
                    continue
                key, value = part.split(":", 1)
                if key in FORM_KEYS and value.strip():
                    assert key not in forms
                    forms[key] = value.strip()
                else:
                    omitted_keys[key] += 1
            assert len(phonetic) <= 120 and len(senses) <= 64 and all(len(s) <= 3000 for s in senses)
            assert all(len(v) <= 120 for v in forms.values())
            assert all(not any(ord(c) < 32 for c in value) for value in [phonetic, *senses, *forms.values()])
            entries[word] = dict(word=word, phonetic=phonetic, senses=senses, forms=forms)
    assert set(entries) == words
    output = root / "app/src/main/assets/dictionary"
    output.mkdir(exist_ok=True)
    shards = {}
    for letter in "abcdefghijklmnopqrstuvwxyz":
        rows = [entries[word] for word in sorted(entries) if word.startswith(letter)]
        raw = (json.dumps(rows, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8")
        assert len(raw) <= 2 * 1024 * 1024 and len(rows) <= 3000
        (output / (letter + ".json")).write_bytes(raw)
        shards[letter] = dict(count=len(rows), bytes=len(raw), sha256=hashlib.sha256(raw).hexdigest())
    report = dict(project="https://github.com/skywind3000/ECDICT", revision=REVISION,
                  sourceCsvSha256=CSV_SHA, licenseSha256=LICENSE_SHA, entries=len(entries),
                  phonetics=sum(bool(e["phonetic"]) for e in entries.values()),
                  definitions=sum(bool(e["senses"]) for e in entries.values()),
                  inflections=sum(bool(e["forms"]) for e in entries.values()),
                  omittedExchangeKeys=dict(omitted_keys), shards=shards,
                  scope="Exact union of five existing wordbooks; source phonetic and English definitions preserved; known exchange codes only; no generated examples or inferred IPA/accent.")
    (output / "sources.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    assert (root / "app/src/main/assets/licenses/ecdict/LICENSE.txt").read_bytes() == (source_dir / "LICENSE").read_bytes()
    print(json.dumps({k: v for k, v in report.items() if k != "shards"}))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-dir", type=Path, default=Path(".gradle/wordbooks"))
    args = parser.parse_args()
    build(args.source_dir, Path(__file__).resolve().parents[1])
