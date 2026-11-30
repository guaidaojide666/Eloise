import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from android_study_counter import validate, snapshot, restore


def vi(number):
    data = bytearray()
    while number > 127:
        data.append((number & 127) | 128)
        number >>= 7
    return bytes(data) + bytes([number])


def entry(key, number):
    key = key.encode()
    value = b"\x20" + vi(number)
    body = b"\x0a" + vi(len(key)) + key + b"\x12" + vi(len(value)) + value
    return b"\x0a" + vi(len(body)) + body


class CounterSafetyTest(unittest.TestCase):
    def test_valid_empty_and_daily_counter(self):
        self.assertEqual(0, validate(b""))
        self.assertEqual(456, validate(entry("total_ms", 456) + entry("day_2026-11-23", 456)))

    def test_remote_cat_error_is_not_valid_counter_data(self):
        with self.assertRaises(ValueError):
            validate(b"cat: files/datastore/conversation_study.preferences_pb: No such file or directory\n")

    def test_mismatched_duplicate_truncated_and_unknown_values_rejected(self):
        cases = [entry("total_ms", 2), entry("total_ms", 1) * 2, entry("total_ms", 0)[:-1],
                 entry("unexpected", 0), entry("day_2026-13-99", 0)]
        for value in cases:
            with self.assertRaises(ValueError):
                validate(value)

    def test_missing_file_does_not_run_cat_even_if_exec_out_would_return_success(self):
        with tempfile.TemporaryDirectory() as temp:
            with patch("android_study_counter.adb_run", return_value=subprocess.CompletedProcess([], 1, b"", b"")) as run:
                result = snapshot("adb", Path(temp))
            self.assertFalse(result["existed"])
            self.assertEqual(1, run.call_count)
            self.assertEqual(b"", (Path(temp) / "counter.pb").read_bytes())

    def test_existing_but_invalid_data_aborts_snapshot(self):
        with tempfile.TemporaryDirectory() as temp:
            with patch("android_study_counter.adb_run", side_effect=[subprocess.CompletedProcess([], 0, b"", b""), subprocess.CompletedProcess([], 0, b"cat: read failure", b"")]):
                with self.assertRaises(ValueError):
                    snapshot("adb", Path(temp))
            self.assertFalse((Path(temp) / "counter.json").exists())

    def test_run_as_access_error_is_not_treated_as_a_missing_file(self):
        with tempfile.TemporaryDirectory() as temp:
            failed = subprocess.CompletedProcess([], 1, b"run-as: package not debuggable\n", b"")
            with patch("android_study_counter.adb_run", return_value=failed):
                with self.assertRaises(RuntimeError):
                    snapshot("adb", Path(temp))
            self.assertFalse((Path(temp) / "counter.json").exists())

    def test_bad_restore_bytes_are_rejected_before_touching_device(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            (folder / "counter.pb").write_bytes(b"bad")
            (folder / "counter.json").write_text(json.dumps(dict(version=1, existed=True, sha256="invalid", totalMs=0)))
            with patch("android_study_counter.adb_run") as run:
                with self.assertRaises(ValueError):
                    restore("adb", folder)
                run.assert_not_called()


if __name__ == "__main__":
    unittest.main()
