package dev.dragshare.catcher;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * GENERATED FILE - do not edit by hand.
 *
 * Regenerate with: python tools/gen_live_rules.py
 * Source: ColorOS 17 DirectService.db scene_rule (scene='liveExtraction').
 * Row format:
 *   pkg|activity|behaviorCsv|viewCsv|assistCsv|livePhotoVersion|widthCsv|heightCsv|idRegTilde|idRegClsCsv
 *
 * Pure Java (no Android imports) so it runs in the AES dex and JVM unit tests.
 */
public final class LivePhotoRules {
    private LivePhotoRules() {
    }

    public static final int ROW_COUNT = 34;

    private static final String[] ROWS = {
            "com.kuaishou.nebula|com.yxcorp.gifshow.HomeActivity||com.kwai.kds.image.ReactImageView,com.yxcorp.gifshow.message.widget.RoundCornerGifView,com.kwai.emotionsdk.widget.FrescoImageView,com.yxcorp.gifshow.view.CommentKwaiImageView||1||||",
            "com.kuaishou.nebula|com.yxcorp.gifshow.comment.image.ImageDetailActivity||com.yxcorp.gifshow.image.KwaiImageView,com.kwai.framework.player.ui.TextureViewProxy|com.yxcorp.gifshow.image.KwaiImageView|1||||",
            "com.kuaishou.nebula|com.yxcorp.gifshow.detail.PhotoDetailActivity||com.yxcorp.gifshow.image.KwaiImageView,com.kwai.framework.player.ui.TextureViewProxy,com.yxcorp.gifshow.view.CommentKwaiImageView,com.kwai.kds.image.ReactImageView,com.kwai.emotionsdk.widget.FrescoImageView|com.yxcorp.gifshow.image.KwaiImageView|1||||",
            "com.kuaishou.nebula|com.yxcorp.gifshow.message.imchat.acivity.IMChatActivity||com.kwai.kds.image.ReactImageView,com.yxcorp.gifshow.message.widget.RoundCornerGifView,com.kwai.emotionsdk.widget.FrescoImageView||1||||",
            "com.smile.gifmaker|com.yxcorp.gifshow.HomeActivity||com.kwai.kds.image.ReactImageView,com.yxcorp.gifshow.message.widget.RoundCornerGifView,com.kwai.emotionsdk.widget.FrescoImageView,com.yxcorp.gifshow.view.CommentKwaiImageView||1||||",
            "com.smile.gifmaker|com.yxcorp.gifshow.comment.image.ImageDetailActivity||com.yxcorp.gifshow.image.KwaiImageView,com.kwai.framework.player.ui.TextureViewProxy|com.yxcorp.gifshow.image.KwaiImageView|1||||",
            "com.smile.gifmaker|com.yxcorp.gifshow.detail.PhotoDetailActivity||com.yxcorp.gifshow.image.KwaiImageView,com.kwai.framework.player.ui.TextureViewProxy,com.yxcorp.gifshow.view.CommentKwaiImageView,com.kwai.kds.image.ReactImageView,com.kwai.emotionsdk.widget.FrescoImageView|com.yxcorp.gifshow.image.KwaiImageView|1||||",
            "com.smile.gifmaker|com.yxcorp.gifshow.message.imchat.acivity.IMChatActivity||com.kwai.kds.image.ReactImageView,com.yxcorp.gifshow.message.widget.RoundCornerGifView,com.kwai.emotionsdk.widget.FrescoImageView||1||||",
            "com.ss.android.ugc.aweme|com.bytedance.ies.ugc.aweme.photos.detail.flow.page.FlowPageActivity|android.view.SurfaceView|com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme|com.ss.android.ugc.aweme.comment.ui.GifEmojiDetailActivity||com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme|com.ss.android.ugc.aweme.detail.ui.DetailActivity|android.view.SurfaceView|com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView,com.ss.android.ugc.aweme.im.sdk.widget.photodraweeview.PhotoDraweeView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme|com.ss.android.ugc.aweme.detail.ultra.ui.UltraDetailActivity|android.view.SurfaceView|com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme|com.ss.android.ugc.aweme.im.business.chat.root.ChatRoomActivity||com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.im.business.chat.msgcell.vh.gif.ReverseRemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme|com.ss.android.ugc.aweme.longervideo.landscape.home.activity.LandscapeFeedActivity||com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme|com.ss.android.ugc.aweme.main.MainActivity|android.view.SurfaceView|com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.im.business.chat.msgcell.vh.gif.ReverseRemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme|com.ss.android.ugc.aweme.search.activity.SearchResultActivity|android.view.SurfaceView|com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme|com.ss.android.ugc.aweme.search.activity.SearchResultActivityForPad|android.view.SurfaceView|com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme|com.ss.android.ugc.aweme.share.ui.SystemShareNewActivity||com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.im.business.chat.msgcell.vh.gif.ReverseRemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme.lite|com.bytedance.ies.ugc.aweme.photos.detail.flow.page.FlowPageActivity||com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme.lite|com.ss.android.ugc.aweme.comment.ui.GifEmojiDetailActivity||com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme.lite|com.ss.android.ugc.aweme.detail.ui.DetailActivity||com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView,com.ss.android.ugc.aweme.im.sdk.widget.photodraweeview.PhotoDraweeView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme.lite|com.ss.android.ugc.aweme.detail.ultra.ui.UltraDetailActivity||com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme.lite|com.ss.android.ugc.aweme.im.business.chat.root.ChatRoomActivity||com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.im.business.chat.msgcell.vh.gif.ReverseRemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme.lite|com.ss.android.ugc.aweme.longervideo.landscape.home.activity.LandscapeFeedActivity||com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme.lite|com.ss.android.ugc.aweme.main.MainActivity||com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.im.business.chat.msgcell.vh.gif.ReverseRemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme.lite|com.ss.android.ugc.aweme.search.activity.SearchResultActivity||com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme.lite|com.ss.android.ugc.aweme.search.activity.SearchResultActivityForPad||com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.ss.android.ugc.aweme.lite|com.ss.android.ugc.aweme.share.ui.SystemShareNewActivity||com.ss.android.ugc.playerkit.videoview.KeepSurfaceTextureView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView,com.ss.android.ugc.aweme.im.business.chat.msgcell.vh.gif.ReverseRemoteImageView,com.ss.android.ugc.aweme.emoji.view.ImEmojiImageView|com.ss.android.ugc.aweme.feed.widget.CoverImageView,com.bytedance.lighten.loader.SmartImageView,com.ss.android.ugc.aweme.base.ui.RemoteImageView|2||||",
            "com.xingin.xhs|com.xingin.comment.input.ui.NoteCommentActivity||com.xingin.widgets.XYImageView||1||||",
            "com.xingin.xhs|com.xingin.comment.media.browser.CommentMediaBrowserActivity|android.view.TextureView|com.xingin.comment.media.browser.image.item.large.CommentBrowserLargeImageView,com.xingin.comment.media.browser.feed.item.image.v2.horizontal.item.livephoto.MediaFeedItemHorizontalLivePhotoView|com.xingin.comment.media.browser.image.item.large.CommentBrowserLargeImageView|1||||",
            "com.xingin.xhs|com.xingin.im.ui.activity.ChatActivity||com.xingin.widgets.XYImageView,org.libpag.PAGImageView||1||||",
            "com.xingin.xhs|com.xingin.im.ui.activity.ChatEmojiPreviewActivity||com.xingin.widgets.XYImageView,org.libpag.PAGImageView||1||||",
            "com.xingin.xhs|com.xingin.matrix.notedetail.NoteDetailActivity|android.view.TextureView|com.xingin.matrix.notedetail.imagecontent.imagegallery.util.NoteXYImageView,bp9.k,au9.k,lv9.j,mv9.j,jw9.j,android.widget.ImageView,com.xingin.comment.consumer.list.view.CommentSinglePictureView,com.facebook.drawee.view.SimpleDraweeView|com.xingin.matrix.notedetail.imagecontent.imagegallery.util.NoteXYImageView|1|1080,1440|1440,1080|^(\\d+)/\\d+$~图片,第(\\d+)张.*|androidx.appcompat.widget.AppCompatTextView,com.xingin.matrix.notedetail.imagecontent.imagegallery.ImageGalleryView",
            "com.xingin.xhs|com.xingin.redview.sticker.StickerBrowserActivity||com.xingin.widgets.XYImageView||1||||",
    };

