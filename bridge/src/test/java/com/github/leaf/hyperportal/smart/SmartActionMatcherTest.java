// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.smart;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

public class SmartActionMatcherTest {

    private static SmartRuleStore.Rules sampleRules() {
        SmartRuleStore.Config config = SmartRuleStore.defaultConfig();

        SmartRuleStore.Rule baidu = new SmartRuleStore.Rule(
                "百度网盘", "url", Collections.singletonList("pan\\.baidu\\.com"),
                "com.baidu.netdisk", null, null, null, null, null, null,
                Collections.singletonList(new SmartRuleStore.CustomVar(
                        "dplink", "match", "link", "\\/1(.*)", "", "", 1)),
                Arrays.asList(
                        new SmartRuleStore.RuleBranch(
                                "bdnetdisk://n/action.SHARE_LINK?m_n_v=8.3.0&surl=【dplink】&pwd=【code】",
                                new SmartRuleStore.ConditionGroup(
                                        Collections.singletonList(new SmartRuleStore.Condition("withcode", "", "")),
                                        "All")),
                        new SmartRuleStore.RuleBranch(
                                "bdnetdisk://n/action.SHARE_LINK?m_n_v=8.3.0&surl=【dplink】",
                                null)));

        SmartRuleStore.Rule pan123 = new SmartRuleStore.Rule(
                "123网盘", "url", Arrays.asList("123pan\\.com", "www\\.123\\d{3}\\.com", "123pan.cn"),
                "com.mfcloudcalculate.networkdisk", null, null, null, null, null, null,
                Arrays.asList(
                        new SmartRuleStore.CustomVar("sharekey", "match", "link", "\\/s\\/([^#&?.]*)[#&?.]?", "", "", 1),
                        new SmartRuleStore.CustomVar("sharepwd", "match", "link", "(?:\\?|&)pwd=([^#&\\?]*)(?:#|&|\\?|$)", "", "", 1)),
                Arrays.asList(
                        new SmartRuleStore.RuleBranch(
                                "pan://umeng.com/share/list?sharePwd=【code】&shareKey=【sharekey】",
                                new SmartRuleStore.ConditionGroup(
                                        Collections.singletonList(new SmartRuleStore.Condition("withcode", "", "")),
                                        "All")),
                        new SmartRuleStore.RuleBranch(
                                "pan://umeng.com/share/list?sharePwd=&shareKey=【sharekey】",
                                null)));

        SmartRuleStore.Rule alipan = new SmartRuleStore.Rule(
                "阿里云盘", "url", Collections.singletonList("alipan\\.com"),
                "com.alicloud.databox", null, null, null, null, null, null,
                Collections.singletonList(new SmartRuleStore.CustomVar(
                        "shareid", "match", "link", "\\/[st]\\/(.*)", "", "", 1)),
                Arrays.asList(
                        new SmartRuleStore.RuleBranch(
                                "smartdrive://share/browse?shareId=【shareid】&sharePwd=【code】",
                                new SmartRuleStore.ConditionGroup(Arrays.asList(
                                        new SmartRuleStore.Condition("withcode", "", ""),
                                        new SmartRuleStore.Condition("contains", "link", "\\/s\\/"),
                                        new SmartRuleStore.Condition("notcontains", "link", "\\/t\\/")), "All")),
                        new SmartRuleStore.RuleBranch(
                                "smartdrive://friendshare/browse?shareId=【shareid】",
                                new SmartRuleStore.ConditionGroup(Arrays.asList(
                                        new SmartRuleStore.Condition("notcontains", "link", "\\/s\\/"),
                                        new SmartRuleStore.Condition("contains", "link", "\\/t\\/")), "All")),
                        new SmartRuleStore.RuleBranch(
                                "smartdrive://share/browse?shareId=【shareid】",
                                null)));

        SmartRuleStore.Rule taobao = new SmartRuleStore.Rule(
                "淘宝", "url", Collections.singletonList("[/.]tb\\.cn"),
                "com.taobao.taobao", null, null, null, null, null,
                new SmartRuleStore.ConditionGroup(
                        Collections.singletonList(new SmartRuleStore.Condition("contains", "input", "淘宝")),
                        "Any"),
                Collections.emptyList(),
                Collections.singletonList(new SmartRuleStore.RuleBranch(
                        "tbopen://m.taobao.com/tbopen/index.html?h5Url=【link】", null)));

        SmartRuleStore.Rule xianyu = new SmartRuleStore.Rule(
                "闲鱼", "url", Collections.singletonList("[/.]tb\\.cn"),
                "com.taobao.idlefish", null, null, null, null, null,
                new SmartRuleStore.ConditionGroup(
                        Collections.singletonList(new SmartRuleStore.Condition("contains", "input", "闲鱼")),
                        "Any"),
                Collections.emptyList(),
                Collections.singletonList(new SmartRuleStore.RuleBranch(
                        "fleamarket://2.taobao.com/onepiece?h5Url=【link】", null)));

        SmartRuleStore.Rule bilibili = new SmartRuleStore.Rule(
                "哔哩哔哩", "pkg", Arrays.asList("bilibili\\.com", "b23\\.tv"),
                null, "tv.danmaku.bili", null, null, null, null, null,
                Collections.emptyList(), Collections.emptyList());

        SmartRuleStore.Rule shortx = new SmartRuleStore.Rule(
                "ShortX", "intent", Collections.singletonList("打开shortx"),
                "tornaco.apps.shortx", null, null, "ShortX", "打开ShortX", null, null,
                Collections.emptyList(),
                Collections.singletonList(new SmartRuleStore.RuleBranch(
                        "intent://#Intent;action=android.intent.action.MAIN;component=tornaco.apps.shortx/.ui.main.MainActivity;end",
                        null)));

        SmartRuleStore.Rule dotEscape = new SmartRuleStore.Rule(
                "点转义", "rein", Collections.singletonList("点"),
                null, null, null, null, null, null, null,
                Collections.singletonList(new SmartRuleStore.CustomVar(
                        "result", "replace", "input", "点", ".", "", 1)),
                Collections.singletonList(new SmartRuleStore.RuleBranch("【result】", null)));

        return new SmartRuleStore.Rules(
                config,
                Arrays.asList(baidu, pan123, alipan, taobao, xianyu, bilibili),
                Arrays.asList(shortx, dotEscape));
    }

