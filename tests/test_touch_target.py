"""Run Bridge's real hit-testing methods against representative native view trees."""
import re
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def hit_testing_methods():
    source = (ROOT / "aes/src/dev/dragshare/catcher/Bridge.java").read_text(encoding="utf-8")
    names = {
        "isPassthroughOverlay", "isRenderedOnScreen", "hasOnlyPassthroughChildren",
        "isPassthroughSubtree", "resolveTouchChainFast", "findDeepTouchView",
        "findDeepChildInGroup", "rectContainsPoint", "isTextLikeView",
        "hasWeChatImageMessageParent", "isInvalidViewId", "isAcceptableImageView", "isImageLikeView",
        "findTopImageAtPoint",
    }
    methods = []
    for match in re.finditer(r"    private static \w+(?:\[\])? (\w+)\(", source):
        if match[1] not in names:
            continue
        start = source.index("{", match.end())
        depth = 1
        end = start + 1
        while depth:
            depth += (source[end] == "{") - (source[end] == "}")
            end += 1
        methods.append(source[match.start():end])
    if len(methods) != len(names) + 1:  # findDeepTouchView has two overloads.
        raise AssertionError("Bridge hit-testing methods are missing or ambiguous")
    return "\n\n".join(methods)


class TouchTargetTests(unittest.TestCase):
    def test_chat_wrappers_empty_layers_and_hybrid_content(self):
        template = (ROOT / "tests/java/dev/dragshare/catcher/TouchTargetTest.java").read_text(
            encoding="utf-8")
        with tempfile.TemporaryDirectory(prefix="hyperportal-hit-test-") as directory:
            source = Path(directory) / "TouchTargetTest.java"
            source.write_text(template.replace("// BRIDGE_HIT_TESTING_METHODS", hit_testing_methods()),
                              encoding="utf-8")
            subprocess.run([
                "javac", "-encoding", "utf-8", "--release", "11", "-d", directory, str(source),
            ], check=True, capture_output=True, text=True)
            result = subprocess.run([
                "java", "-cp", directory, "dev.dragshare.catcher.TouchTargetTest",
            ], capture_output=True, text=True, timeout=15)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn("TouchTargetTest PASSED", result.stdout)