    private static final Map<String, List<Rule>> PACKAGE_CACHE =
            new HashMap<String, List<Rule>>();

    public static final class Rule {
        public final String packageName;
        public final String activityName;
        public final String[] behaviorClassNames;
        public final String[] viewClassNames;
        public final String[] assistCoverViewClassNames;
        public final int livePhotoVersion;
        public final int[] widthList;
        public final int[] heightList;
        public final String[] idRegular;
        public final String[] idRegularClassName;

        private Rule(String packageName, String activityName,
                     String[] behaviorClassNames, String[] viewClassNames,
                     String[] assistCoverViewClassNames, int livePhotoVersion,
                     int[] widthList, int[] heightList,
                     String[] idRegular, String[] idRegularClassName) {
            this.packageName = packageName;
            this.activityName = activityName;
            this.behaviorClassNames = behaviorClassNames;
            this.viewClassNames = viewClassNames;
            this.assistCoverViewClassNames = assistCoverViewClassNames;
            this.livePhotoVersion = livePhotoVersion;
            this.widthList = widthList;
            this.heightList = heightList;
            this.idRegular = idRegular;
            this.idRegularClassName = idRegularClassName;
        }

        public boolean hasIdRegularClass(String clsName) {
            return contains(idRegularClassName, clsName);
        }

