#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Deployment & Live Debugging Tool for ohmyAES.

Usage:
  python tools/deploy.py --install all
  python tools/deploy.py --install bridge
  python tools/deploy.py --install aes
  python tools/deploy.py --refresh-lsp
  python tools/deploy.py --soft-reboot
  python tools/deploy.py --start
  python tools/deploy.py --logs
  python tools/deploy.py --all
"""

import argparse
import subprocess
import sys
import time
from pathlib import Path

# Add tools to sys.path
sys.path.insert(0, str(Path(__file__).resolve().parent))
import config as cfg
import build


def adb(cmd, shell=True, check=True):
    full_cmd = f"adb {cmd}"
    res = subprocess.run(full_cmd, shell=shell, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
    if res.returncode != 0 and check:
        print(f"[ERROR] adb command failed: {full_cmd}\n{res.stdout}", file=sys.stderr)
        raise RuntimeError(f"ADB failed: {full_cmd}")
    return res


def install_apk(apk_path):
    p = Path(apk_path)
    if not p.is_file():
        raise RuntimeError(f"APK not found: {p}")
    print(f"[INSTALL] Installing {p.name}...")
    res = adb(f'install -r -d "{p}"', check=False)
    out = res.stdout or ""
    print(out.strip())
    if res.returncode != 0:
        if "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in out or "signatures do not match" in out:
            # The installed copy was signed with a different key (e.g. the old
            # signing/poc.jks debug key). Package data must be cleared first.
            print(
                "[INSTALL] Signature mismatch: the on-device APK was signed with a different key.\n"
                "          Uninstall that package first, then re-run the install, e.g.:\n"
                "            adb uninstall <package>\n"
                "            adb install -r -d \"<apk>\"\n"
                "          For com.miui.contentcatcher (AES) also re-hide the stock system copy:\n"
                "            adb shell pm uninstall --user 0 com.miui.contentcatcher\n"
                "          then install the patched APK. Ask the user before wiping app data."
            )
        raise RuntimeError(f"ADB install failed: {p.name}")


def refresh_lsposed():
    print("[LSP] Refreshing LSPosed module scope and path for com.github.leaf.hyperportal...")
    adb("shell \"su -c 'lspctl module disable --user=0 com.github.leaf.hyperportal && lspctl module enable --user=0 com.github.leaf.hyperportal'\"")
    res = adb("shell \"su -c 'lspctl module show com.github.leaf.hyperportal'\"")
    print(res.stdout.strip())


def soft_reboot():
    print("[REBOOT] Requesting soft reboot (system_server restart)...")
    adb("shell \"su -c killall system_server\"", check=False)
    print("[REBOOT] system_server restart signal sent! Waiting 6 seconds for framework restart...")
    time.sleep(6)


def start_portal_service():
    print("[PORTAL] Starting DragShareBridge service...")
    adb("shell am start -n com.github.leaf.hyperportal/.ui.MainActivity")


def monitor_logs():
    print("[LOGS] Starting live logcat monitor (Ctrl+C to exit)...")
    tags = [
        "DragSharePoC:V",
        "HyperPortalSysUI:V",
        "HyperPortal:V",
        "DragShareBridge:V",
        "DragBridge:V",
        "ContentCatcher:V",
        "TopIslandAppBar:V",
        "TransferDockIsland:V",
        "TransferDockNativeIsland:V",
        "TransferDockPanel:V",
        "TransferDockFiles:V",
        "HyperPortal/ViewCol:V",
        "HyperPortal/ScreenRec:V",
        "HyperPortal/ScreenRecAct:V",
        "PortalFileProvider:V",
        "LSPosedFramework:I",
        "*:S"
    ]
    log_cmd = f"adb logcat -v time {' '.join(tags)}"
    try:
        subprocess.run(log_cmd, shell=True)
    except KeyboardInterrupt:
        print("\n[LOGS] Stopped monitor.")


def main():
    parser = argparse.ArgumentParser(description="Deployment & Debugging Tool for ohmyAES")
    parser.add_argument("--install", choices=["bridge", "aes", "all"], help="Install built APK(s)")
    parser.add_argument("--refresh-lsp", action="store_true", help="Sync LSPosed module path via lspctl")
    parser.add_argument("--soft-reboot", action="store_true", help="Perform quick soft reboot via root killall system_server")
    parser.add_argument("--start", action="store_true", help="Start DragShareBridge MainActivity/Service")
    parser.add_argument("--logs", action="store_true", help="Attach live logcat listener")
    parser.add_argument("--all", action="store_true", help="Build, install all, refresh LSPosed, and start service")

    args = parser.parse_args()

    if args.all:
        print("=== Running full workflow: build -> install -> sync lsp -> start ===")
        build.build_bridge()
        build.build_aes()
        install_apk(cfg.DIST_DIR / "HyperPortal.apk")
        install_apk(cfg.DIST_DIR / "ContentCatcher-patched.apk")
        refresh_lsposed()
        start_portal_service()
        print("\n[SUCCESS] All components built, installed and synced! Run `python tools/deploy.py --soft-reboot` if system_server needs reload.")
        return

    if args.install:
        if args.install in ("bridge", "all"):
            install_apk(cfg.DIST_DIR / "HyperPortal.apk")
        if args.install in ("aes", "all"):
            install_apk(cfg.DIST_DIR / "ContentCatcher-patched.apk")

    if args.refresh_lsp:
        refresh_lsposed()

    if args.soft_reboot:
        soft_reboot()

    if args.start:
        start_portal_service()

    if args.logs:
        monitor_logs()


if __name__ == "__main__":
    main()
