"""Generate ``aes/src/dev/dragshare/catcher/LivePhotoRules.java`` from ColorOS 17's
``DirectService.db`` (``scene_rule`` rows where ``scene='liveExtraction'``).

Each output row is pipe separated so the AES hook needs no asset loading at runtime
(the AES APK is repacked by swapping dex files only):

    pkg | activity | behaviorCsv | viewCsv | assistCsv | livePhotoVersion | widthCsv | heightCsv | idRegTilde | idRegClsCsv

- ``activity``: ``pageControlName`` (``*`` when wildcard / ``-1`` / blank).
- ``behaviorCsv``: ``behaviorClassName`` (matches ``getAccessibilityClassName()`` or
  ``TextureView`` / ``SurfaceView`` instance checks).
- ``viewCsv``: union of ``viewClassName`` and ``viewClassNameV2`` (order-preserving).
- ``assistCsv``: ``assistCoverViewClassNames`` (sibling/overlapping cover ImageViews).
- ``livePhotoVersion``: ``livePhotoVersion`` (defaults to 1; <=0 normalized to 1).
- ``widthCsv`` / ``heightCsv``: ``widthList`` / ``heightList`` parallel arrays
  (Xiaobu ``AnimationAdaptRule`` OR-criterion on ViewNode width/height).

usage:
    python tools/gen_live_rules.py [--src PATH] [--out PATH]
"""
import argparse
import json
import sqlite3
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_SRC = Path(
    r"C:\Users\liu\.gemini\antigravity\brain"
    r"\a46a0ea4-070d-4fac-9225-bf95b6909277\scratch\DirectService.db"
)
DEFAULT_OUT = ROOT / "aes" / "src" / "dev" / "dragshare" / "catcher" / "LivePhotoRules.java"

QUERY = (
    "SELECT appName, pageName, pageControlName, viewId, type, ext "
    "FROM scene_rule WHERE scene='liveExtraction'"
)


def package_from_app_name(app_name):
    name = (app_name or "").strip()
    if "-" in name:
        tail = name.rsplit("-", 1)[1].strip()
        if "." in tail and " " not in tail:
            return tail
    if "." in name and " " not in name:
        return name
    raise ValueError("cannot extract package name from appName=%r" % app_name)


def as_str_list(value):
    if not isinstance(value, list):
        return []
    out = []
    for item in value:
        if isinstance(item, str):
            s = item.strip()
            if s and s not in out:
                out.append(s)
    return out


def csv_of(values):
    for v in values:
        if "|" in v or "," in v or "\n" in v or "\r" in v:
            raise ValueError("illegal character in class name: %r" % v)
    return ",".join(values)


def parse_rows(db_path):
    con = sqlite3.connect(str(db_path))
    try:
        raw_rows = con.execute(QUERY).fetchall()
    finally:
        con.close()

    parsed = set()
    rows = []
    for app_name, _page_name, page_control, _view_id, _type, ext_raw in raw_rows:
        pkg = package_from_app_name(app_name)
        activity = (page_control or "").strip()
        if not activity or activity == "-1":
            activity = "*"
        if "|" in activity or "\n" in activity:
            continue
        ext = json.loads(ext_raw) if ext_raw else []
        if isinstance(ext, dict):
            ext = [ext]
        if not isinstance(ext, list):
            continue
        for item in ext:
            if not isinstance(item, dict):
                continue
            behavior = as_str_list(item.get("behaviorClassName"))
            views = as_str_list(item.get("viewClassName"))
            for v in as_str_list(item.get("viewClassNameV2")):
                if v not in views:
                    views.append(v)
            assist = as_str_list(item.get("assistCoverViewClassNames"))
            try:
                version = int(item.get("livePhotoVersion", 1))
            except (TypeError, ValueError):
                version = 1
            if version <= 0:
                version = 1
            widths = []
            heights = []
            raw_w = item.get("widthList")
            raw_h = item.get("heightList")
            if isinstance(raw_w, list) and isinstance(raw_h, list) and len(raw_w) == len(raw_h):
                for wv, hv in zip(raw_w, raw_h):
                    try:
                        widths.append(int(wv))
                        heights.append(int(hv))
                    except (TypeError, ValueError):
                        pass
            id_reg = as_str_list(item.get("idRegular"))
            id_reg_cls = as_str_list(item.get("idRegularClassName"))
            for pat in id_reg:
                if "~" in pat or "|" in pat or "\n" in pat:
                    raise ValueError("illegal separator in idRegular: %r" % pat)
            row = "|".join([
                pkg, activity, csv_of(behavior), csv_of(views),
                csv_of(assist), str(version),
                ",".join(str(x) for x in widths),
                ",".join(str(x) for x in heights),
                "~".join(id_reg),
                csv_of(id_reg_cls),
            ])
            if row not in parsed:
                parsed.add(row)
                rows.append(row)

    rows.sort(key=lambda r: tuple(r.split("|")[:2]) + (r,))
    return rows