    private static FakeProbe fakeProbe() {
        FakeProbe probe = new FakeProbe();
        probe.install("com.baidu.netdisk", "百度网盘");
        probe.install("com.mfcloudcalculate.networkdisk", "123云盘");
        probe.install("com.alicloud.databox", "阿里云盘");
        probe.install("com.taobao.taobao", "淘宝");
        probe.install("com.taobao.idlefish", "闲鱼");
        probe.install("tv.danmaku.bili", "哔哩哔哩");
        probe.install("tornaco.apps.shortx", "ShortX");
        probe.install("com.autonavi.minimap", "高德地图");
        probe.defaultBrowser = "com.android.chrome";
        probe.defaultDialer = "com.android.contacts";
        probe.defaultMail = "com.google.android.gm";
        return probe;
    }

    @Test
    public void recognizesLinkWithExtractionCodeAndMatchesBaidu() {
        String input = "通过网盘分享的文件[测试] 链接: https://pan.baidu.com/s/1AbCdEf 提取码: 9z8y 复制这段内容";
        SmartActionMatcher.MatchResult result = SmartActionMatcher.match(input, sampleRules(), fakeProbe());
        assertNotNull(result);
        assertEquals("百度网盘", result.ruleName);
        assertEquals("打开百度网盘", result.label);
        assertEquals("com.baidu.netdisk", result.packageName);
        assertEquals("bdnetdisk://n/action.SHARE_LINK?m_n_v=8.3.0&surl=AbCdEf&pwd=9z8y", result.targetUri);
        // Code was consumed by the template, so no redundant copy is requested.
        assertNull(result.copyText);
    }

    @Test
    public void unconsumedCodeIsCopiedForPkgRule() {
        String input = "看看这个 https://b23.tv/BV1xx 提取码：1234";
        SmartActionMatcher.MatchResult result = SmartActionMatcher.match(input, sampleRules(), fakeProbe());
        assertNotNull(result);
        assertEquals("哔哩哔哩", result.ruleName);
        assertEquals("tv.danmaku.bili", result.packageName);
        assertEquals("1234", result.copyText);
    }

    @Test
    public void pan123UsesHttpsWhenSchemeMissing() {
        List<String> links = SmartActionMatcher.recognizeLinks(
                "123pan.com/s/foo-bar 提取码：ab12", SmartRuleStore.defaultConfig());
        assertEquals(1, links.size());
        assertEquals("https://123pan.com/s/foo-bar 提取码:ab12", links.get(0));
    }

    @Test
    public void alipanPicksMostSpecificBranch() {
        SmartActionMatcher.MatchResult sWithCode = SmartActionMatcher.match(
                "https://www.alipan.com/s/xyz123 提取码:6666", sampleRules(), fakeProbe());
        assertNotNull(sWithCode);
        assertEquals("smartdrive://share/browse?shareId=xyz123&sharePwd=6666", sWithCode.targetUri);

        SmartActionMatcher.MatchResult tNoCode = SmartActionMatcher.match(
                "https://www.alipan.com/t/friend789", sampleRules(), fakeProbe());
        assertNotNull(tNoCode);
        assertEquals("smartdrive://friendshare/browse?shareId=friend789", tNoCode.targetUri);
    }

    @Test
    public void topConditionPrioritizesXianyuOverTaobao() {
        String input = "【闲鱼】好物分享 https://m.tb.cn/h.abc123 点击链接打开";
        SmartActionMatcher.MatchResult result = SmartActionMatcher.match(input, sampleRules(), fakeProbe());
        assertNotNull(result);
        assertEquals("闲鱼", result.ruleName);
        assertEquals("打开闲鱼", result.label);
        assertEquals("com.taobao.idlefish", result.packageName);
    }

