import os
import runpy
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from zipfile import ZipFile


WORKER = Path(__file__).resolve().parents[1] / "src" / "ytdlp_worker.py"


class RefusalTest(unittest.TestCase):
    def test_rate_limit_requires_a_status_or_error_message(self):
        classify = runpy.run_path(str(WORKER))["refusal_kind"]
        self.assertIsNone(classify("ERROR: [youtube] v429K4y9sJA: Video unavailable"))
        self.assertEqual(classify("ERROR: HTTP Error 429: Too Many Requests"), "rate_limited")
        self.assertEqual(classify("HTTP status code: 429"), "rate_limited")
        self.assertEqual(classify("Sign in to confirm you're not a bot"), "blocked")


class HelperUpdateTest(unittest.TestCase):
    def test_running_worker_uses_replaced_and_restored_archives(self):
        with tempfile.TemporaryDirectory() as directory:
            helpers = Path(directory)
            for version in ("1.0", "2.0"):
                archive = helpers / f"{version}.zip"
                with ZipFile(archive, "w") as package:
                    package.writestr("yt_dlp/__init__.py", "from . import version\n")
                    package.writestr("yt_dlp/version.py", f"__version__ = {version!r}\n")
                # Equal sizes and timestamps must still be treated as distinct archives.
                os.utime(archive, (1_750_000_000, 1_750_000_000))

            subprocess.run(
                [sys.executable, "-B", "-c", """
import importlib.util
import os
from pathlib import Path
import sys

helpers = Path(os.environ['HUMSET_HELPERS'])
target = helpers / 'yt-dlp'
spec = importlib.util.spec_from_file_location('ytdlp_worker', sys.argv[1])
worker = importlib.util.module_from_spec(spec)
spec.loader.exec_module(worker)

os.link(helpers / '1.0.zip', target)
assert worker.reload_package() == '1.0'
os.replace(helpers / '2.0.zip', target)
assert worker.reload_package() == '2.0'

bad = helpers / 'bad.zip'
bad.write_bytes(b'corrupt archive')
os.replace(bad, target)
try:
    worker.reload_package()
except worker.zipfile.BadZipFile:
    pass
else:
    raise AssertionError('A broken replacement was accepted')

os.replace(helpers / '1.0.zip', target)
assert worker.reload_package() == '1.0'
""", str(WORKER)],
                env={**os.environ, "HUMSET_HELPERS": directory, "HUMSET_YTDLP": str(helpers / "yt-dlp")},
                check=True,
            )


if __name__ == "__main__":
    unittest.main()