        /** Xiaobu checkAnimation size branch: width/height pair match (either orientation). */
        public boolean matchesWidthHeight(int w, int h) {
            if (widthList == null || heightList == null) return false;
            int n = Math.min(widthList.length, heightList.length);
            for (int i = 0; i < n; i++) {
                int lw = widthList[i];
                int lh = heightList[i];
                if ((w == lw && h == lh) || (w == lh && h == lw)) return true;
            }
            return false;
        }

        public boolean matchesActivity(String activity) {
            return "*".equals(activityName) || activityName.equals(activity);
        }

        public boolean hasBehaviorClass(String className) {
            return contains(behaviorClassNames, className);
        }

        public boolean hasViewClass(String className) {
            return contains(viewClassNames, className);
        }

        public boolean hasAssistCoverClass(String className) {
            return contains(assistCoverViewClassNames, className);
        }

        public boolean isLiveClass(String className) {
            return hasBehaviorClass(className) || hasViewClass(className);
        }
    }

    private static boolean contains(String[] values, String target) {
        if (values == null || target == null) return false;
        for (String v : values) {
            if (target.equals(v)) return true;
        }
        return false;
    }

    public static boolean hasRulesForPackage(String pkg) {
        return !rulesForPackage(pkg).isEmpty();
    }

    public static List<Rule> rulesForPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return Collections.emptyList();
        synchronized (PACKAGE_CACHE) {
            List<Rule> cached = PACKAGE_CACHE.get(pkg);
            if (cached != null) return cached;
            List<Rule> list = new ArrayList<Rule>();
            for (String row : ROWS) {
                Rule r = parseRow(row);
                if (pkg.equals(r.packageName)) {
                    list.add(r);
                }
            }
            List<Rule> result = Collections.unmodifiableList(list);
            PACKAGE_CACHE.put(pkg, result);
            return result;
        }
    }

    /**
     * Rules for (pkg, activity). When activity is unknown (null), returns all
     * rules for the package; otherwise only activity-exact and '*' rules.
     */
    public static List<Rule> matchRules(String pkg, String activity) {
        List<Rule> forPkg = rulesForPackage(pkg);
        if (forPkg.isEmpty() || activity == null) return forPkg;
        List<Rule> out = new ArrayList<Rule>();
        for (Rule r : forPkg) {
            if (r.matchesActivity(activity)) out.add(r);
        }
        return out.isEmpty() ? Collections.<Rule>emptyList() : Collections.unmodifiableList(out);
    }

    private static Rule parseRow(String row) {
        String[] parts = row.split("\\|", -1);
        String pkg = parts.length > 0 ? parts[0] : "";
        String activity = parts.length > 1 && !parts[1].isEmpty() ? parts[1] : "*";
        String[] behavior = splitCsv(parts.length > 2 ? parts[2] : "");
        String[] views = splitCsv(parts.length > 3 ? parts[3] : "");
        String[] assist = splitCsv(parts.length > 4 ? parts[4] : "");
        int version = 1;
        if (parts.length > 5) {
            try {
                version = Integer.parseInt(parts[5]);
            } catch (NumberFormatException ignored) {
            }
        }
        if (version <= 0) version = 1;
        int[] widths = parseInts(parts.length > 6 ? parts[6] : "");
        int[] heights = parseInts(parts.length > 7 ? parts[7] : "");
        String[] idReg = splitTilde(parts.length > 8 ? parts[8] : "");
        String[] idRegCls = splitCsv(parts.length > 9 ? parts[9] : "");
        return new Rule(pkg, activity, behavior, views, assist, version, widths, heights, idReg, idRegCls);
    }

    private static String[] splitTilde(String s) {
        if (s == null || s.isEmpty()) return new String[0];
        return s.split("~", -1);
    }

    private static int[] parseInts(String csv) {
        if (csv == null || csv.isEmpty()) return new int[0];
        String[] parts = csv.split(",", -1);
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                out[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException ignored) {
                out[i] = 0;
            }
        }
        return out;
    }

    private static String[] splitCsv(String csv) {
        if (csv == null || csv.isEmpty()) return new String[0];
        return csv.split(",", -1);
    }
}