    @Test
    public void reinRuleRewritesDotAndAvoidsFalsePositives() {
        SmartActionMatcher.MatchResult rewritten = SmartActionMatcher.match(
                "pan点baidu点com/s/1testkey 提取码：8888", sampleRules(), fakeProbe());
        assertNotNull(rewritten);
        assertEquals("百度网盘", rewritten.ruleName);
        assertEquals("bdnetdisk://n/action.SHARE_LINK?m_n_v=8.3.0&surl=testkey&pwd=8888", rewritten.targetUri);

        assertNull(SmartActionMatcher.match("我今天差点迟到了", sampleRules(), fakeProbe()));
    }

    @Test
    public void noLinkRuleMatchesShortXIntent() {
        SmartActionMatcher.MatchResult result = SmartActionMatcher.match("帮我打开shortx", sampleRules(), fakeProbe());
        assertNotNull(result);
        assertEquals(SmartActionMatcher.TYPE_INTENT, result.type);
        assertEquals("打开ShortX", result.label);
        assertEquals("tornaco.apps.shortx", result.packageName);
    }

    @Test
    public void adaptiveAppBeatsBrowserAndFakeBrowserIsExcluded() {
        FakeProbe probe = fakeProbe();
        probe.viewHandlers.put("http://example.com", Collections.singletonList("com.fake.browser"));
        probe.viewHandlers.put("https://example.com", Collections.singletonList("com.fake.browser"));
        probe.viewHandlers.put("https://github.com/nyehueh/shortx-Fluid_Cloud",
                Arrays.asList("com.fake.browser", "com.github.android"));
        probe.install("com.github.android", "GitHub");

        SmartActionMatcher.MatchResult result = SmartActionMatcher.match(
                "https://github.com/nyehueh/shortx-Fluid_Cloud", sampleRules(), probe);
        assertNotNull(result);
        assertEquals("app_link", result.scenario);
        assertEquals("com.github.android", result.packageName);
        assertEquals("打开GitHub", result.label);
    }

    @Test
    public void genericUrlFallsBackToDefaultBrowser() {
        SmartActionMatcher.MatchResult result = SmartActionMatcher.match(
                "看这个文档 https://docs.example.org/guide", sampleRules(), fakeProbe());
        assertNotNull(result);
        assertEquals("url", result.scenario);
        assertEquals("打开链接", result.label);
        assertEquals("com.android.chrome", result.packageName);
    }

    @Test
    public void emailPhoneAddressFallbacksWorkAndPlainTextReturnsNull() {
        SmartActionMatcher.MatchResult email = SmartActionMatcher.match(
                "user@company.com", sampleRules(), fakeProbe());
        assertNotNull(email);
        assertEquals("email", email.scenario);
        assertEquals("打开邮件", email.label);
        assertEquals("mailto:user@company.com", email.targetUri);

        SmartActionMatcher.MatchResult phone = SmartActionMatcher.match(
                "+86 138-0013-8000", sampleRules(), fakeProbe());
        assertNotNull(phone);
        assertEquals("phone", phone.scenario);
        assertEquals("拨打电话", phone.label);
        assertEquals("tel:+8613800138000", phone.targetUri);

        SmartActionMatcher.MatchResult address = SmartActionMatcher.match(
                "北京市海淀区中关村大街1号", sampleRules(), fakeProbe());
        assertNotNull(address);
        assertEquals("address", address.scenario);
        assertEquals("搜索地址", address.label);
        assertEquals("com.autonavi.minimap", address.packageName);

        assertNull(SmartActionMatcher.match("你好，世界", sampleRules(), fakeProbe()));
    }

    private static final class FakeProbe implements SmartActionMatcher.PackageProbe {
        final Set<String> installed = new HashSet<>();
        final Map<String, String> labels = new HashMap<>();
        final Map<String, List<String>> viewHandlers = new HashMap<>();
        String defaultBrowser;
        String defaultDialer;
        String defaultMail;

        void install(String pkg, String label) {
            installed.add(pkg);
            labels.put(pkg, label);
        }

        @Override
        public boolean isPackageInstalled(String packageName) {
            return installed.contains(packageName);
        }

        @Override
        public List<String> resolveViewPackages(String uri) {
            List<String> list = viewHandlers.get(uri);
            return list == null ? new ArrayList<>() : new ArrayList<>(list);
        }

        @Override
        public String resolveOpenActivity(String uri, String packageName) {
            return null;
        }

        @Override
        public String resolveDefaultBrowser() {
            return defaultBrowser;
        }

        @Override
        public String resolveDefaultDialer() {
            return defaultDialer;
        }

        @Override
        public String resolveDefaultMail() {
            return defaultMail;
        }

        @Override
        public String getAppLabel(String packageName) {
            return labels.getOrDefault(packageName, packageName);
        }
    }
}
