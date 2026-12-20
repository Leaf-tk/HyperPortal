// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.smart;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java rule matcher ported from shortx-Fluid_Cloud's core.js engine.
 * Supports link cleanup, extraction-code rollback binding, custom variables
 * (match/replace/splicing), conditional branch selection, topcondition priority,
 * rein re-entry rules, adaptive app checks, and email/phone/address fallbacks.
 */
public final class SmartActionMatcher {

    public static final String TYPE_URL = "url";
    public static final String TYPE_INTENT = "intent";
    public static final String TYPE_PKG = "pkg";
    public static final String TYPE_DIAL = "dial";
    public static final String TYPE_MAIL = "mail";

    private static final String EXTRACTION_TOKEN = "Extractioncode:";
    private static final String CODE_DELIMITER = " 提取码:";
    private static final int MAX_REIN_DEPTH = 2;

    private static final Pattern BRACKET_NOISE = Pattern.compile("\\[[^\\]]*\\]");
    private static final Pattern TOKEN_SPLIT = Pattern.compile("\\n|,|，|；|;|\\s+");
    private static final Pattern CODE_EXTRACT = Pattern.compile("Extractioncode:([A-Za-z0-9]+)");
    private static final Pattern NON_ALNUM = Pattern.compile("[^a-zA-Z0-9]");
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "[^\\s@]+@[^\\s@]+\\.[^\\s@]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern PHONE_PATTERN = Pattern.compile(
            "^[+]?[0-9][0-9\\s\\-()]{5,19}$");
    private static final Pattern ADDRESS_REGION = Pattern.compile("[省市区县]");
    private static final Pattern ADDRESS_ROAD = Pattern.compile("[路街道镇乡村]");
    private static final Pattern ADDRESS_NUMBER = Pattern.compile("[号弄栋楼室]");
    private static final Pattern ADDRESS_BUILDING = Pattern.compile("[大厦广场小区园区花园公寓中心]");

    private static final String[][] MAP_FALLBACKS = new String[][]{
            {"com.autonavi.minimap", "amapuri://search/general?sourceApplication=hyperportal&keyword="},
            {"com.baidu.BaiduMap", "baidumap://map/place/search?src=hyperportal&query="},
            {"com.tencent.map", "qqmap://map/search?keyword="},
            {"com.google.android.apps.maps", "geo:0,0?q="},
    };

    private static final Map<String, Pattern> REGEX_CACHE = new ConcurrentHashMap<>();

    private SmartActionMatcher() {
    }

    /** Abstraction over PackageManager so matching stays pure and unit-testable. */
    public interface PackageProbe {
        boolean isPackageInstalled(String packageName);

        List<String> resolveViewPackages(String uri);

        String resolveOpenActivity(String uri, String packageName);

        String resolveDefaultBrowser();

        String resolveDefaultDialer();

        String resolveDefaultMail();

        String getAppLabel(String packageName);
    }

    public static final class MatchResult {
        public final String type;
        public final String ruleName;
        public final String label;
        public final String packageName;
        public final String activityName;
        public final String targetUri;
        public final String copyText;
        public final String scenario;

        public MatchResult(String type, String ruleName, String label, String packageName,
                           String activityName, String targetUri, String copyText, String scenario) {
            this.type = type;
            this.ruleName = ruleName;
            this.label = label;
            this.packageName = packageName;
            this.activityName = activityName;
            this.targetUri = targetUri;
            this.copyText = copyText == null || copyText.isEmpty() ? null : copyText;
            this.scenario = scenario;
        }
    }

    public static MatchResult match(String input, SmartRuleStore.Rules rules, PackageProbe probe) {
        if (input == null || input.trim().isEmpty() || rules == null || probe == null) {
            return null;
        }
        return matchInternal(input, rules, probe, 0, new HashSet<>());
    }

    private static MatchResult matchInternal(String input,
                                             SmartRuleStore.Rules rules,
                                             PackageProbe probe,
                                             int depth,
                                             Set<String> seenInputs) {
        if (input == null || input.trim().isEmpty() || depth > MAX_REIN_DEPTH) {
            return null;
        }
        if (!seenInputs.add(input)) {
            return null;
        }

        List<String> links = recognizeLinks(input, rules.config);
        if (!links.isEmpty()) {
            // Check link rules against the first recognized link (same as core.js OpenMain flow).
            for (String linkEntry : links) {
                List<MatchResult> linkMatches = matchLinkRules(input, linkEntry, rules, probe);
                if (!linkMatches.isEmpty()) {
                    return linkMatches.get(0);
                }
            }
        }

        // Try no-link rules (e.g. ShortX intent trigger or rein rewrite like 点转义).
        MatchResult noLink = matchNoLinkRules(input, rules, probe, depth, seenInputs);
        if (noLink != null) {
            return noLink;
        }

        // Adaptive handler or default browser fallback for any recognized URL.
        if (!links.isEmpty()) {
            String firstEntry = links.get(0);
            String[] split = splitLinkAndCode(firstEntry);
            String link = split[0];
            String code = split[1];
            List<String> adaptive = checkUriPackages(link, rules.config, probe);
            if (!adaptive.isEmpty()) {
                String pkg = adaptive.get(0);
                String appName = nonEmpty(probe.getAppLabel(pkg), pkg);
                return new MatchResult(TYPE_PKG, appName, openLabel(appName), pkg,
                        probe.resolveOpenActivity(link, pkg), link, code, "app_link");
            }
            String browser = probe.resolveDefaultBrowser();
            return new MatchResult(TYPE_URL, "link", "打开链接", browser,
                    null, link, code, "url");
        }

        // Fallback semantic scenarios only on top-level input.
        if (depth == 0) {
            return matchSemanticFallback(input.trim(), probe);
        }
        return null;
    }

    public static List<String> recognizeLinks(String input, SmartRuleStore.Config config) {
        if (input == null || input.isEmpty()) {
            return Collections.emptyList();
        }
        SmartRuleStore.Config cfg = config == null ? SmartRuleStore.defaultConfig() : config;
        String cleaned = removeDisallowedChars(input, cfg);
        List<String> screened = screeningParagraphs(cleaned, cfg);
        List<String> withScheme = addRequestHead(screened, cfg);
        return cleanBlacklist(withScheme, cfg);
    }

    private static String removeDisallowedChars(String text, SmartRuleStore.Config cfg) {
        String out = text;
        for (String kw : cfg.extractionCodeKeywords) {
            if (!kw.isEmpty()) {
                out = out.replace(kw, " " + EXTRACTION_TOKEN);
            }
        }
        out = BRACKET_NOISE.matcher(out).replaceAll("").trim();

        StringBuilder sb = new StringBuilder(out.length());
        String allow = cfg.allowChar;
        for (int i = 0; i < out.length(); i++) {
            char ch = out.charAt(i);
            if (ch == ' ' || ch == '\n' || allow.indexOf(ch) >= 0) {
                sb.append(ch);
            }
        }
        return sb.toString().trim();
    }

    private static List<String> screeningParagraphs(String text, SmartRuleStore.Config cfg) {
        String prepared = text
                .replace("http://", " http://")
                .replace("https://", " https://");
        String[] rawTokens = TOKEN_SPLIT.split(prepared);
        List<String> tokens = new ArrayList<>(rawTokens.length);
        for (String token : rawTokens) {
            String trimmed = token.trim();
            if (!trimmed.isEmpty()) {
                tokens.add(trimmed);
            }
        }

        List<String> output = new ArrayList<>();
        List<String> candidates = new ArrayList<>();
        List<ExtractionEntry> codes = new ArrayList<>();

        for (int i = 0; i < tokens.size(); i++) {
            String token = tokens.get(i);
            if (token.contains(EXTRACTION_TOKEN)) {
                Matcher matcher = CODE_EXTRACT.matcher(token);
                String clean = matcher.find() ? matcher.group(1) : "";
                codes.add(new ExtractionEntry(i, clean));
            }
        }

        // Round 1: tokens with ".<tld>/" (explicit path).
        for (String tld : cfg.topLevelDomains) {
            String marker = "." + tld + "/";
            int minLen = tld.length() + 2;
            for (String token : tokens) {
                if (token.contains(marker) && token.length() > minLen) {
                    if (isUniqueByHostless(token, output)) {
                        output.add(token);
                    }
                } else if (isUniqueByHostless(token, candidates)) {
                    candidates.add(token);
                }
            }
        }

        // Round 2: bare domains ending with ".<tld>" (excluding known email domains)
        // or explicit http(s):// links containing a dot.
        for (String tld : cfg.topLevelDomains) {
            String suffix = "." + tld;
            int minLen = tld.length() + 1;
            for (String candidate : candidates) {
                if (candidate.contains(suffix) && candidate.length() > minLen) {
                    if (candidate.endsWith(suffix)) {
                        if (isUniqueByHostless(candidate, output) && !isEmailToken(candidate, cfg)) {
                            output.add(candidate);
                        }
                    }
                } else if ((candidate.contains("http://") || candidate.contains("https://"))
                        && candidate.length() > 8 && candidate.contains(".")) {
                    if (isUniqueByHostless(candidate, output)) {
                        output.add(candidate);
                    }
                }
            }
        }

        // Roll back from each extraction-code marker to attach it to the nearest preceding link.
        for (ExtractionEntry entry : codes) {
            String code = entry.clean;
            if ((code == null || code.isEmpty()) && entry.tokenIndex + 1 < tokens.size()) {
                code = NON_ALNUM.matcher(tokens.get(entry.tokenIndex + 1)).replaceAll("");
            }
            if (code == null || code.isEmpty()) continue;
            for (int j = entry.tokenIndex - 1; j >= 0; j--) {
                String prev = tokens.get(j);
                if (!prev.contains(" ")) {
                    int idx = indexByHostless(prev, output);
                    if (idx >= 0) {
                        if (!output.get(idx).contains("提取码:")) {
                            output.set(idx, output.get(idx) + CODE_DELIMITER + code);
                        } else {
                            output.add(prev + CODE_DELIMITER + code);
                        }
                        break;
                    }
                }
            }
        }
        return output;
    }

    private static List<String> addRequestHead(List<String> links, SmartRuleStore.Config cfg) {
        List<String> out = new ArrayList<>(links.size());
        for (String link : links) {
            if (!link.contains("http://") && !link.contains("https://")) {
                String httpLink = "http://" + link;
                String httpsLink = "https://" + link;
                if (!out.contains(httpLink) && !out.contains(httpsLink)) {
                    boolean useHttps = false;
                    for (String kw : cfg.useHttpsKeywords) {
                        if (!kw.isEmpty() && link.contains(kw)) {
                            useHttps = true;
                            break;
                        }
                    }
                    out.add(useHttps ? httpsLink : httpLink);
                }
            } else if (!out.contains(link)) {
                out.add(link);
            }
        }
        return out;
    }

    private static List<String> cleanBlacklist(List<String> links, SmartRuleStore.Config cfg) {
        if (cfg.linkBlacklistKeywords.isEmpty()) {
            return links;
        }
        List<String> out = new ArrayList<>(links.size());
        for (String link : links) {
            boolean blocked = false;
            for (String kw : cfg.linkBlacklistKeywords) {
                if (!kw.isEmpty() && link.contains(kw)) {
                    blocked = true;
                    break;
                }
            }
            if (!blocked) {
                out.add(link);
            }
        }
        return out;
    }

    private static List<MatchResult> matchLinkRules(String input,
                                                    String linkEntry,
                                                    SmartRuleStore.Rules rules,
                                                    PackageProbe probe) {
        String[] split = splitLinkAndCode(linkEntry);
        String link = split[0];
        String code = split[1];
        boolean withCode = code != null && !code.isEmpty();

        List<MatchResult> results = new ArrayList<>();
        Set<String> seenPackages = new HashSet<>();

        for (SmartRuleStore.Rule rule : rules.rules) {
            if (!matchesAnyTrigger(link, rule.triggers)) {
                continue;
            }
            Map<String, VarValue> vars = new LinkedHashMap<>();
            vars.put("input", new VarValue(input));
            vars.put("link", new VarValue(link));
            vars.put("code", new VarValue(code == null ? "" : code));

            if (TYPE_URL.equals(rule.type) || TYPE_INTENT.equals(rule.type)) {
                List<String> packages = checkTarget(rule.check, rules.config, probe);
                if (packages.isEmpty()) continue;

                EvalResult eval = evaluateRule(rule, vars, withCode);
                if (eval.output == null || eval.output.isEmpty()) continue;

                boolean top = rule.topCondition != null
                        && evaluateConditionGroup(rule.topCondition, withCode, vars);
                if (top) {
                    Collections.reverse(packages);
                }

                for (String pkg : packages) {
                    if (!seenPackages.add(pkg)) continue;
                    String label = resolveRuleLabel(rule, pkg, vars, probe);
                    MatchResult node = new MatchResult(rule.type, rule.name, label, pkg,
                            null, eval.output, eval.copyText, "cloud_rule");
                    if (top) {
                        results.add(0, node);
                    } else {
                        results.add(node);
                    }
                }
            } else if (TYPE_PKG.equals(rule.type)) {
                List<String> packages = checkTarget(rule.pkg, rules.config, probe);
                if (packages.isEmpty()) continue;

                for (String pkg : packages) {
                    if (!seenPackages.add(pkg)) continue;
                    String activity = null;
                    if (rule.pkg != null && rule.pkg.contains("://")) {
                        activity = probe.resolveOpenActivity(rule.pkg, pkg);
                    } else if (rule.activityName != null && !rule.activityName.isEmpty()) {
                        activity = rule.activityName;
                    }
                    String label = resolveRuleLabel(rule, pkg, vars, probe);
                    results.add(new MatchResult(TYPE_PKG, rule.name, label, pkg,
                            activity, link, withCode ? code : null, "cloud_rule"));
                }
            }
        }
        return results;
    }

    private static MatchResult matchNoLinkRules(String input,
                                                SmartRuleStore.Rules rules,
                                                PackageProbe probe,
                                                int depth,
                                                Set<String> seenInputs) {
        for (SmartRuleStore.Rule rule : rules.noLinkRules) {
            if (!matchesAnyTrigger(input, rule.triggers)) {
                continue;
            }
            Map<String, VarValue> vars = new LinkedHashMap<>();
            vars.put("input", new VarValue(input));
            vars.put("code", new VarValue(""));

            if ("rein".equals(rule.type)) {
                EvalResult eval = evaluateRule(rule, vars, false);
                if (eval.output != null && !eval.output.isEmpty() && !eval.output.equals(input)) {
                    MatchResult nested = matchInternal(eval.output, rules, probe, depth + 1, seenInputs);
                    if (nested != null) {
                        return nested;
                    }
                }
            } else if (TYPE_URL.equals(rule.type) || TYPE_INTENT.equals(rule.type)) {
                List<String> packages = checkTarget(rule.check, rules.config, probe);
                if (packages.isEmpty()) continue;
                EvalResult eval = evaluateRule(rule, vars, false);
                if (eval.output == null || eval.output.isEmpty()) continue;
                String pkg = packages.get(0);
                String label = resolveRuleLabel(rule, pkg, vars, probe);
                return new MatchResult(rule.type, rule.name, label, pkg,
                        null, eval.output, null, "nolink_rule");
            }
        }
        return null;
    }

    private static MatchResult matchSemanticFallback(String trimmed, PackageProbe probe) {
        Matcher emailMatcher = EMAIL_PATTERN.matcher(trimmed);
        if (emailMatcher.find() && trimmed.length() <= 160) {
            String email = emailMatcher.group();
            String mailPkg = probe.resolveDefaultMail();
            return new MatchResult(TYPE_MAIL, "email", "打开邮件", mailPkg,
                    null, "mailto:" + email, null, "email");
        }

        if (PHONE_PATTERN.matcher(trimmed).matches()) {
            String digits = trimmed.replaceAll("[^0-9+]", "");
            if (digits.length() >= 7 && digits.length() <= 15) {
                String dialerPkg = probe.resolveDefaultDialer();
                return new MatchResult(TYPE_DIAL, "phone", "拨打电话", dialerPkg,
                        null, "tel:" + digits, null, "phone");
            }
        }

        if (isAddressLike(trimmed)) {
            String encoded = URLEncoder.encode(trimmed, StandardCharsets.UTF_8);
            for (String[] map : MAP_FALLBACKS) {
                if (probe.isPackageInstalled(map[0])) {
                    return new MatchResult(TYPE_URL, "address", "搜索地址", map[0],
                            null, map[1] + encoded, null, "address");
                }
            }
            return new MatchResult(TYPE_URL, "address", "搜索地址", null,
                    null, "geo:0,0?q=" + encoded, null, "address");
        }
        return null;
    }

    private static boolean isAddressLike(String value) {
        if (value.length() < 4 || value.length() > 160) {
            return false;
        }
        int signals = 0;
        if (ADDRESS_REGION.matcher(value).find()) signals++;
        if (ADDRESS_ROAD.matcher(value).find()) signals++;
        if (ADDRESS_NUMBER.matcher(value).find()) signals++;
        if (ADDRESS_BUILDING.matcher(value).find()) signals++;
        if (value.startsWith("地址") || value.contains("地址：") || value.contains("地址:")) {
            signals++;
        }
        return signals >= 2;
    }

    private static String resolveRuleLabel(SmartRuleStore.Rule rule,
                                           String pkg,
                                           Map<String, VarValue> vars,
                                           PackageProbe probe) {
        if (rule.title != null && !rule.title.isEmpty()) {
            resolveVariables(rule.title, vars, rule, new HashSet<>());
            String rendered = substitute(rule.title, vars).trim();
            if (!rendered.isEmpty()) {
                return openLabel(rendered);
            }
        }
        String appName = probe.getAppLabel(pkg);
        return openLabel(nonEmpty(appName, rule.name));
    }

    private static String openLabel(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) return "打开应用";
        return trimmed.startsWith("打开") ? trimmed : "打开" + trimmed;
    }

    private static List<String> checkTarget(String check, SmartRuleStore.Config cfg, PackageProbe probe) {
        if (check == null || check.isEmpty()) {
            return Collections.emptyList();
        }
        if (check.contains("://")) {
            return checkUriPackages(check, cfg, probe);
        }
        if (probe.isPackageInstalled(check)) {
            return new ArrayList<>(Collections.singletonList(check));
        }
        return Collections.emptyList();
    }

    private static List<String> checkUriPackages(String uri, SmartRuleStore.Config cfg, PackageProbe probe) {
        List<String> apps = probe.resolveViewPackages(uri);
        if (apps == null || apps.isEmpty()) {
            return Collections.emptyList();
        }
        String defaultBrowser = probe.resolveDefaultBrowser();
        Set<String> genericBrowsers = new HashSet<>(cfg.browserPackageBlacklist);
        if (defaultBrowser != null && !defaultBrowser.isEmpty()) {
            genericBrowsers.add(defaultBrowser);
        }
        List<String> httpApps = probe.resolveViewPackages("http://example.com");
        if (httpApps != null) genericBrowsers.addAll(httpApps);
        List<String> httpsApps = probe.resolveViewPackages("https://example.com");
        if (httpsApps != null) genericBrowsers.addAll(httpsApps);

        List<String> result = new ArrayList<>();
        for (String pkg : apps) {
            if (pkg != null && !pkg.isEmpty() && !genericBrowsers.contains(pkg) && !result.contains(pkg)) {
                result.add(pkg);
            }
        }
        return result;
    }

    private static EvalResult evaluateRule(SmartRuleStore.Rule rule,
                                           Map<String, VarValue> vars,
                                           boolean withCode) {
        if (rule.branches.isEmpty()) {
            return new EvalResult(null, null);
        }
        int bestCount = 0;
        int bestIndex = 0;
        for (int i = 0; i < rule.branches.size(); i++) {
            SmartRuleStore.RuleBranch branch = rule.branches.get(i);
            SmartRuleStore.ConditionGroup group = branch.conditionGroup;
            if (group == null || group.conditions.isEmpty()) {
                if (bestCount == 0) {
                    bestIndex = i;
                }
                continue;
            }
            if (evaluateConditionGroup(group, withCode, vars) && group.conditions.size() > bestCount) {
                bestCount = group.conditions.size();
                bestIndex = i;
            }
        }

        String template = rule.branches.get(bestIndex).ruleText;
        resolveVariables(template, vars, rule, new HashSet<>());
        String output = substitute(template, vars);
        VarValue codeVar = vars.get("code");
        String copyText = (withCode && codeVar != null && codeVar.count == 0 && !codeVar.value.isEmpty())
                ? codeVar.value : null;
        return new EvalResult(output, copyText);
    }

    private static boolean evaluateConditionGroup(SmartRuleStore.ConditionGroup group,
                                                  boolean withCode,
                                                  Map<String, VarValue> vars) {
        String tactic = group.tactic;
        if ("All".equalsIgnoreCase(tactic)) {
            for (SmartRuleStore.Condition c : group.conditions) {
                if (!evaluateCondition(c, withCode, vars)) return false;
            }
            return true;
        }
        if ("Any".equalsIgnoreCase(tactic)) {
            for (SmartRuleStore.Condition c : group.conditions) {
                if (evaluateCondition(c, withCode, vars)) return true;
            }
            return false;
        }
        if ("None".equalsIgnoreCase(tactic)) {
            for (SmartRuleStore.Condition c : group.conditions) {
                if (evaluateCondition(c, withCode, vars)) return false;
            }
            return true;
        }
        return false;
    }

    private static boolean evaluateCondition(SmartRuleStore.Condition c,
                                             boolean withCode,
                                             Map<String, VarValue> vars) {
        switch (c.type) {
            case "withcode":
                return withCode;
            case "withoutcode":
                return !withCode;
            case "contains": {
                VarValue v = vars.get(c.textVar);
                return v != null && containsMatch(v.value, c.pattern);
            }
            case "notcontains": {
                VarValue v = vars.get(c.textVar);
                return v == null || !containsMatch(v.value, c.pattern);
            }
            default:
                return true;
        }
    }

    private static void resolveVariables(String text,
                                         Map<String, VarValue> vars,
                                         SmartRuleStore.Rule rule,
                                         Set<String> visiting) {
        if (text == null || text.isEmpty()) return;
        for (String name : findVariables(text)) {
            if (vars.containsKey(name) || !visiting.add(name)) {
                continue;
            }
            SmartRuleStore.CustomVar def = findCustomVar(rule, name);
            if (def == null) {
                visiting.remove(name);
                continue;
            }
            String value = "";
            if ("splicing".equals(def.action)) {
                resolveVariables(def.valueText, vars, rule, visiting);
                value = substitute(def.valueText, vars);
            } else {
                if (!vars.containsKey(def.text)) {
                    resolveVariables("【" + def.text + "】", vars, rule, visiting);
                }
                VarValue source = vars.get(def.text);
                String sourceText = source == null ? "" : source.value;
                if ("match".equals(def.action)) {
                    try {
                        Pattern p = getRegex(def.pattern, 0);
                        Matcher m = p.matcher(sourceText);
                        if (m.find() && def.index >= 0 && def.index <= m.groupCount()) {
                            String matched = m.group(def.index);
                            value = matched == null ? "" : matched;
                        }
                    } catch (Throwable ignored) {
                    }
                } else if ("replace".equals(def.action)) {
                    try {
                        value = getRegex(def.pattern, 0).matcher(sourceText)
                                .replaceAll(Matcher.quoteReplacement(def.replacement));
                    } catch (Throwable ignored) {
                        value = sourceText;
                    }
                }
            }
            vars.put(name, new VarValue(value));
            visiting.remove(name);
        }
    }

    private static String substitute(String template, Map<String, VarValue> vars) {
        if (template == null || template.isEmpty()) return "";
        String out = template;
        for (String name : findVariables(template)) {
            VarValue var = vars.get(name);
            if (var != null) {
                out = out.replace("【" + name + "】", var.value);
                var.count++;
            }
        }
        return out;
    }

    private static List<String> findVariables(String text) {
        if (text == null || text.isEmpty()) return Collections.emptyList();
        List<String> result = new ArrayList<>();
        int start = -1;
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '【') {
                if (depth == 0) start = i;
                depth++;
            } else if (ch == '】' && depth > 0) {
                depth--;
                if (depth == 0 && start >= 0) {
                    result.add(text.substring(start + 1, i));
                    start = -1;
                }
            }
        }
        return result;
    }

    private static SmartRuleStore.CustomVar findCustomVar(SmartRuleStore.Rule rule, String name) {
        for (SmartRuleStore.CustomVar v : rule.customVars) {
            if (name.equals(v.name)) return v;
        }
        return null;
    }

    private static boolean matchesAnyTrigger(String text, List<String> triggers) {
        for (String pattern : triggers) {
            if (containsMatch(text, pattern)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsMatch(String text, String pattern) {
        if (text == null || pattern == null || pattern.isEmpty()) return false;
        try {
            return getRegex(pattern, Pattern.CASE_INSENSITIVE).matcher(text).find();
        } catch (Throwable ignored) {
            return text.toLowerCase(Locale.US).contains(pattern.toLowerCase(Locale.US));
        }
    }

    private static Pattern getRegex(String pattern, int flags) {
        String key = flags + ":" + pattern;
        Pattern cached = REGEX_CACHE.get(key);
        if (cached != null) return cached;
        Pattern compiled = Pattern.compile(pattern, flags);
        REGEX_CACHE.put(key, compiled);
        return compiled;
    }

    private static String[] splitLinkAndCode(String linkEntry) {
        int idx = linkEntry.indexOf(CODE_DELIMITER);
        if (idx < 0) {
            return new String[]{linkEntry, null};
        }
        return new String[]{
                linkEntry.substring(0, idx),
                linkEntry.substring(idx + CODE_DELIMITER.length())
        };
    }

    private static String removeRequestHead(String link) {
        String out = link.replace("http://", "").replace("https://", "");
        int space = out.indexOf(' ');
        return space >= 0 ? out.substring(0, space) : out;
    }

    private static boolean isUniqueByHostless(String candidate, List<String> list) {
        return indexByHostless(candidate, list) < 0;
    }

    private static int indexByHostless(String candidate, List<String> list) {
        String normalized = removeRequestHead(candidate);
        for (int i = 0; i < list.size(); i++) {
            if (removeRequestHead(list.get(i)).equals(normalized)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isEmailToken(String token, SmartRuleStore.Config cfg) {
        if (token.indexOf('@') >= 0 && EMAIL_PATTERN.matcher(token).matches()) {
            return true;
        }
        for (String domain : cfg.emailKeywords) {
            if (token.contains("@" + domain)) {
                return true;
            }
        }
        return false;
    }

    private static String nonEmpty(String value, String fallback) {
        return (value == null || value.isEmpty()) ? fallback : value;
    }

    private static final class VarValue {
        final String value;
        int count;

        VarValue(String value) {
            this.value = value == null ? "" : value;
        }
    }

    private static final class ExtractionEntry {
        final int tokenIndex;
        final String clean;

        ExtractionEntry(int tokenIndex, String clean) {
            this.tokenIndex = tokenIndex;
            this.clean = clean;
        }
    }

    private static final class EvalResult {
        final String output;
        final String copyText;

        EvalResult(String output, String copyText) {
            this.output = output;
            this.copyText = copyText;
        }
    }
}
