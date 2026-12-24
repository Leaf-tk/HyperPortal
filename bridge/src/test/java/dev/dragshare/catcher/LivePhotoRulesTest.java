// SPDX-License-Identifier: GPL-3.0-or-later
package dev.dragshare.catcher;

import org.junit.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** JVM unit tests for generated {@link LivePhotoRules} (5 ColorOS liveExtraction apps). */
public class LivePhotoRulesTest {

    private static final Set<String> FIVE_PACKAGES = new HashSet<>();

    static {
        FIVE_PACKAGES.add("com.xingin.xhs");
        FIVE_PACKAGES.add("com.ss.android.ugc.aweme");
        FIVE_PACKAGES.add("com.ss.android.ugc.aweme.lite");
        FIVE_PACKAGES.add("com.smile.gifmaker");
        FIVE_PACKAGES.add("com.kuaishou.nebula");
    }

    @Test
    public void allThirtyFourRowsBelongToTheFiveExpectedApps() {
        assertEquals(34, LivePhotoRules.ROW_COUNT);
        int sum = 0;
        for (String pkg : FIVE_PACKAGES) {
            assertTrue("expected rules for " + pkg, LivePhotoRules.hasRulesForPackage(pkg));
            List<LivePhotoRules.Rule> rules = LivePhotoRules.rulesForPackage(pkg);
            assertFalse(rules.isEmpty());
            for (LivePhotoRules.Rule r : rules) {
                assertEquals(pkg, r.packageName);
                assertNotNull(r.activityName);
                assertNotNull(r.behaviorClassNames);
                assertNotNull(r.viewClassNames);
                assertNotNull(r.assistCoverViewClassNames);
                assertTrue(r.livePhotoVersion >= 1);
            }
            sum += rules.size();
        }
        assertEquals(34, sum);
    }

    @Test
    public void xhsNoteDetailMatchesViewBehaviorAssistAndMergedV2Classes() {
        List<LivePhotoRules.Rule> rules = LivePhotoRules.matchRules(
                "com.xingin.xhs", "com.xingin.matrix.notedetail.NoteDetailActivity");
        assertFalse(rules.isEmpty());
        LivePhotoRules.Rule r = rules.get(0);
        assertEquals("com.xingin.xhs", r.packageName);
        assertTrue(r.hasViewClass(
                "com.xingin.matrix.notedetail.imagecontent.imagegallery.util.NoteXYImageView"));
        // viewClassNameV2 must be merged into viewClassNames
        assertTrue(r.hasViewClass("com.xingin.comment.consumer.list.view.CommentSinglePictureView"));
        assertTrue(r.hasViewClass("com.facebook.drawee.view.SimpleDraweeView"));
        assertTrue(r.hasBehaviorClass("android.view.TextureView"));
        assertTrue(r.hasAssistCoverClass(
                "com.xingin.matrix.notedetail.imagecontent.imagegallery.util.NoteXYImageView"));
        assertEquals(1, r.livePhotoVersion);
        assertTrue(r.isLiveClass("com.xingin.matrix.notedetail.imagecontent.imagegallery.util.NoteXYImageView"));
        // widthList=[1080,1440] heightList=[1440,1080] parsed and matched in either orientation
        assertTrue(r.matchesWidthHeight(1080, 1440));
        assertTrue(r.matchesWidthHeight(1440, 1080));
        assertFalse(r.matchesWidthHeight(406, 540));
        assertFalse(r.matchesWidthHeight(1220, 1626));
        assertTrue(r.hasIdRegularClass("androidx.appcompat.widget.AppCompatTextView"));
        assertTrue(r.hasIdRegularClass(
                "com.xingin.matrix.notedetail.imagecontent.imagegallery.ImageGalleryView"));
        assertEquals(2, r.idRegular.length);
        assertTrue(java.util.Arrays.asList(r.idRegular).contains("^(\\d+)/\\d+$"));
        assertTrue(java.util.Arrays.asList(r.idRegular).contains("图片,第(\\d+)张.*"));
    }

    @Test
    public void douyinViewClassIncludesThumbnailImageViewsForLiveCandidateMatching() {
        List<LivePhotoRules.Rule> rules = LivePhotoRules.matchRules(
                "com.ss.android.ugc.aweme", "com.bytedance.ies.ugc.aweme.photos.detail.flow.page.FlowPageActivity");
        assertFalse(rules.isEmpty());
        LivePhotoRules.Rule r = rules.get(0);
        assertTrue(r.hasViewClass("com.ss.android.ugc.aweme.base.ui.RemoteImageView"));
        assertTrue(r.hasViewClass("com.ss.android.ugc.aweme.feed.widget.CoverImageView"));
        assertTrue(r.hasAssistCoverClass("com.ss.android.ugc.aweme.base.ui.RemoteImageView"));
        // Note: rules carry livePhotoVersion=2 for Douyin non-.mp4 video CDN URLs
        assertEquals(2, r.livePhotoVersion);
    }

