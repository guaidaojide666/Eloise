"""Exercise the Git credential guard in disposable repos using fake credentials only."""
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("check_repository_secrets.py").resolve()
TEST_ROOT = SCRIPT.parent.parent / ".gradle" / "credential-guard-tests"
TEST_SECRET = "ELOISE_TEST_ONLY_SECRET_7FA031"


class CredentialGuardTest(unittest.TestCase):
    def setUp(self):
        TEST_ROOT.mkdir(parents=True, exist_ok=True)
        self.directory = tempfile.TemporaryDirectory(prefix="guard-", dir=TEST_ROOT)
        self.repo = Path(self.directory.name).resolve()
        self.assertTrue(self.repo.is_relative_to(TEST_ROOT.resolve()))
        self.git("init", "-q")
        (self.repo / ".gitignore").write_text("rive/\napikey.txt\n", encoding="utf-8")
        (self.repo / "rive").mkdir()
        (self.repo / "rive" / "账号.txt").write_text("test@example.invalid\n" + TEST_SECRET, encoding="utf-8")

    def tearDown(self):
        self.assertTrue(self.repo.is_relative_to(TEST_ROOT.resolve()))
        self.directory.cleanup()

    def git(self, *args):
        return subprocess.run(["git", *args], cwd=self.repo, capture_output=True, check=True)

    def guard(self):
        result = subprocess.run([sys.executable, str(SCRIPT)], cwd=self.repo, capture_output=True, text=True, encoding="utf-8", errors="replace")
        self.assertNotIn(TEST_SECRET, result.stdout + result.stderr)
        return result.returncode

    def test_clean_source_passes(self):
        (self.repo / "main.txt").write_text("ordinary source\n", encoding="utf-8")
        self.git("add", "main.txt")
        self.assertEqual(0, self.guard())

    def test_force_staged_private_path_is_blocked(self):
        self.git("add", "-f", "--", "rive/账号.txt")
        self.assertEqual(1, self.guard())

    def test_known_credential_copied_into_source_is_blocked(self):
        (self.repo / "main.txt").write_text("accidental credential: " + TEST_SECRET, encoding="utf-8")
        self.git("add", "main.txt")
        self.assertEqual(1, self.guard())


if __name__ == "__main__":
    unittest.main()
