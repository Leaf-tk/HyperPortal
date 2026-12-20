// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.smart;

import android.content.Context;

import com.github.leaf.hyperportal.util.PortalLog;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Loads bundled smart-recognition rules sourced from shortx-Fluid_Cloud.
 * Mirrors {@link com.github.leaf.hyperportal.target.TargetRuleStore} so SystemUI
 * can read the module APK asset directly without touching the module process.
 */
public final class SmartRuleStore {

    private static final String TAG = "HyperPortal/SmartRules";
    private static final String ASSET_NAME = "smart_rules.json";

    private static volatile Rules sRules;
    private static volatile String sModuleApkPath;

    private SmartRuleStore() {
    }

    public static void setModuleApkPath(String path) {
        sModuleApkPath = path;
        sRules = null;
    }

    public static Rules get(Context context) {
        Rules cached = sRules;
        if (cached != null) {
            return cached;
        }
        synchronized (SmartRuleStore.class) {
            if (sRules == null) {
                sRules = load(context);
            }
            return sRules;
        }
    }

    private static Rules load(Context context) {
        try {
            String raw = readAsset(context);
            if (raw != null && !raw.isEmpty()) {
                return parseJson(raw);
            }
        } catch (Throwable t) {
            PortalLog.w(TAG, "smart_rules.json unavailable, using empty fallback", t);
        }
        return empty();
    }

    public static Rules empty() {
        return new Rules(defaultConfig(), Collections.emptyList(), Collections.emptyList());
    }

    public static Config defaultConfig() {
        return new Config(
                Arrays.asList("com", "cn", "top", "love", "xyz", "net", "org", "vip", "cloud",
                        "online", "icu", "fun", "work", "tv", "wiki", "email", "plus", "co", "ltd",
                        "shop", "tech", "wang", "site", "xin", "store", "art", "cc", "website",
                        "press", "space", "beer", "luxe", "video", "group", "ren", "fit", "yoga",
                        "pro", "ink", "info", "mobi", "kim", "red", "run", "chat", "cool", "zone",
                        "host", "biz", "me", "so", "be"),
                Arrays.asList("qq.com", "126.com", "163.com", "139.com", "gmail.com", "hotmail.com",
                        "sohu.com", "sina.com", "sina.cn", "foxmail.com", "outlook.com",
                        "aliyun.com", "tom.com", "yeah.net", "live.cn", "msn.com"),
                Arrays.asList("提取码：", "密码：", "提取码:", "密码:", "访问码:", "访问码：", "提取码 : "),
                Collections.singletonList("123pan.com"),
                Collections.emptyList(),
                Arrays.asList("com.jingdong.app.mall", "com.taobao.taobao",
                        "air.svran.browser.nb", "com.trianguloy.urlchecker", "com.tmall.wireless",
                        "com.thestore.main", "android", "com.nyehueh.fluidcloud",
                        "com.android.intentresolver", "com.github.leaf.hyperportal"),
                "qwertyuiopasdfghjklzxcvbnmQWERTYUIOPASDFGHJKLZXCVBNM#_/-:?%@=.&,，；;1234567890"
        );
    }

    public static Rules parseJson(String jsonText) throws Exception {
        JSONObject root = new JSONObject(jsonText);
        Config config = parseConfig(root.optJSONObject("config"));
        List<Rule> rules = parseRules(root.optJSONArray("rules"));
        List<Rule> noLinkRules = parseRules(root.optJSONArray("nolinkrules"));
        return new Rules(config, rules, noLinkRules);
    }

    private static Config parseConfig(JSONObject obj) {
        if (obj == null) {
            return defaultConfig();
        }
        Config fallback = defaultConfig();
        List<String> tlds = stringList(obj.optJSONArray("topLevelDomains"));
        List<String> emails = stringList(obj.optJSONArray("emailKeywords"));
        List<String> codeKw = stringList(obj.optJSONArray("extractionCodeKeywords"));
        List<String> httpsKw = stringList(obj.optJSONArray("useHttpsKeywords"));
        List<String> blacklist = stringList(obj.optJSONArray("linkBlacklistKeywords"));
        List<String> browserBlacklist = stringList(obj.optJSONArray("browserPackageBlacklist"));
        String allowChar = obj.optString("allowChar", fallback.allowChar);
        return new Config(
                tlds.isEmpty() ? fallback.topLevelDomains : tlds,
                emails.isEmpty() ? fallback.emailKeywords : emails,
                codeKw.isEmpty() ? fallback.extractionCodeKeywords : codeKw,
                httpsKw.isEmpty() ? fallback.useHttpsKeywords : httpsKw,
                blacklist,
                browserBlacklist.isEmpty() ? fallback.browserPackageBlacklist : browserBlacklist,
                allowChar.isEmpty() ? fallback.allowChar : allowChar
        );
    }

