package dev.dragshare.catcher;

import java.util.ArrayList;
import java.util.List;

/** Small Android stand-ins; the resolver and filtering methods come directly from Bridge.java. */
public final class TouchTargetTest {
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) {
        ViewGroup root = new ViewGroup();
        ViewGroup chatting = new TestTimeForChatting();
        ViewGroup swipe = new SwipeBackLayout();
        ViewGroup content = new ViewGroup();
        View text = new MMNeat7extView();
        root.add(chatting);
        chatting.add(swipe);
        swipe.add(content);
        content.add(text);
        root.touchChild = chatting;
        chatting.touchChild = swipe;
        swipe.touchChild = content;
        content.touchChild = text;
        expectSame(text, resolveTouchChainFast(root, 100, 100), "WeChat dispatch chain reaches text");
        expectSame(text, findDeepTouchView(root, 100, 100), "geometric fallback reaches text");

        content.add(new ViewGroup()); // ChattingContent keeps empty full-size FrameLayouts on top.
        expectSame(text, findDeepTouchView(root, 100, 100), "empty chat overlay does not hide text");
        expectSame(text, findDeepTouchView(root, 100, 100, true), "non-Compose fallback reaches text");

        ViewGroup imageBubble = new ViewGroup();
        ImageView thumbnail = new ImageView();
        thumbnail.drawable = new Drawable();
        imageBubble.add(thumbnail);
        imageBubble.add(new ImageView()); // Empty pressed/selection layer above the thumbnail.
        expectSame(thumbnail, findDeepTouchView(imageBubble, 100, 100), "empty image layer is skipped");
        ImageView interactiveImage = new ImageView();
        interactiveImage.clickable = true;
        imageBubble.add(interactiveImage);
        expectSame(interactiveImage, findDeepTouchView(imageBubble, 100, 100),
                "interactive empty image still owns its touch");
        ImageView customImage = new CustomImageView();
        expectSame(customImage, findDeepTouchView(customImage, 100, 100),
                "custom ImageView with its own drawing remains a content host");

        ViewGroup qqChat = new ViewGroup();
        ImageView wallpaper = new ImageView();
        wallpaper.drawable = new Drawable();
        wallpaper.width = 400;
        wallpaper.height = 800;
        qqChat.add(wallpaper);
        ImageView unrelatedImage = new ImageView();
        unrelatedImage.drawable = new Drawable();
        unrelatedImage.left = 300;
        unrelatedImage.top = 650;
        unrelatedImage.width = 80;
        unrelatedImage.height = 80;
        qqChat.add(unrelatedImage);
        ViewGroup messageRow = new ViewGroup();
        messageRow.left = 80;
        messageRow.top = 120;
        messageRow.width = 150;
        messageRow.height = 120;
        qqChat.add(messageRow);
        ImageView touchedSticker = new ImageView();
        touchedSticker.drawable = new Drawable();
        touchedSticker.left = 90;
        touchedSticker.top = 130;
        touchedSticker.width = 80;
        touchedSticker.height = 70;
        messageRow.add(touchedSticker);
        expectSame(touchedSticker, findTopImageAtPoint(qqChat, 110, 150, 0),
                "QQ point lookup selects touched sticker, not wallpaper or unrelated image");

        ViewGroup gap = new ViewGroup();
        ImageView leftImage = new ImageView();
        leftImage.drawable = new Drawable();
        leftImage.width = 70;
        leftImage.height = 70;
        gap.add(leftImage);
        ImageView rightImage = new ImageView();
        rightImage.drawable = new Drawable();
        rightImage.left = 250;
        rightImage.width = 70;
        rightImage.height = 70;
        gap.add(rightImage);
        expectSame(null, findTopImageAtPoint(gap, 160, 160, 0),
                "QQ point lookup never falls back to an image outside the touch point");

        ViewGroup message = new ChattingImgMvvmView();
        message.add(imageBubble);
        thumbnail.context = new Context("com.tencent.mm");
        expectTrue(isAcceptableImageView(thumbnail), "WeChat message thumbnail without description accepted");
        ImageView avatar = new ImageView();
        avatar.context = thumbnail.context;
        avatar.drawable = new Drawable();
        ViewGroup avatarMask = new ViewGroup();
        avatarMask.add(avatar);
        expectTrue(!isAcceptableImageView(avatar), "anonymous avatar remains excluded");
        ViewGroup video = new ChattingVideoMvvmView();
        video.add(avatar);
        expectTrue(!isAcceptableImageView(avatar), "video thumbnail is not mistaken for an image message");

        ViewGroup overlayRoot = new ViewGroup();
        overlayRoot.add(text);
        ViewGroup multitask = new MultiTaskContainerView();
        multitask.add(new TextView());
        overlayRoot.add(multitask);
        expectSame(text, findDeepTouchView(overlayRoot, 100, 100), "MultiTask subtree stays excluded");
        ViewGroup shell = new ViewGroup();
        shell.add(new MultiTaskContainerView());
        overlayRoot.add(shell);
        expectSame(text, findDeepTouchView(overlayRoot, 100, 100), "MultiTask-only shell stays excluded");

        ViewGroup interactive = new ViewGroup();
        interactive.clickable = true;
        expectSame(interactive, findDeepTouchView(interactive, 100, 100), "interactive container retained");
        ViewGroup customDrawing = new ViewGroup();
        customDrawing.draws = true;
        expectSame(customDrawing, findDeepTouchView(customDrawing, 100, 100), "custom drawing retained");
        ViewGroup foreground = new ViewGroup();
        foreground.foreground = new Drawable();
        expectSame(foreground, findDeepTouchView(foreground, 100, 100), "foreground content retained");

        ViewGroup hybrid = new AndroidComposeView();
        ViewGroup handler = new AndroidViewsHandler();
        View hybridText = new TextView();
        hybrid.add(handler);
        handler.add(hybridText);
        expectSame(hybridText, findDeepTouchView(hybrid, 100, 100), "Compose native child retained");
        expectSame(hybridText, findDeepTouchView(hybrid, 100, 100, true),
                "Compose pass-through still descends into native children");
        ViewGroup emptyCompose = new AndroidComposeView();
        expectSame(emptyCompose, findDeepTouchView(emptyCompose, 100, 100), "pure Compose host retained");
        ViewGroup web = new WebView();
        expectSame(web, findDeepTouchView(web, 100, 100), "WebView host retained");

        if (!failures.isEmpty()) throw new AssertionError(String.join("\n", failures));
        System.out.println("TouchTargetTest PASSED");
    }

    private static void expectSame(View expected, View actual, String label) {
        if (expected != actual) failures.add(label + ": expected " + expected + ", got " + actual);
    }

    private static void expectTrue(boolean value, String label) {
        if (!value) failures.add(label);
    }

    private static boolean isComposeView(View view) { return view instanceof AndroidComposeView; }
    private static boolean isAndroidViewsHandler(View view) { return view instanceof AndroidViewsHandler; }
    private static boolean isWebViewLike(View view) { return view instanceof WebView; }
    private static View nextTouchTargetChild(ViewGroup group) { return group.touchChild; }
    private static int[] screenLoc(View view) { return new int[] {view.left, view.top}; }
    private static boolean isLargeImageOnScreen(View view) { return false; }

    private interface ViewParent { ViewParent getParent(); }
    private static class View implements ViewParent {
        static final int VISIBLE = 0;
        static final int NO_ID = -1;
        boolean clickable, longClickable, draws;
        int left, top, width = 400, height = 800;
        Drawable background, foreground;
        ViewParent parent;
        Context context = new Context("test.app");
        public ViewParent getParent() { return parent; }
        Context getContext() { return context; }
        int getId() { return NO_ID; }
        Resources getResources() { return new Resources(); }
        int getVisibility() { return VISIBLE; }
        boolean isShown() { return true; }
        int getWidth() { return width; }
        int getHeight() { return height; }
        float getAlpha() { return 1f; }
        boolean getGlobalVisibleRect(Rect rect) { return true; }
        Drawable getBackground() { return background; }
        Drawable getForeground() { return foreground; }
        CharSequence getContentDescription() { return null; }
        boolean isClickable() { return clickable; }
        boolean isLongClickable() { return longClickable; }
        boolean willNotDraw() { return !draws; }
    }
    private static class ViewGroup extends View {
        final List<View> children = new ArrayList<>();
        View touchChild;
        void add(View child) { children.add(child); child.parent = this; }
        int getChildCount() { return children.size(); }
        View getChildAt(int index) { return children.get(index); }
    }
    private static class TextView extends View {}
    private static class MMNeat7extView extends TextView {}
    private static class ImageView extends View {
        Drawable drawable;
        Drawable getDrawable() { return drawable; }
    }
    private static class SwipeBackLayout extends ViewGroup {}
    private static class ChattingImgMvvmView extends ViewGroup {}
    private static class ChattingVideoMvvmView extends ViewGroup {}
    private static class CustomImageView extends ImageView {}
    private static class TextureView extends View {}
    private static class TestTimeForChatting extends ViewGroup {}
    private static class MultiTaskContainerView extends ViewGroup {}
    private static class AndroidComposeView extends ViewGroup {}
    private static class AndroidViewsHandler extends ViewGroup {}
    private static class WebView extends ViewGroup {}
    private static class Drawable { int getOpacity() { return 1; } }
    private static class PixelFormat { static final int TRANSPARENT = -3; }
    private static class Rect { boolean isEmpty() { return false; } }
    private static class Context {
        final String packageName;
        Context(String packageName) { this.packageName = packageName; }
        String getPackageName() { return packageName; }
    }
    private static class Resources { String getResourceEntryName(int id) { return null; } }
    private static class TextUtils {
        static boolean isEmpty(CharSequence value) { return value == null || value.length() == 0; }
    }

    // BRIDGE_HIT_TESTING_METHODS
}
