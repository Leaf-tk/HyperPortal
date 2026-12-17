"""Host-side check for the pure-Java animated GIF writer used by the HEIF fallback."""
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


class GifWriterTests(unittest.TestCase):
    def test_gif89a_writer(self):
        with tempfile.TemporaryDirectory(prefix="hyperportal-gif-") as directory:
            subprocess.run([
                "javac", "-encoding", "utf-8", "--release", "11", "-d", directory,
                str(ROOT / "aes/src/dev/dragshare/catcher/AnimatedGifWriter.java"),
                str(ROOT / "tests/java/dev/dragshare/catcher/AnimatedGifWriterTest.java"),
            ], check=True, capture_output=True, text=True)
            result = subprocess.run([
                "java", "-cp", directory, "dev.dragshare.catcher.AnimatedGifWriterTest",
            ], check=True, capture_output=True, text=True, timeout=15)
            self.assertIn("AnimatedGifWriterTest PASSED", result.stdout)