    @Test
    public void xhsLivePhotoViewClassMatchesCommentBrowserRule() {
        List<LivePhotoRules.Rule> rules = LivePhotoRules.matchRules(
                "com.xingin.xhs", "com.xingin.comment.media.browser.CommentMediaBrowserActivity");
        assertFalse(rules.isEmpty());
        LivePhotoRules.Rule r = rules.get(0);
        assertTrue(r.hasBehaviorClass("android.view.TextureView"));
        assertTrue(r.hasViewClass(
                "com.xingin.comment.media.browser.feed.item.image.v2.horizontal.item.livephoto.MediaFeedItemHorizontalLivePhotoView"));
        assertTrue(r.hasAssistCoverClass(
                "com.xingin.comment.media.browser.image.item.large.CommentBrowserLargeImageView"));
    }

    @Test
    public void douyinAndLiteMatchKeepSurfaceTextureViewAndCoverWithLivePhotoVersion2() {
        for (String pkg : new String[]{"com.ss.android.ugc.aweme", "com.ss.android.ugc.aweme.lite"}) {
            List<LivePhotoRules.Rule> rules = LivePhotoRules.matchRules(
                    pkg, "com.ss.android.ugc.aweme.main.MainActivity");
            assertFalse("rules missing for " + pkg, rules.isEmpty());
            LivePhotoRules.Rule r = rules.get(0);
            assertTrue(r.hasViewClass("com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView"));
            assertTrue(r.hasViewClass("com.ss.android.ugc.aweme.feed.widget.CoverImageView"));
            assertTrue(r.hasAssistCoverClass("com.ss.android.ugc.aweme.feed.widget.CoverImageView"));
            assertEquals(2, r.livePhotoVersion);
            if ("com.ss.android.ugc.aweme".equals(pkg)) {
                assertTrue(r.hasBehaviorClass("android.view.SurfaceView"));
            }

            List<LivePhotoRules.Rule> flow = LivePhotoRules.matchRules(
                    pkg, "com.bytedance.ies.ugc.aweme.photos.detail.flow.page.FlowPageActivity");
            assertFalse(flow.isEmpty());
            assertTrue(flow.get(0).hasViewClass("com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView"));
        }
    }

    @Test
    public void kuaishouAndNebulaMatchTextureViewProxyAndKwaiCover() {
        for (String pkg : new String[]{"com.smile.gifmaker", "com.kuaishou.nebula"}) {
            List<LivePhotoRules.Rule> detail = LivePhotoRules.matchRules(
                    pkg, "com.yxcorp.gifshow.detail.PhotoDetailActivity");
            assertFalse(detail.isEmpty());
            LivePhotoRules.Rule r = detail.get(0);
            assertTrue(r.hasViewClass("com.kwai.framework.player.ui.TextureViewProxy"));
            assertTrue(r.hasViewClass("com.yxcorp.gifshow.image.KwaiImageView"));
            assertTrue(r.hasAssistCoverClass("com.yxcorp.gifshow.image.KwaiImageView"));

            List<LivePhotoRules.Rule> chat = LivePhotoRules.matchRules(
                    pkg, "com.yxcorp.gifshow.message.imchat.acivity.IMChatActivity");
            assertFalse(chat.isEmpty());
            assertTrue(chat.get(0).hasViewClass("com.yxcorp.gifshow.message.widget.RoundCornerGifView"));
            assertFalse(chat.get(0).hasAssistCoverClass("com.yxcorp.gifshow.image.KwaiImageView"));
        }
    }

    @Test
    public void activityScopingAndUnknownPackageFallbackBehavePredictably() {
        // Wrong activity on a supported package yields no rules (rules are page-scoped).
        assertTrue(LivePhotoRules.matchRules(
                "com.ss.android.ugc.aweme", "com.example.SomeOtherActivity").isEmpty());
        // Null activity (unknown) falls back to package-wide rules.
        assertEquals(LivePhotoRules.rulesForPackage("com.xingin.xhs"),
                LivePhotoRules.matchRules("com.xingin.xhs", null));

        assertFalse(LivePhotoRules.hasRulesForPackage("com.tencent.mm"));
        assertTrue(LivePhotoRules.rulesForPackage("com.tencent.mm").isEmpty());
        assertTrue(LivePhotoRules.rulesForPackage(null).isEmpty());
        assertFalse(LivePhotoRules.hasRulesForPackage(null));

        List<LivePhotoRules.Rule> cached1 = LivePhotoRules.rulesForPackage("com.xingin.xhs");
        List<LivePhotoRules.Rule> cached2 = LivePhotoRules.rulesForPackage("com.xingin.xhs");
        assertSame(cached1, cached2);
        assertThrows(UnsupportedOperationException.class, () -> cached1.clear());
    }
}
