#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Minimal Plan-B smali patches for AES (5.1.7 / 5.1.9).

Usage:
  python patch_aes_smali.py <apktool-decoded-dir>

Inserts static forwards to dev.dragshare.catcher.Bridge and avoids the
hidden ServiceManager.getServiceOrThrow() call that breaks re-signed builds.
"""

import os
import re
import sys

BRIDGE = "Ldev/dragshare/catcher/Bridge;"


def read(path):
    with open(path, "r", encoding="utf-8", newline="") as handle:
        return handle.read()


def write(path, text):
    with open(path, "w", encoding="utf-8", newline="") as handle:
        handle.write(text)


def replace_once(text, pattern, replacement, label):
    new_text, count = re.subn(pattern, replacement, text, count=1, flags=re.S)
    if count != 1:
        raise SystemExit("patch failed: %s (matches=%d)" % (label, count))
    print("patched: " + label)
    return new_text


def patch_viewgroup_check(text, header, label):
    method_start = text.find(header)
    if method_start < 0:
        raise SystemExit("patch failed: %s not found" % label)
    method_end = text.find(".end method", method_start)
    body = text[method_start:method_end]
    if BRIDGE + "->shouldHandleAsViewGroup(" in body:
        print("skip: %s already patched" % label)
        return text
    match = re.search(
        r"instance-of\s+([vp]\d+),\s*([vp]\d+),\s*Landroid/view/ViewGroup;",
        body,
    )
    if match is None:
        raise SystemExit("patch failed: %s ViewGroup check not found" % label)
    dest, source = match.group(1), match.group(2)
    replacement = (
        "invoke-static {%s}, %s->shouldHandleAsViewGroup(Landroid/view/View;)Z\n\n"
        "    move-result %s" % (source, BRIDGE, dest)
    )
    body = body[:match.start()] + replacement + body[match.end():]
    print("patched: %s -> Bridge.shouldHandleAsViewGroup" % label)
    return text[:method_start] + body + text[method_end:]


def patch_dispatch_touch(text):
    header = ".method public final dispatchTouchEvent(Landroid/view/MotionEvent;Landroid/view/View;Landroid/app/Activity;)Z"
    start = text.find(header)
    if start < 0:
        raise SystemExit("patch failed: Interceptor.dispatchTouchEvent not found")
    end = text.find(".end method", start)
    if end < 0:
        raise SystemExit("patch failed: Interceptor.dispatchTouchEvent .end method not found")
    body = text[start:end]

    if BRIDGE + "->shouldSkipStockTouch(" in body:
        print("skip: Interceptor.dispatchTouchEvent already patched")
        return text

    body = replace_once(
        body,
        r"(\.locals 4\s*\r?\n\r?\n)(\s*const/4 p3, 0x0\s*\r?\n)",
        r"\1"
        "    const-string v0, \"HyperPortal.aesDispatch\"\n\n"
        "    invoke-static {v0}, Landroid/os/Trace;->beginSection(Ljava/lang/String;)V\n\n"
        "    invoke-static {p1, p2, p3}, " + BRIDGE +
        "->ping(Landroid/view/MotionEvent;Landroid/view/View;Landroid/app/Activity;)V\n\n"
        "    invoke-static {p1, p2, p3}, " + BRIDGE +
        "->shouldSkipStockTouch(Landroid/view/MotionEvent;Landroid/view/View;Landroid/app/Activity;)Z\n\n"
        "    move-result v0\n\n"
        "    if-eqz v0, :portal_allow_stock_touch\n\n"
        "    invoke-static {}, Landroid/os/Trace;->endSection()V\n\n"
        "    const/4 p3, 0x0\n\n"
        "    return p3\n\n"
        "    :portal_allow_stock_touch\n"
        r"\2",
        "Interceptor.dispatchTouchEvent entry -> Trace + ping + shouldSkipStockTouch",
    )

    # Guard per-MOVE MotionEvent.toString() behind logger flag.
    body = replace_once(
        body,
        r"(new-instance v2, Ljava/lang/StringBuilder;\s*\r?\n\s*const-string v3, \"dispatchTouchEvent: create MotionEvent copy: \"\s*\r?\n.*?invoke-static \{v0, v2\}, Lp/b;->b\(Ljava/lang/String;Ljava/lang/String;\)V\s*\r?\n)",
        "    # Avoid MotionEvent.toString() and both StringBuilders on every MOVE when\n"
        "    # the logger will discard the result anyway.\n"
        "    sget-boolean v2, Lp/b;->a:Z\n\n"
        "    if-eqz v2, :skip_touch_debug\n\n"
        r"    \1"
        "\n    :skip_touch_debug\n",
        "Interceptor.dispatchTouchEvent debug-log guard",
    )

    # Close Trace section before every remaining return p3 after :portal_allow_stock_touch.
    marker = "\n    :portal_allow_stock_touch\n"
    mpos = body.find(marker)
    head = body[:mpos]
    tail = body[mpos:]
    tail, count = re.subn(
        r"([ \t]*)(return p3\b)",
        r"\1invoke-static {}, Landroid/os/Trace;->endSection()V\n\n\1\2",
        tail,
    )
    if count < 1:
        raise SystemExit("patch failed: Interceptor.dispatchTouchEvent return p3 not found")
    print("patched: Interceptor.dispatchTouchEvent Trace.endSection (%d returns)" % count)
    body = head + tail

    return text[:start] + body + text[end:]


def patch_interceptor(decoded):
    path = os.path.join(decoded, "smali", "com", "miui", "contentcatcher", "Interceptor.smali")
    text = read(path)

    # 0. Warm up Bridge when Interceptor is constructed.
    if BRIDGE + "->warmUp(" in text:
        print("skip: Interceptor.<init> warmUp already patched")
    else:
        text = replace_once(
            text,
            r"(iput-object p1, p0, Lcom/miui/contentcatcher/Interceptor;->a:Landroid/app/Activity;\s*\r?\n)",
            r"\1\n    invoke-static {p1}, " + BRIDGE + "->warmUp(Landroid/content/Context;)V\n\n",
            "Interceptor.<init> -> Bridge.warmUp",
        )

    # A0. Let ComposeView / WebView through as leaf candidates in Interceptor.d and Interceptor.e.
    text = patch_viewgroup_check(
        text,
        ".method public final d(Landroid/view/View;Landroid/graphics/PointF;"
        "Landroid/graphics/PointF;Ljava/util/ArrayList;Ljava/util/HashMap;)V",
        "Interceptor.d",
    )
    text = patch_viewgroup_check(
        text,
        ".method public final e(Landroid/view/View;Ljava/util/ArrayList;I)V",
        "Interceptor.e",
    )

    # A. every touch event: trace, ping, skip stock touch, guard debug log
    text = patch_dispatch_touch(text)

    # B. long-press entry: replace Interceptor.l's stock tree-walk + ViewContentFetcher loop
    # with unified Bridge.handleAesLongPress (B3 + Stage 1 anchor & drift recovery).
    l_header = ".method public final l(Landroid/graphics/PointF;Landroid/graphics/PointF;Landroid/view/View;)Z"
    l_start = text.find(l_header)
    if l_start < 0:
        raise SystemExit("patch failed: Interceptor.l not found")
    l_end = text.find(".end method", l_start)
    if l_end < 0:
        raise SystemExit("patch failed: Interceptor.l .end method not found")
    l_replacement = (
        l_header + "\n"
        "    .locals 2\n\n"
        "    iget-object v0, p0, Lcom/miui/contentcatcher/Interceptor;->a:Landroid/app/Activity;\n\n"
        "    invoke-static {p1, p2, p3, v0}, " + BRIDGE +
        "->handleAesLongPress(Landroid/graphics/PointF;Landroid/graphics/PointF;Landroid/view/View;Landroid/app/Activity;)Z\n\n"
        "    move-result v1\n\n"
        "    return v1\n"
        ".end method"
    )
    text = text[:l_start] + l_replacement + text[l_end + len(".end method"):]
    print("patched: Interceptor.l -> Bridge.handleAesLongPress")

    # C. replace the AES service PageConfig lookup with the local injector (register-agnostic)
    if BRIDGE + "->getPageConfig(" in text:
        print("skip: Interceptor.n getPageConfig already patched")
    else:
        match = re.search(
            r"invoke-static \{\}, Lmiui/contentcatcher/sdk/ContentCatcherManager;->getInstance\(\)"
            r"Lmiui/contentcatcher/sdk/ContentCatcherManager;\s*"
            r"move-result-object ([vp]\d+)\s*"
            r"iget-object ([vp]\d+), (v\d+), Lcom/miui/contentcatcher/Interceptor;->c:Lmiui/contentcatcher/sdk/Token;\s*"
            r"invoke-virtual \{\1, \2\}, Lmiui/contentcatcher/sdk/ContentCatcherManager;->getPageConfig"
            r"\(Lmiui/contentcatcher/sdk/Token;\)Lmiui/contentcatcher/sdk/data/PageConfig;\s*"
            r"move-result-object \1",
            text,
            flags=re.S,
        )
        if match is None:
            raise SystemExit("patch failed: Interceptor.n getPageConfig not found")
        mgr_reg, tok_reg, self_reg = match.group(1), match.group(2), match.group(3)
        replacement = (
            "iget-object %s, %s, Lcom/miui/contentcatcher/Interceptor;->c:Lmiui/contentcatcher/sdk/Token;\n\n"
            "    invoke-static {%s}, %s->getPageConfig(Ljava/lang/Object;)Ljava/lang/Object;\n\n"
            "    move-result-object %s\n\n"
            "    check-cast %s, Lmiui/contentcatcher/sdk/data/PageConfig;"
            % (tok_reg, self_reg, tok_reg, BRIDGE, mgr_reg, mgr_reg)
        )
        text = text[:match.start()] + replacement + text[match.end():]
        print("patched: Interceptor.n -> Bridge.getPageConfig")

    # D. Legacy onContentCatched inside Interceptor.l (already replaced when handleAesLongPress is installed)
    d_pattern = (
        r"invoke-static \{\}, Lmiui/contentcatcher/sdk/ContentCatcherManager;->getInstance\(\)"
        r"Lmiui/contentcatcher/sdk/ContentCatcherManager;\s*"
        r"move-result-object v1\s*"
        r"invoke-virtual \{v1, v0\}, Lmiui/contentcatcher/sdk/ContentCatcherManager;->onContentCatched"
        r"\(Lmiui/contentcatcher/sdk/Content;\)V"
    )
    if re.search(d_pattern, text, flags=re.S):
        text = replace_once(
            text,
            d_pattern,
            "invoke-static {v0}, " + BRIDGE + "->deliverContent(Ljava/lang/Object;)V",
            "Interceptor.l -> Bridge.deliverContent",
        )
    else:
        print("skip: Interceptor.l onContentCatched already superseded by Bridge.handleAesLongPress")

    write(path, text)


def patch_service(decoded):
    path = os.path.join(decoded, "smali", "com", "miui", "contentcatcher", "ContentCatcherService.smali")
    text = read(path)
    old = "invoke-static {v0}, Landroid/os/ServiceManager;->getServiceOrThrow(Ljava/lang/String;)Landroid/os/IBinder;"
    new = (
        "# getServiceOrThrow() is a hidden API that the platform-signed\n"
        "    # ContentCatcher may use, but a re-signed patch loses that exemption and\n"
        "    # crashes during ContentCatcherService.<init> on Android 17. getService()\n"
        "    # is public and only returns null when the clipboard service is absent.\n"
        "    invoke-static {v0}, Landroid/os/ServiceManager;->getService(Ljava/lang/String;)Landroid/os/IBinder;"
    )
    if old in text:
        text = text.replace(old, new, 1)
        print("patched: ContentCatcherService.getServiceOrThrow -> getService")
        write(path, text)
    elif "Landroid/os/ServiceManager;->getService(Ljava/lang/String;)Landroid/os/IBinder;" in text:
        print("skip: ContentCatcherService.getService already patched")
    else:
        raise SystemExit("patch failed: ContentCatcherService.getServiceOrThrow not found")


def patch_fetcher(decoded):
    path = os.path.join(decoded, "smali", "com", "miui", "catcherpatch", "ViewContentFetcher.smali")
    text = read(path)
    old_decl = ".method public fetchViewContent(Landroid/view/View;IZ)Landroid/os/Bundle;"
    if old_decl not in text:
        raise SystemExit("patch failed: fetchViewContent declaration not found")
    if "fetchViewContentImpl" not in text:
        text = text.replace(
            old_decl,
            ".method public fetchViewContentImpl(Landroid/view/View;IZ)Landroid/os/Bundle;",
            1,
        )
        wrapper = (
            "\n\n.method public fetchViewContent(Landroid/view/View;IZ)Landroid/os/Bundle;\n"
            "    .locals 3\n\n"
            "    invoke-static {p1, p2, p3}, " + BRIDGE +
            "->preExtract(Landroid/view/View;IZ)Landroid/os/Bundle;\n\n"
            "    move-result-object v0\n\n"
            "    if-eqz v0, :orig\n\n"
            "    return-object v0\n\n"
            "    :orig\n"
            "    invoke-virtual {p0, p1, p2, p3}, Lcom/miui/catcherpatch/ViewContentFetcher;"
            "->fetchViewContentImpl(Landroid/view/View;IZ)Landroid/os/Bundle;\n\n"
            "    move-result-object v0\n\n"
            "    invoke-static {p1, p2, p3, v0}, " + BRIDGE +
            "->enhanceFetchViewContent(Landroid/view/View;IZLandroid/os/Bundle;)Landroid/os/Bundle;\n\n"
            "    move-result-object v1\n\n"
            "    return-object v1\n"
            ".end method\n"
        )
        text = text.rstrip() + wrapper
        print("patched: ViewContentFetcher.fetchViewContent wrapper")
    else:
        print("skip: ViewContentFetcher already wrapped")
    write(path, text)


def patch_datachub(decoded):
    path = os.path.join(decoded, "smali", "d", "c.smali")
    text = read(path)
    if BRIDGE + "->deliverContent(" in text:
        print("skip: d/c.b already patched")
        return
    text = replace_once(
        text,
        r"invoke-static \{\}, Lmiui/contentcatcher/sdk/ContentCatcherManager;->getInstance\(\)"
        r"Lmiui/contentcatcher/sdk/ContentCatcherManager;\s*"
        r"move-result-object v1\s*"
        r"invoke-virtual \{v1, v2\}, Lmiui/contentcatcher/sdk/ContentCatcherManager;->onContentCatched"
        r"\(Lmiui/contentcatcher/sdk/Content;\)V",
        "invoke-static {v2}, " + BRIDGE + "->deliverContent(Ljava/lang/Object;)V",
        "d/c.b -> Bridge.deliverContent",
    )
    write(path, text)


def patch_long_press_duration(decoded):
    path = os.path.join(decoded, "smali", "u", "a.smali")
    text = read(path)
    if BRIDGE + "->getLongPressDuration()I" in text:
        print("skip: u/a.smali long-press duration already patched")
        return

    text = replace_once(
        text,
        r"invoke-static \{\}, Landroid/view/ViewConfiguration;->getLongPressTimeout\(\)I\s*\r?\n\s*"
        r"move-result p2\s*\r?\n\s*"
        r"add-int/lit8 p2, p2, 0x32",
        "invoke-static {}, " + BRIDGE + "->getLongPressDuration()I\n\n    move-result p2",
        "u/a.<init> -> Bridge.getLongPressDuration",
    )

    pattern = (
        r"int-to-long v1, v5\s*\r?\n\s*"
        r"(invoke-virtual \{v4, v0, v1, v2\}, Landroid/os/Handler;->sendMessageDelayed\(Landroid/os/Message;J\)Z)"
    )
    text, count = re.subn(
        pattern,
        "invoke-static {}, " + BRIDGE + "->getLongPressDuration()I\n\n"
        "    move-result v1\n\n"
        "    int-to-long v1, v1\n\n"
        r"    \1",
        text,
    )
    if count != 2:
        raise SystemExit("patch failed: u/a.smali sendMessageDelayed (matches=%d, expected 2)" % count)
    print("patched: u/a.smali sendMessageDelayed -> Bridge.getLongPressDuration (2 sites)")
    write(path, text)


def main():
    if len(sys.argv) != 2:
        raise SystemExit("usage: patch_aes_smali.py <decoded-dir>")
    decoded = sys.argv[1]
    patch_interceptor(decoded)
    patch_service(decoded)
    patch_fetcher(decoded)
    patch_datachub(decoded)
    patch_long_press_duration(decoded)
    print("done")


if __name__ == "__main__":
    main()