    private static List<Rule> parseRules(JSONArray array) {
        if (array == null) {
            return Collections.emptyList();
        }
        List<Rule> result = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) {
            JSONObject obj = array.optJSONObject(i);
            if (obj == null) continue;
            String name = obj.optString("name", "");
            String type = obj.optString("type", "").toLowerCase(Locale.US);
            List<String> triggers = stringList(obj.optJSONArray("tigger"));
            if (triggers.isEmpty()) {
                triggers = stringList(obj.optJSONArray("trigger"));
            }
            if (name.isEmpty() || type.isEmpty() || triggers.isEmpty()) {
                continue;
            }
            String check = optNullableString(obj, "check");
            String pkg = optNullableString(obj, "pkg");
            String activityName = optNullableString(obj, "activityname");
            String title = optNullableString(obj, "title");
            String message = optNullableString(obj, "message");
            String icon = optNullableString(obj, "icon");
            ConditionGroup topCondition = parseConditionGroup(obj.optJSONObject("topcondition"), "Any");
            List<CustomVar> customVars = parseCustomVars(obj.optJSONArray("Custom_variable"));
            List<RuleBranch> branches = parseBranches(obj.optJSONArray("rule"));
            result.add(new Rule(name, type, triggers, check, pkg, activityName,
                    title, message, icon, topCondition, customVars, branches));
        }
        return result;
    }

    private static List<CustomVar> parseCustomVars(JSONArray array) {
        if (array == null) {
            return Collections.emptyList();
        }
        List<CustomVar> result = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) {
            JSONObject obj = array.optJSONObject(i);
            if (obj == null) continue;
            String name = obj.optString("name", "");
            if (name.isEmpty()) continue;
            String action = obj.optString("action", "match").toLowerCase(Locale.US);
            String text = obj.optString("text", "");
            String pattern = obj.optString("pattern", "");
            String replacement = obj.optString("replacement", "");
            String valueText = obj.optString("valuetext", "");
            int index = obj.has("index") ? obj.optInt("index", 1) : 1;
            result.add(new CustomVar(name, action, text, pattern, replacement, valueText, index));
        }
        return result;
    }

    private static List<RuleBranch> parseBranches(JSONArray array) {
        if (array == null) {
            return Collections.emptyList();
        }
        List<RuleBranch> result = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) {
            JSONObject obj = array.optJSONObject(i);
            if (obj == null) continue;
            String ruleText = obj.optString("rule_text", "");
            String tactic = obj.optString("many_condition_tactic", "All");
            List<Condition> conditions = parseConditions(obj.optJSONArray("condition"));
            result.add(new RuleBranch(ruleText, new ConditionGroup(conditions, tactic)));
        }
        return result;
    }

    private static ConditionGroup parseConditionGroup(JSONObject obj, String defaultTactic) {
        if (obj == null) return null;
        String tactic = obj.optString("many_condition_tactic", defaultTactic);
        List<Condition> conditions = parseConditions(obj.optJSONArray("condition"));
        if (conditions.isEmpty()) return null;
        return new ConditionGroup(conditions, tactic);
    }

    private static List<Condition> parseConditions(JSONArray array) {
        if (array == null) {
            return Collections.emptyList();
        }
        List<Condition> result = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) {
            JSONObject obj = array.optJSONObject(i);
            if (obj == null) continue;
            String type = obj.optString("condition_type", "").toLowerCase(Locale.US);
            String textVar = obj.optString("condition_text", "");
            String pattern = obj.optString("condition_pattern", "");
            result.add(new Condition(type, textVar, pattern));
        }
        return result;
    }

    private static String optNullableString(JSONObject obj, String key) {
        if (!obj.has(key) || obj.isNull(key)) {
            return null;
        }
        String value = obj.optString(key, null);
        return (value == null || value.isEmpty()) ? null : value;
    }

    private static List<String> stringList(JSONArray array) {
        if (array == null) {
            return Collections.emptyList();
        }
        List<String> result = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) {
            String value = array.optString(i, "");
            if (!value.isEmpty()) {
                result.add(value);
            }
        }
        return result;
    }

    private static String readAsset(Context context) throws Exception {
        String apkPath = sModuleApkPath;
        if (apkPath != null && new File(apkPath).isFile()) {
            try (ZipFile zip = new ZipFile(apkPath)) {
                ZipEntry entry = zip.getEntry("assets/" + ASSET_NAME);
                if (entry != null) {
                    return readStream(zip.getInputStream(entry));
                }
            } catch (Throwable ignored) {
            }
        }
        InputStream input = null;
        try {
            input = context.getAssets().open(ASSET_NAME);
        } catch (Throwable ignored) {
        }
        if (input == null) {
            try {
                Context module = context.createPackageContext(
                        "com.github.leaf.hyperportal",
                        Context.CONTEXT_IGNORE_SECURITY);
                input = module.getAssets().open(ASSET_NAME);
            } catch (Throwable ignored) {
            }
        }
        if (input == null) {
            try {
                input = SmartRuleStore.class.getClassLoader()
                        .getResourceAsStream("assets/" + ASSET_NAME);
            } catch (Throwable ignored) {
            }
        }
        return input == null ? null : readStream(input);
    }

    private static String readStream(InputStream input) throws Exception {
        try (InputStream stream = input;
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = stream.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            return output.toString("UTF-8");
        }
    }

    public static final class Config {
        public final List<String> topLevelDomains;
        public final List<String> emailKeywords;
        public final List<String> extractionCodeKeywords;
        public final List<String> useHttpsKeywords;
        public final List<String> linkBlacklistKeywords;
        public final List<String> browserPackageBlacklist;
        public final String allowChar;

        public Config(List<String> topLevelDomains,
                      List<String> emailKeywords,
                      List<String> extractionCodeKeywords,
                      List<String> useHttpsKeywords,
                      List<String> linkBlacklistKeywords,
                      List<String> browserPackageBlacklist,
                      String allowChar) {
            this.topLevelDomains = Collections.unmodifiableList(new ArrayList<>(topLevelDomains));
            this.emailKeywords = Collections.unmodifiableList(new ArrayList<>(emailKeywords));
            this.extractionCodeKeywords = Collections.unmodifiableList(new ArrayList<>(extractionCodeKeywords));
            this.useHttpsKeywords = Collections.unmodifiableList(new ArrayList<>(useHttpsKeywords));
            this.linkBlacklistKeywords = Collections.unmodifiableList(new ArrayList<>(linkBlacklistKeywords));
            this.browserPackageBlacklist = Collections.unmodifiableList(new ArrayList<>(browserPackageBlacklist));
            this.allowChar = allowChar == null ? "" : allowChar;
        }
    }

    public static final class CustomVar {
        public final String name;
        public final String action;
        public final String text;
        public final String pattern;
        public final String replacement;
        public final String valueText;
        public final int index;

        public CustomVar(String name, String action, String text, String pattern,
                         String replacement, String valueText, int index) {
            this.name = name;
            this.action = action == null || action.isEmpty() ? "match" : action;
            this.text = text == null ? "" : text;
            this.pattern = pattern == null ? "" : pattern;
            this.replacement = replacement == null ? "" : replacement;
            this.valueText = valueText == null ? "" : valueText;
            this.index = index;
        }
    }

    public static final class Condition {
        public final String type;
        public final String textVar;
        public final String pattern;

        public Condition(String type, String textVar, String pattern) {
            this.type = type == null ? "" : type;
            this.textVar = textVar == null ? "" : textVar;
            this.pattern = pattern == null ? "" : pattern;
        }
    }

    public static final class ConditionGroup {
        public final List<Condition> conditions;
        public final String tactic;

        public ConditionGroup(List<Condition> conditions, String tactic) {
            this.conditions = conditions == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(conditions));
            this.tactic = tactic == null || tactic.isEmpty() ? "All" : tactic;
        }
    }

    public static final class RuleBranch {
        public final String ruleText;
        public final ConditionGroup conditionGroup;

        public RuleBranch(String ruleText, ConditionGroup conditionGroup) {
            this.ruleText = ruleText == null ? "" : ruleText;
            this.conditionGroup = conditionGroup;
        }
    }

    public static final class Rule {
        public final String name;
        public final String type;
        public final List<String> triggers;
        public final String check;
        public final String pkg;
        public final String activityName;
        public final String title;
        public final String message;
        public final String icon;
        public final ConditionGroup topCondition;
        public final List<CustomVar> customVars;
        public final List<RuleBranch> branches;

        public Rule(String name, String type, List<String> triggers, String check,
                    String pkg, String activityName, String title, String message,
                    String icon, ConditionGroup topCondition, List<CustomVar> customVars,
                    List<RuleBranch> branches) {
            this.name = name;
            this.type = type;
            this.triggers = Collections.unmodifiableList(new ArrayList<>(triggers));
            this.check = check;
            this.pkg = pkg;
            this.activityName = activityName;
            this.title = title;
            this.message = message;
            this.icon = icon;
            this.topCondition = topCondition;
            this.customVars = customVars == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(customVars));
            this.branches = branches == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(branches));
        }
    }

    public static final class Rules {
        public final Config config;
        public final List<Rule> rules;
        public final List<Rule> noLinkRules;

        public Rules(Config config, List<Rule> rules, List<Rule> noLinkRules) {
            this.config = config == null ? defaultConfig() : config;
            this.rules = rules == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(rules));
            this.noLinkRules = noLinkRules == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(noLinkRules));
        }
    }
}