def java_literal(s):
    return '"' + s.replace("\\", "\\\\").replace('"', '\\"') + '"'


def emit(rows, out_path):
    lines = [
        "package dev.dragshare.catcher;",
        "",
        "import java.util.ArrayList;",
        "import java.util.Collections;",
        "import java.util.HashMap;",
        "import java.util.List;",
        "import java.util.Map;",
        "",
        "/**",
        " * GENERATED FILE - do not edit by hand.",
        " *",
        " * Regenerate with: python tools/gen_live_rules.py",
        " * Source: ColorOS 17 DirectService.db scene_rule (scene='liveExtraction').",
        " * Row format:",
        " *   pkg|activity|behaviorCsv|viewCsv|assistCsv|livePhotoVersion|widthCsv|heightCsv|idRegTilde|idRegClsCsv",
        " *",
        " * Pure Java (no Android imports) so it runs in the AES dex and JVM unit tests.",
        " */",
        "public final class LivePhotoRules {",
        "    private LivePhotoRules() {",
        "    }",
        "",
        "    public static final int ROW_COUNT = %d;" % len(rows),
        "",
        "    private static final String[] ROWS = {",
    ]
    for row in rows:
        lines.append("            %s," % java_literal(row))
    lines += [
        "    };",
        "",
        "    private static final Map<String, List<Rule>> PACKAGE_CACHE =",
        "            new HashMap<String, List<Rule>>();",
        "",
        "    public static final class Rule {",
        "        public final String packageName;",
        "        public final String activityName;",
        "        public final String[] behaviorClassNames;",
        "        public final String[] viewClassNames;",
        "        public final String[] assistCoverViewClassNames;",
        "        public final int livePhotoVersion;",
        "        public final int[] widthList;",
        "        public final int[] heightList;",
        "        public final String[] idRegular;",
        "        public final String[] idRegularClassName;",
        "",
        "        private Rule(String packageName, String activityName,",
        "                     String[] behaviorClassNames, String[] viewClassNames,",
        "                     String[] assistCoverViewClassNames, int livePhotoVersion,",
        "                     int[] widthList, int[] heightList,",
        "                     String[] idRegular, String[] idRegularClassName) {",
        "            this.packageName = packageName;",
        "            this.activityName = activityName;",
        "            this.behaviorClassNames = behaviorClassNames;",
        "            this.viewClassNames = viewClassNames;",
        "            this.assistCoverViewClassNames = assistCoverViewClassNames;",
        "            this.livePhotoVersion = livePhotoVersion;",
        "            this.widthList = widthList;",
        "            this.heightList = heightList;",
        "            this.idRegular = idRegular;",
        "            this.idRegularClassName = idRegularClassName;",
        "        }",
        "",
        "        public boolean hasIdRegularClass(String clsName) {",
        "            return contains(idRegularClassName, clsName);",
        "        }",
        "",
        "        /** Xiaobu checkAnimation size branch: width/height pair match (either orientation). */",
        "        public boolean matchesWidthHeight(int w, int h) {",
        "            if (widthList == null || heightList == null) return false;",
        "            int n = Math.min(widthList.length, heightList.length);",
        "            for (int i = 0; i < n; i++) {",
        "                int lw = widthList[i];",
        "                int lh = heightList[i];",
        "                if ((w == lw && h == lh) || (w == lh && h == lw)) return true;",
        "            }",
        "            return false;",
        "        }",
        "",
        "        public boolean matchesActivity(String activity) {",
        "            return \"*\".equals(activityName) || activityName.equals(activity);",
        "        }",
        "",
        "        public boolean hasBehaviorClass(String className) {",
        "            return contains(behaviorClassNames, className);",
        "        }",
        "",
        "        public boolean hasViewClass(String className) {",
        "            return contains(viewClassNames, className);",
        "        }",
        "",
        "        public boolean hasAssistCoverClass(String className) {",
        "            return contains(assistCoverViewClassNames, className);",
        "        }",
        "",
        "        public boolean isLiveClass(String className) {",
        "            return hasBehaviorClass(className) || hasViewClass(className);",
        "        }",
        "    }",
        "",
        "    private static boolean contains(String[] values, String target) {",
        "        if (values == null || target == null) return false;",
        "        for (String v : values) {",
        "            if (target.equals(v)) return true;",
        "        }",
        "        return false;",
        "    }",
        "",
        "    public static boolean hasRulesForPackage(String pkg) {",
        "        return !rulesForPackage(pkg).isEmpty();",
        "    }",
        "",
        "    public static List<Rule> rulesForPackage(String pkg) {",
        "        if (pkg == null || pkg.isEmpty()) return Collections.emptyList();",
        "        synchronized (PACKAGE_CACHE) {",
        "            List<Rule> cached = PACKAGE_CACHE.get(pkg);",
        "            if (cached != null) return cached;",
        "            List<Rule> list = new ArrayList<Rule>();",
        "            for (String row : ROWS) {",
        "                Rule r = parseRow(row);",
        "                if (pkg.equals(r.packageName)) {",
        "                    list.add(r);",
        "                }",
        "            }",
        "            List<Rule> result = Collections.unmodifiableList(list);",
        "            PACKAGE_CACHE.put(pkg, result);",
        "            return result;",
        "        }",
        "    }",
        "",
        "    /**",
        "     * Rules for (pkg, activity). When activity is unknown (null), returns all",
        "     * rules for the package; otherwise only activity-exact and '*' rules.",
        "     */",
        "    public static List<Rule> matchRules(String pkg, String activity) {",
        "        List<Rule> forPkg = rulesForPackage(pkg);",
        "        if (forPkg.isEmpty() || activity == null) return forPkg;",
        "        List<Rule> out = new ArrayList<Rule>();",
        "        for (Rule r : forPkg) {",
        "            if (r.matchesActivity(activity)) out.add(r);",
        "        }",
        "        return out.isEmpty() ? Collections.<Rule>emptyList() : Collections.unmodifiableList(out);",
        "    }",
        "",
        "    private static Rule parseRow(String row) {",
        "        String[] parts = row.split(\"\\\\|\", -1);",
        "        String pkg = parts.length > 0 ? parts[0] : \"\";",
        "        String activity = parts.length > 1 && !parts[1].isEmpty() ? parts[1] : \"*\";",
        "        String[] behavior = splitCsv(parts.length > 2 ? parts[2] : \"\");",
        "        String[] views = splitCsv(parts.length > 3 ? parts[3] : \"\");",
        "        String[] assist = splitCsv(parts.length > 4 ? parts[4] : \"\");",
        "        int version = 1;",
        "        if (parts.length > 5) {",
        "            try {",
        "                version = Integer.parseInt(parts[5]);",
        "            } catch (NumberFormatException ignored) {",
        "            }",
        "        }",
        "        if (version <= 0) version = 1;",
        "        int[] widths = parseInts(parts.length > 6 ? parts[6] : \"\");",
        "        int[] heights = parseInts(parts.length > 7 ? parts[7] : \"\");",
        "        String[] idReg = splitTilde(parts.length > 8 ? parts[8] : \"\");",
        "        String[] idRegCls = splitCsv(parts.length > 9 ? parts[9] : \"\");",
        "        return new Rule(pkg, activity, behavior, views, assist, version, widths, heights, idReg, idRegCls);",
        "    }",
        "",
        "    private static String[] splitTilde(String s) {",
        "        if (s == null || s.isEmpty()) return new String[0];",
        "        return s.split(\"~\", -1);",
        "    }",
        "",
        "    private static int[] parseInts(String csv) {",
        "        if (csv == null || csv.isEmpty()) return new int[0];",
        "        String[] parts = csv.split(\",\", -1);",
        "        int[] out = new int[parts.length];",
        "        for (int i = 0; i < parts.length; i++) {",
        "            try {",
        "                out[i] = Integer.parseInt(parts[i]);",
        "            } catch (NumberFormatException ignored) {",
        "                out[i] = 0;",
        "            }",
        "        }",
        "        return out;",
        "    }",
        "",
        "    private static String[] splitCsv(String csv) {",
        "        if (csv == null || csv.isEmpty()) return new String[0];",
        "        return csv.split(\",\", -1);",
        "    }",
        "}",
    ]
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", type=Path, default=DEFAULT_SRC)
    ap.add_argument("--out", type=Path, default=DEFAULT_OUT)
    args = ap.parse_args()
    rows = parse_rows(args.src)
    emit(rows, args.out)
    pkgs = sorted({r.split("|")[0] for r in rows})
    print("live rules: %d rows, %d packages -> %s" % (len(rows), len(pkgs), args.out))


if __name__ == "__main__":
    main()
