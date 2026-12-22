"""Integration wiring checks supplement the behavioral Java drag-state tests."""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SYSTEM = ROOT / "bridge/src/main/java/com/github/leaf/hyperportal/system"


class DragTriggerWiringTests(unittest.TestCase):
    def test_overlay_trigger_does_not_require_a_tiltable_task_surface(self):
        source = (SYSTEM / "PortalSystemModule.java").read_text(encoding="utf-8")
        motion = source.split("private static Object onHandleMotion(", 1)[1].split(
            "private static Object onDragClosed(", 1)[0]
        self.assertIn("if (sDragActive)", motion)
        self.assertNotIn("sTaskSurface", motion)
        self.assertIn("DragMotionCoordinates.from(chain.getArgs())", motion)
        self.assertIn("sDualEdgeTrigger.update(", motion)
        self.assertIn("newState != sCurrentState || edgeChanged", motion)
        self.assertIn("edgeChanged || Math.abs(target - sTargetProgress)", motion)

    def test_side_switch_invalidates_old_dock_animation_and_session(self):
        source = (SYSTEM / "PortalSystemUiModule.java").read_text(encoding="utf-8")
        handler = source.split(
            "public void handleDragStateChanged(int state, float x, float y)", 1)[1].split(
            "private void decodePreviewAsync(", 1)[0]
        switch = handler.split("if (sideChanged)", 1)[1].split(
            "final int dockAnimationGeneration", 1)[0]
        for action in ("mDockAnimationGeneration++", "animate().cancel()",
                       "resetMagnification(false)", "setVisibility(View.GONE)",
                       "setTranslationX(0f)", "setTranslationY(0f)"):
            self.assertIn(action, switch)
        self.assertIn("mDockAnimationGeneration == dockAnimationGeneration", handler)
