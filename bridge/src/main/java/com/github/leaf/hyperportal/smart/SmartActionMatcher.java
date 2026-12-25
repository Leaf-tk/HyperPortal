// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.smart;

import com.github.leaf.hyperportal.ocr.AicrNerEntity;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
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
    public static final String TYPE_SCHEDULE = "schedule";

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
    private static final Pattern ADDRESS_ROAD = Pattern.compile(
            "(?:(?<![电思套网线短通回道公铁管笔门水高])路|街道|大街|大道|胡同|巷|镇|乡|村)");
    private static final Pattern ADDRESS_NUMBER = Pattern.compile(
            "(?:\\d+|[一二三四五六七八九十百]+)\\s*[号弄栋楼单元层室座]");
    private static final Pattern ADDRESS_BUILDING = Pattern.compile(
            "(?:大厦|广场|小区|园区|花园|公寓|中心|写字楼|商业街|购物中心|地铁站|火车站|机场)");
    private static final Pattern NUMBERED_ITEM_PREFIX = Pattern.compile("^\\d+\\s*[.、)）]");
    private static final Pattern SCHEDULE_FULL_DATE = Pattern.compile(
            "(?:(\\d{4})\\s*[年\\-/\\.]\\s*)?(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*[日号]?");
    private static final Pattern SCHEDULE_SLASH_DATE = Pattern.compile(
            "(?:(\\d{4})\\s*[\\-/\\.]\\s*)?(\\d{1,2})\\s*[\\-/]\\s*(\\d{1,2})(?!\\d)");
    private static final Pattern SCHEDULE_REL_DAY = Pattern.compile(
            "(今天|今日|今晚|今早|明天|明日|明晚|明早|后天|大后天|(?:下|本)?(?:周|星期|礼拜)[一二三四五六日天])");
    private static final Pattern SCHEDULE_TIME_COLON = Pattern.compile(
            "(上午|早上|凌晨|中午|下午|晚上|傍晚)?\\s*(\\d{1,2})\\s*[:：]\\s*(\\d{2})(?!\\d)");
    private static final Pattern SCHEDULE_TIME_CN = Pattern.compile(
            "(上午|早上|凌晨|中午|下午|晚上|傍晚)?\\s*(\\d{1,2})\\s*[点时](?:\\s*(\\d{1,2})\\s*分?|\\s*(半))?");
    private static final Pattern NER_LOC_THREE_CHAR_CUE = Pattern.compile(
            "[站馆院场楼厦区路街园店寺山湖港机桥巷村镇校市县广]");
    private static final Pattern NER_PURE_DIGITS = Pattern.compile("^\\d+$");
    private static final Pattern NER_PAST_TIME = Pattern.compile(
            "(昨天|前天|天前|小时前|分钟前|秒前|年前|月前|周前|刚刚)");
    private static final Pattern NER_SCHEDULE_CUE = Pattern.compile(
            "(今天|今日|今晚|今早|明天|明日|明晚|明早|后天|大后天|周|星期|礼拜|月|点|时|:|：)");
    private static final Pattern NER_BARE_MONTH_DAY = Pattern.compile(
            "^\\d{1,2}\\s*[\\-/]\\s*\\d{1,2}$");
    private static final Pattern NER_EXPRESS_CODE = Pattern.compile("^[A-Za-z0-9]{8,24}$");
    private static final Pattern NER_TRAIN_CODE = Pattern.compile("^[GCDZTKYLSC]\\d{1,4}$");
    private static final Pattern NER_FLIGHT_CODE = Pattern.compile(
            "^(?=.*[A-Z])[A-Z0-9]{2}\\d{3,4}[A-Z]?$");
    private static final Pattern CN_HOTLINE_PATTERN = Pattern.compile(
            "^(?:10000|10001|10010|10086|11185|12306|12315|12319|12333|12345|12348|12355|12358|12366|12369|955\\d{2}|953\\d{2})$");
    private static final Pattern STRICT_EXPRESS_PATTERN = Pattern.compile(
            "^(?:SF|JD|YT|ZT|ST|YD|JT|EMS|DPK)[0-9]{10,15}$", Pattern.CASE_INSENSITIVE);
    private static final Pattern STRICT_FLIGHT_PATTERN = Pattern.compile(
            "^(?:CA|MU|CZ|HU|ZH|MF|3U|SC|9C|HO|FM|KN|GS|PN|EU|GJ|JD|TV|8L|G5|NS|UQ|AQ|DR|DZ|FU|GX|JR|KY|QW|Y8)\\d{3,4}$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern STRICT_TRAIN_ISOLATED = Pattern.compile(
            "^[GCDZTK]\\d{1,4}$", Pattern.CASE_INSENSITIVE);
    private static final Pattern STRICT_TRAIN_CONTEXT = Pattern.compile(
            "(?:车次|高铁|动车)\\s*[:：]?\\s*([GCDZTK]\\d{1,4})|([GCDZTK]\\d{1,4})\\s*次",
            Pattern.CASE_INSENSITIVE);
    private static final Set<String> BARE_REGION_NAMES = new HashSet<>(Arrays.asList(
            "北京", "上海", "天津", "重庆", "河北", "山西", "辽宁", "吉林", "黑龙江",
            "江苏", "浙江", "安徽", "福建", "江西", "山东", "河南", "湖北", "湖南",
            "广东", "海南", "四川", "贵州", "云南", "陕西", "甘肃", "青海", "台湾",
            "内蒙古", "广西", "西藏", "宁夏", "新疆", "香港", "澳门", "中国"
    ));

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
        return matchInternal(input, rules, probe, 0, new HashSet<>(), true);
    }

    /**
     * Full-Screen Recognition matcher: ShortX link/app rules + ColorOS Breeno Tier-1
     * high-precision local matchers (email, phone/CN hotlines, strict schedule,
     * strict carrier-prefixed express, real IATA domestic flight, train).
     * Intentionally runs NO regex address fallback (addresses come strictly from AICR INerService).
     */
    public static MatchResult matchScreenRecPrecise(String input,
                                                    SmartRuleStore.Rules rules,
                                                    PackageProbe probe) {
        if (input == null || probe == null) {
            return null;
        }
        String trimmed = input.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (rules != null) {
            MatchResult ruleOrLink = matchLinksAndRulesOnly(trimmed, rules, probe);
            if (ruleOrLink != null) {
                return ruleOrLink;
            }
        }
        Matcher emailMatcher = EMAIL_PATTERN.matcher(trimmed);
        if (emailMatcher.find() && trimmed.length() <= 160) {
            String email = emailMatcher.group();
            return new MatchResult(TYPE_MAIL, "email", "发邮件", probe.resolveDefaultMail(),
                    null, "mailto:" + email, null, "email");
        }
        String compact = trimmed.replaceAll("\\s+", "");
        if (CN_HOTLINE_PATTERN.matcher(compact).matches()) {
            return new MatchResult(TYPE_DIAL, "phone", "拨打 " + truncateLabel(compact, 14),
                    probe.resolveDefaultDialer(), null, "tel:" + compact, null, "phone");
        }
        if (PHONE_PATTERN.matcher(trimmed).matches()) {
            String digits = trimmed.replaceAll("[^0-9+]", "");
            if (digits.length() >= 7 && digits.length() <= 15) {
                return new MatchResult(TYPE_DIAL, "phone", "拨打 " + truncateLabel(trimmed, 14),
                        probe.resolveDefaultDialer(), null, "tel:" + digits, null, "phone");
            }
        }
        if (!NER_PAST_TIME.matcher(trimmed).find()
                && !NER_BARE_MONTH_DAY.matcher(trimmed).matches()) {
            MatchResult sched = matchSchedule(trimmed);
            if (sched != null) {
                return new MatchResult(
                        TYPE_SCHEDULE,
                        "schedule",
                        "日程 · " + truncateLabel(trimmed, 10),
                        null,
                        null,
                        sched.targetUri,
                        null,
                        "schedule"
                );
            }
        }
        if (STRICT_EXPRESS_PATTERN.matcher(compact).matches()) {
            return matchNerExpress(compact, probe);
        }
        if (STRICT_FLIGHT_PATTERN.matcher(compact).matches()) {
            return matchNerFlight(compact, probe);
        }
        if (trimmed.length() <= 16 && STRICT_TRAIN_ISOLATED.matcher(compact).matches()) {
            return matchNerTrain(compact, probe);
        }
        Matcher trainCtx = STRICT_TRAIN_CONTEXT.matcher(trimmed);
        if (trainCtx.find()) {
            String code = trainCtx.group(1) != null ? trainCtx.group(1) : trainCtx.group(2);
            if (code != null) {
                return matchNerTrain(code, probe);
            }
        }
        return null;
    }

    /**
     * Matches only links, ShortX app-jump rules, and no-link rules without invoking any regex
     * semantic fallback (addresses, phones, emails, schedules).
     */
    public static MatchResult matchLinksAndRulesOnly(String input,
                                                     SmartRuleStore.Rules rules,
                                                     PackageProbe probe) {
        if (input == null || input.trim().isEmpty() || rules == null || probe == null) {
            return null;
        }
        return matchInternal(input, rules, probe, 0, new HashSet<>(), false);
    }

    private static MatchResult matchInternal(String input,
                                             SmartRuleStore.Rules rules,
                                             PackageProbe probe,
                                             int depth,
                                             Set<String> seenInputs,
                                             boolean allowSemanticFallback) {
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
        MatchResult noLink = matchNoLinkRules(input, rules, probe, depth, seenInputs, allowSemanticFallback);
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
            if (adaptive.isEmpty() && link.startsWith("http://")) {
                // Android App Links (e.g. GitHub) often register only https:// intent filters.
                String httpsLink = "https://" + link.substring(7);
                List<String> httpsAdaptive = checkUriPackages(httpsLink, rules.config, probe);
                if (!httpsAdaptive.isEmpty()) {
                    adaptive = httpsAdaptive;
                    link = httpsLink;
                }
            }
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

        // Fallback semantic scenarios only on top-level input when enabled.
        if (depth == 0 && allowSemanticFallback) {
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
                                                Set<String> seenInputs,
                                                boolean allowSemanticFallback) {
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
                    MatchResult nested = matchInternal(
                            eval.output, rules, probe, depth + 1, seenInputs, allowSemanticFallback);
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
            return buildMapSearchMatch(trimmed, "address", "搜索地址", probe);
        }

        return matchSchedule(trimmed);
    }

    /**
     * Converts an entity detected by HyperOS {@code INerService} into an actionable
     * {@link MatchResult}, preserving ShortX app-link rules for URLs and filtering
     * noisy province IP tags / past comment timestamps.
     */
    public static MatchResult matchNerEntity(int nerType,
                                             String entityText,
                                             SmartRuleStore.Rules rules,
                                             PackageProbe probe) {
        if (entityText == null || probe == null) {
            return null;
        }
        String clean = sanitizeNerText(entityText);
        if (clean.isEmpty()) {
            return null;
        }
        switch (nerType) {
            case AicrNerEntity.TYPE_LOC:
                return matchNerLocation(clean, probe);
            case AicrNerEntity.TYPE_TEL:
                return matchNerPhone(clean, probe);
            case AicrNerEntity.TYPE_MAIL:
                return matchNerMail(clean, probe);
            case AicrNerEntity.TYPE_URL:
                return matchNerUrl(clean, rules, probe);
            case AicrNerEntity.TYPE_SCHEDULER:
                return matchNerSchedule(clean);
            case AicrNerEntity.TYPE_ENO:
                return matchNerExpress(clean, probe);
            case AicrNerEntity.TYPE_TRAIN:
                return matchNerTrain(clean, probe);
            case AicrNerEntity.TYPE_FLN:
                return matchNerFlight(clean, probe);
            default:
                return null;
        }
    }

    private static MatchResult matchNerLocation(String clean, PackageProbe probe) {
        if (clean.length() < 3 || clean.length() > 120) {
            return null;
        }
        if (BARE_REGION_NAMES.contains(clean) || NER_PURE_DIGITS.matcher(clean).matches()) {
            return null;
        }
        if (clean.length() == 3 && !NER_LOC_THREE_CHAR_CUE.matcher(clean).find()) {
            return null;
        }
        return buildMapSearchMatch(clean, "ner_address", "导航 · " + truncateLabel(clean, 10), probe);
    }

    private static MatchResult buildMapSearchMatch(String query,
                                                   String ruleName,
                                                   String label,
                                                   PackageProbe probe) {
        String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
        for (String[] map : MAP_FALLBACKS) {
            if (probe.isPackageInstalled(map[0])) {
                return new MatchResult(TYPE_URL, ruleName, label, map[0],
                        null, map[1] + encoded, null, "address");
            }
        }
        return new MatchResult(TYPE_URL, ruleName, label, null,
                null, "geo:0,0?q=" + encoded, null, "address");
    }

    private static MatchResult matchNerPhone(String clean, PackageProbe probe) {
        String digits = clean.replaceAll("[^0-9+]", "");
        if (digits.length() < 5 || digits.length() > 15) {
            return null;
        }
        String dialerPkg = probe.resolveDefaultDialer();
        return new MatchResult(TYPE_DIAL, "ner_phone", "拨打 " + truncateLabel(clean, 14),
                dialerPkg, null, "tel:" + digits, null, "phone");
    }

    private static MatchResult matchNerMail(String clean, PackageProbe probe) {
        Matcher m = EMAIL_PATTERN.matcher(clean);
        if (!m.find()) {
            return null;
        }
        String email = m.group();
        String mailPkg = probe.resolveDefaultMail();
        return new MatchResult(TYPE_MAIL, "ner_email", "发邮件", mailPkg,
                null, "mailto:" + email, null, "email");
    }

    private static MatchResult matchNerUrl(String clean,
                                           SmartRuleStore.Rules rules,
                                           PackageProbe probe) {
        if (rules != null) {
            MatchResult ruleMatch = match(clean, rules, probe);
            if (ruleMatch != null) {
                return ruleMatch;
            }
        }
        if (clean.contains(".") && !clean.contains(" ")) {
            String uri = (clean.startsWith("http://") || clean.startsWith("https://"))
                    ? clean : "https://" + clean;
            return new MatchResult(TYPE_URL, "ner_url", "打开链接",
                    probe.resolveDefaultBrowser(), null, uri, null, "url");
        }
        return null;
    }

    private static MatchResult matchNerSchedule(String clean) {
        if (clean.length() < 2 || clean.length() > 160) {
            return null;
        }
        if (NER_PAST_TIME.matcher(clean).find() || NER_BARE_MONTH_DAY.matcher(clean).matches()) {
            return null;
        }
        String label = "日程 · " + truncateLabel(clean, 10);
        MatchResult parsed = matchSchedule(clean);
        if (parsed != null) {
            return new MatchResult(
                    TYPE_SCHEDULE,
                    "ner_schedule",
                    label,
                    null,
                    null,
                    parsed.targetUri,
                    null,
                    "schedule"
            );
        }
        if (!NER_SCHEDULE_CUE.matcher(clean).find()) {
            return null;
        }
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        boolean hasTime = applyScheduleTime(clean, cal);
        if (clean.contains("大后天")) {
            cal.add(Calendar.DAY_OF_MONTH, 3);
            if (!hasTime) {
                cal.set(Calendar.HOUR_OF_DAY, 9);
                cal.set(Calendar.MINUTE, 0);
            }
        } else if (clean.contains("后天")) {
            cal.add(Calendar.DAY_OF_MONTH, 2);
            if (!hasTime) {
                cal.set(Calendar.HOUR_OF_DAY, 9);
                cal.set(Calendar.MINUTE, 0);
            }
        } else if (clean.contains("明晚")) {
            cal.add(Calendar.DAY_OF_MONTH, 1);
            if (!hasTime) {
                cal.set(Calendar.HOUR_OF_DAY, 20);
                cal.set(Calendar.MINUTE, 0);
            }
        } else if (clean.contains("明早") || clean.contains("明天") || clean.contains("明日")) {
            cal.add(Calendar.DAY_OF_MONTH, 1);
            if (!hasTime) {
                cal.set(Calendar.HOUR_OF_DAY, 9);
                cal.set(Calendar.MINUTE, 0);
            }
        } else if (clean.contains("今晚")) {
            if (!hasTime) {
                cal.set(Calendar.HOUR_OF_DAY, 20);
                cal.set(Calendar.MINUTE, 0);
            }
        } else if (!hasTime) {
            cal.add(Calendar.HOUR_OF_DAY, 1);
            cal.set(Calendar.MINUTE, 0);
        }
        String title = clean.length() > 48 ? clean.substring(0, 48) : clean;
        String encodedTitle = URLEncoder.encode(title, StandardCharsets.UTF_8);
        return new MatchResult(
                TYPE_SCHEDULE,
                "ner_schedule",
                label,
                null,
                null,
                "schedule://" + cal.getTimeInMillis() + "?title=" + encodedTitle,
                null,
                "schedule"
        );
    }

    private static boolean applyScheduleTime(String text, Calendar cal) {
        Matcher colonTime = SCHEDULE_TIME_COLON.matcher(text);
        if (colonTime.find()) {
            String meridiem = colonTime.group(1);
            int hour = safeParseInt(colonTime.group(2), -1);
            int minute = safeParseInt(colonTime.group(3), -1);
            if (hour >= 0 && hour <= 23 && minute >= 0 && minute <= 59) {
                cal.set(Calendar.HOUR_OF_DAY, applyMeridiem(hour, meridiem));
                cal.set(Calendar.MINUTE, minute);
                return true;
            }
        }
        Matcher cnTime = SCHEDULE_TIME_CN.matcher(text);
        if (cnTime.find()) {
            String meridiem = cnTime.group(1);
            int hour = safeParseInt(cnTime.group(2), -1);
            int minute = 0;
            if (cnTime.group(3) != null) {
                minute = safeParseInt(cnTime.group(3), 0);
            } else if (cnTime.group(4) != null) {
                minute = 30;
            }
            if (hour >= 0 && hour <= 23 && minute >= 0 && minute <= 59) {
                if ((meridiem == null || meridiem.isEmpty())
                        && (text.contains("今晚") || text.contains("明晚")) && hour < 12) {
                    hour += 12;
                } else {
                    hour = applyMeridiem(hour, meridiem);
                }
                cal.set(Calendar.HOUR_OF_DAY, hour);
                cal.set(Calendar.MINUTE, minute);
                return true;
            }
        }
        return false;
    }

    private static MatchResult matchNerExpress(String clean, PackageProbe probe) {
        String code = clean.replaceAll("\\s+", "");
        if (!NER_EXPRESS_CODE.matcher(code).matches()) {
            return null;
        }
        int digitCount = 0;
        for (int i = 0; i < code.length(); i++) {
            char ch = code.charAt(i);
            if (ch >= '0' && ch <= '9') {
                digitCount++;
            }
        }
        if (digitCount < 6) {
            return null;
        }
        String url = "https://www.baidu.com/s?wd="
                + URLEncoder.encode("快递 " + code, StandardCharsets.UTF_8);
        return new MatchResult(TYPE_URL, "ner_express", "查快递 · " + truncateLabel(code, 12),
                probe.resolveDefaultBrowser(), null, url, null, "express");
    }

    private static MatchResult matchNerTrain(String clean, PackageProbe probe) {
        String code = clean.replaceAll("\\s+", "").toUpperCase(Locale.US);
        if (!NER_TRAIN_CODE.matcher(code).matches()) {
            return null;
        }
        String url = "https://www.baidu.com/s?wd="
                + URLEncoder.encode(code + " 列车时刻表", StandardCharsets.UTF_8);
        return new MatchResult(TYPE_URL, "ner_train", "查车次 · " + code,
                probe.resolveDefaultBrowser(), null, url, null, "train");
    }

    private static MatchResult matchNerFlight(String clean, PackageProbe probe) {
        String code = clean.replaceAll("\\s+", "").toUpperCase(Locale.US);
        if (!NER_FLIGHT_CODE.matcher(code).matches()) {
            return null;
        }
        String url = "https://www.baidu.com/s?wd="
                + URLEncoder.encode(code + " 航班动态", StandardCharsets.UTF_8);
        return new MatchResult(TYPE_URL, "ner_flight", "查航班 · " + code,
                probe.resolveDefaultBrowser(), null, url, null, "flight");
    }

    private static String sanitizeNerText(String raw) {
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        if (trimmed.indexOf('\n') < 0 && trimmed.indexOf('\r') < 0) {
            return trimmed;
        }
        StringBuilder sb = new StringBuilder(trimmed.length());
        String[] parts = trimmed.split("\\r?\\n");
        for (String part : parts) {
            String p = part.trim();
            if (p.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                char prev = sb.charAt(sb.length() - 1);
                char next = p.charAt(0);
                if (isAsciiWordChar(prev) && isAsciiWordChar(next)) {
                    sb.append(' ');
                }
            }
            sb.append(p);
        }
        return sb.toString().trim();
    }

    private static boolean isAsciiWordChar(char ch) {
        return (ch >= '0' && ch <= '9')
                || (ch >= 'a' && ch <= 'z')
                || (ch >= 'A' && ch <= 'Z');
    }

    private static String truncateLabel(String text, int maxChars) {
        if (text.length() <= maxChars) {
            return text;
        }
        return text.substring(0, maxChars) + "…";
    }

    /**
     * Detects Chinese / ISO date-time expressions (including relative words like "今天 01:43",
     * "明天下午3点", "周五 19:00", "12月25日", "2026-12-25 18:00") and builds a calendar schedule match.
     * Bare times without a date anchor (e.g. just "01:43") intentionally return null.
     */
    public static MatchResult matchSchedule(String input) {
        if (input == null) return null;
        String trimmed = input.trim();
        if (trimmed.length() < 2 || trimmed.length() > 160) return null;

        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        boolean hasExplicitDate = false;
        boolean hasDate = false;
        boolean hasTime = false;

        Matcher fullDate = SCHEDULE_FULL_DATE.matcher(trimmed);
        if (fullDate.find()) {
            int month = safeParseInt(fullDate.group(2), -1);
            int day = safeParseInt(fullDate.group(3), -1);
            if (month >= 1 && month <= 12 && day >= 1 && day <= 31) {
                String yearStr = fullDate.group(1);
                if (yearStr != null) {
                    int year = safeParseInt(yearStr, -1);
                    if (year >= 2000 && year <= 2100) {
                        cal.set(Calendar.YEAR, year);
                    }
                }
                cal.set(Calendar.MONTH, month - 1);
                cal.set(Calendar.DAY_OF_MONTH, day);
                hasExplicitDate = true;
                hasDate = true;
            }
        }

        if (!hasDate) {
            Matcher slashDate = SCHEDULE_SLASH_DATE.matcher(trimmed);
            if (slashDate.find()) {
                int month = safeParseInt(slashDate.group(2), -1);
                int day = safeParseInt(slashDate.group(3), -1);
                if (month >= 1 && month <= 12 && day >= 1 && day <= 31) {
                    String yearStr = slashDate.group(1);
                    if (yearStr != null) {
                        int year = safeParseInt(yearStr, -1);
                        if (year >= 2000 && year <= 2100) {
                            cal.set(Calendar.YEAR, year);
                        }
                    }
                    cal.set(Calendar.MONTH, month - 1);
                    cal.set(Calendar.DAY_OF_MONTH, day);
                    hasExplicitDate = true;
                    hasDate = true;
                }
            }
        }

        if (!hasDate) {
            Matcher relMatcher = SCHEDULE_REL_DAY.matcher(trimmed);
            if (relMatcher.find()) {
                String token = relMatcher.group(1);
                if ("明天".equals(token) || "明日".equals(token)
                        || "明晚".equals(token) || "明早".equals(token)) {
                    cal.add(Calendar.DAY_OF_MONTH, 1);
                    hasDate = true;
                } else if ("后天".equals(token)) {
                    cal.add(Calendar.DAY_OF_MONTH, 2);
                    hasDate = true;
                } else if ("大后天".equals(token)) {
                    cal.add(Calendar.DAY_OF_MONTH, 3);
                    hasDate = true;
                } else if ("今天".equals(token) || "今日".equals(token)
                        || "今晚".equals(token) || "今早".equals(token)) {
                    hasDate = true;
                } else {
                    int targetDow = parseChineseWeekday(token);
                    if (targetDow > 0) {
                        int currentDow = cal.get(Calendar.DAY_OF_WEEK);
                        int diff = (targetDow - currentDow + 7) % 7;
                        if (token.startsWith("下")) {
                            diff += 7;
                        }
                        cal.add(Calendar.DAY_OF_MONTH, diff);
                        hasDate = true;
                    }
                }
            }
        }

        if (!hasDate) {
            return null;
        }

        Matcher colonTime = SCHEDULE_TIME_COLON.matcher(trimmed);
        if (colonTime.find()) {
            String meridiem = colonTime.group(1);
            int hour = safeParseInt(colonTime.group(2), -1);
            int minute = safeParseInt(colonTime.group(3), -1);
            if (hour >= 0 && hour <= 23 && minute >= 0 && minute <= 59) {
                hour = applyMeridiem(hour, meridiem);
                cal.set(Calendar.HOUR_OF_DAY, hour);
                cal.set(Calendar.MINUTE, minute);
                hasTime = true;
            }
        } else {
            Matcher cnTime = SCHEDULE_TIME_CN.matcher(trimmed);
            if (cnTime.find()) {
                String meridiem = cnTime.group(1);
                int hour = safeParseInt(cnTime.group(2), -1);
                int minute = 0;
                if (cnTime.group(3) != null) {
                    minute = safeParseInt(cnTime.group(3), 0);
                } else if (cnTime.group(4) != null) {
                    minute = 30;
                }
                if (hour >= 0 && hour <= 23 && minute >= 0 && minute <= 59) {
                    if ((meridiem == null || meridiem.isEmpty())
                            && (trimmed.contains("今晚") || trimmed.contains("明晚")) && hour < 12) {
                        hour += 12;
                    } else {
                        hour = applyMeridiem(hour, meridiem);
                    }
                    cal.set(Calendar.HOUR_OF_DAY, hour);
                    cal.set(Calendar.MINUTE, minute);
                    hasTime = true;
                }
            }
        }

        if (!hasTime) {
            // Avoid false positives on casual sentences like "我今天差点迟到了":
            // a relative day word alone requires either an explicit time or an explicit calendar date.
            if (!hasExplicitDate) {
                return null;
            }
            cal.set(Calendar.HOUR_OF_DAY, 9);
            cal.set(Calendar.MINUTE, 0);
        }

        long beginMillis = cal.getTimeInMillis();
        String title = trimmed.replace('\n', ' ').trim();
        if (title.length() > 48) {
            title = title.substring(0, 48);
        }
        String encodedTitle = URLEncoder.encode(title, StandardCharsets.UTF_8);
        return new MatchResult(
                TYPE_SCHEDULE,
                "schedule",
                "智能日程",
                null,
                null,
                "schedule://" + beginMillis + "?title=" + encodedTitle,
                null,
                "schedule"
        );
    }

    private static int applyMeridiem(int hour, String meridiem) {
        if (meridiem == null || meridiem.isEmpty()) return hour;
        if (("下午".equals(meridiem) || "晚上".equals(meridiem) || "傍晚".equals(meridiem)) && hour < 12) {
            return hour + 12;
        }
        if ("中午".equals(meridiem) && hour >= 1 && hour <= 3) {
            return hour + 12;
        }
        return hour;
    }

    private static int parseChineseWeekday(String token) {
        char last = token.charAt(token.length() - 1);
        switch (last) {
            case '一': return Calendar.MONDAY;
            case '二': return Calendar.TUESDAY;
            case '三': return Calendar.WEDNESDAY;
            case '四': return Calendar.THURSDAY;
            case '五': return Calendar.FRIDAY;
            case '六': return Calendar.SATURDAY;
            case '日':
            case '天': return Calendar.SUNDAY;
            default: return -1;
        }
    }

    private static int safeParseInt(String s, int fallback) {
        if (s == null || s.isEmpty()) return fallback;
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static boolean isAddressLike(String value) {
        if (value.length() < 4 || value.length() > 160) {
            return false;
        }
        if (value.indexOf('?') >= 0 || value.indexOf('？') >= 0
                || value.indexOf('《') >= 0 || value.indexOf('》') >= 0
                || value.indexOf('“') >= 0 || value.indexOf('”') >= 0
                || value.indexOf('；') >= 0 || value.indexOf(';') >= 0
                || value.indexOf('。') >= 0
                || NUMBERED_ITEM_PREFIX.matcher(value).find()) {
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
