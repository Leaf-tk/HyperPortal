// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.transferdock;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import com.github.leaf.hyperportal.util.BoundedBitmapDecoder;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.DisplayMetrics;
import com.github.leaf.hyperportal.util.PortalLog;
import android.util.TypedValue;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * ColorOS 17 TransferDock panel (right side drawer).
 *
 * Reference: com.oplus.smartsidebar 17.9.12 / TransferDockPanel.kt and
 * res/layout/layout_transfer_panel (y-.xml):
 * - panel width 146dp, panel height 578dp
 * - title bar 40dp with 8dp top margin; 14sp title
 * - card 122dp x 84dp, 17dp radius, 8dp bottom margin
 * - clear footer 72dp, 114dp x 40dp pill
 *
 * The view itself is hosted in a bounded WindowManager window by
 * {@link TransferDockController}.  That lets the compositor blur only the
 * rectangle behind the panel instead of blurring the whole screen.
 */
public class TransferDockPanel extends FrameLayout {

    private static final String TAG = "TransferDockPanel";
    private final android.os.Handler mIoResults = new android.os.Handler(android.os.Looper.getMainLooper());
    private volatile int mLoadGeneration;

    public interface OnPanelDismissListener {
        void onPanelDismiss();
    }

    public interface OnThemeChangedListener {
        void onThemeChanged(boolean night);
    }

    public interface CollapseTargetProvider {
        @Nullable
        MorphEndpoint getCollapseTarget();
    }

    /**
     * Window-local bounds, corner radius, and fill color for container morphing.
     */
    public static final class MorphEndpoint {
        public final float left;
        public final float top;
        public final float right;
        public final float bottom;
        public final float radius;
        public final int fillColor;
        public final boolean useCustomColor;

        public MorphEndpoint(float left, float top, float right, float bottom,
                             float radius, int fillColor, boolean useCustomColor) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
            this.radius = radius;
            this.fillColor = fillColor;
            this.useCustomColor = useCustomColor;
        }
    }

    /**
     * HyperOS Folme SpringOperator closed-form evaluation:
     * wn = 2*pi / response, underdamped when damping < 1.0, critically damped when >= 1.0.
     *
     * Matches MIUI SecurityCenter SidebarAnimUtils (o(true)):
     * - Open bounds:  damping = 0.91f, response = 0.445s (~0.1% ultra-soft cushion, ~520ms settle)
     * - Open content: damping = 1.00f, response = 0.424s (critically damped, zero bounce)
     * - Open surface: 200ms decelerate quad
     * - Open alpha:   300ms linear (box_alpha)
     * - Close bounds: damping = 0.92f, response = 0.325s (silky cushioned collapse, ~360ms settle)
     */
    private static float evalFolmeSpring(float damping, float responseSec, float elapsedSec) {
        if (elapsedSec <= 0f) return 0f;
        double wn = (2.0 * Math.PI) / responseSec;
        if (damping < 1.0f) {
            double wd = wn * Math.sqrt(1.0 - damping * damping);
            double exp = Math.exp(-damping * wn * elapsedSec);
            double osc = Math.cos(wd * elapsedSec) + (damping * wn / wd) * Math.sin(wd * elapsedSec);
            return (float) (1.0 - exp * osc);
        } else {
            double exp = Math.exp(-wn * elapsedSec);
            return (float) (1.0 - exp * (1.0 + wn * elapsedSec));
        }
    }

    private static float evalNormalizedSpring(float damping, float responseSec, float elapsedMs, float totalMs) {
        if (elapsedMs <= 0f) return 0f;
        if (elapsedMs >= totalMs) return 1f;
        float endVal = evalFolmeSpring(damping, responseSec, totalMs / 1000f);
        float raw = evalFolmeSpring(damping, responseSec, elapsedMs / 1000f);
        return raw + (1f - endVal) * (elapsedMs / totalMs);
    }

    private static float decelerateQuad(float t) {
        float c = clamp01(t);
        return 1f - (1f - c) * (1f - c);
    }

    private static final PathInterpolator sEaseInterpolator =
            new PathInterpolator(0.3f, 0.0f, 0.1f, 1.0f);
    private static final PathInterpolator sCollapseInterpolator =
            new PathInterpolator(0.22f, 0.0f, 0.0f, 1.0f);
    private static final android.view.animation.LinearInterpolator sLinearInterpolator =
            new android.view.animation.LinearInterpolator();

    private static final int PANEL_WIDTH_DP = 146;
    private static final int PANEL_HEIGHT_DP = 578;
    private static final int HEADER_HEIGHT_DP = 40;
    private static final int FOOTER_HEIGHT_DP = 72;
    private static final int CARD_WIDTH_DP = 122;
    private static final int CARD_HEIGHT_DP = 84;
    private static final int CARD_RADIUS_DP = 17;
    private static final int PANEL_RADIUS_DP = 20;
    private static final long OPEN_MORPH_DURATION_MS = 520;
    private static final long CLOSE_MORPH_DURATION_MS = 360;
    private static final float OPEN_BOUNDS_DAMPING = 0.91f;
    private static final float OPEN_BOUNDS_RESPONSE = 0.445f;
    private static final float OPEN_CONTENT_DAMPING = 1.00f;
    private static final float OPEN_CONTENT_RESPONSE = 0.424f;
    private static final float CLOSE_BOUNDS_DAMPING = 0.92f;
    private static final float CLOSE_BOUNDS_RESPONSE = 0.325f;
    private static final float CLOSE_CONTENT_DAMPING = 1.00f;
    private static final float CLOSE_CONTENT_RESPONSE = 0.400f;

    // The panel window slides ~110dp while yielding, so any threshold tied to
    // its frame is a moving reference.  Make-way decisions instead use the
    // finger's ABSOLUTE distance from the screen's right edge, with a wide
    // hysteresis band that keeps an expanded dock stable near the edge.
    private static final int DRAG_BACK_ENTER_DP = 56;
    private static final int DRAG_BACK_EXIT_DP = 130;
    private static final long DRAG_START_GUARD_MS = 260;

    private final float mDensity;
    private final int mPanelHeightPx;

    private FrameLayout mDrawerLayout;
    private LinearLayout mContentRoot;
    private RelativeLayout mHeaderBar;
    private TextView mTitleView;
    private ImageView mBackBtn;
    private FrameLayout mContentContainer;
    private LinearLayout mEmptyView;
    private ImageView mEmptyIcon;
    private TextView mEmptyTitle;
    private TextView mEmptyHint;
    private ScrollView mScrollView;
    private LinearLayout mCardContainer;
    private FrameLayout mFooter;
    private TextView mClearBtn;

    private ValueAnimator mAnim;
    private OnPanelDismissListener mDismissListener;
    private OnThemeChangedListener mThemeListener;
    private CollapseTargetProvider mCollapseTargetProvider;
    private TransferDockController mController;
    private TransferDockDialogHost mDialogHost;
    private boolean mDragActive;
    private boolean mDragPanelAside;
    private long mDragStartedAt;
    private float mDragScreenX = -1f;
    private TransferDockTheme mTheme;
    private boolean mBlurAvailable;
    private boolean mIsDismissing = false;
    private boolean mIsMorphing = false;
    private boolean mOutsideTouchDown = false;
    private boolean mLastNotifiedNight;
    private GradientDrawable mPanelTintDrawable;
    private Drawable mLocalBlurDrawable;
    private Method mBlurSetRadius;
    private Method mBlurSetCorner;
    private Method mBlurSetColor;

    // Rest rect inside the padded TransferDockPanel window.
    private float mRestLeft;
    private float mRestTop;
    private float mRestRight;
    private float mRestBottom;
    private float mCurrentLeft;
    private float mCurrentTop;
    private float mCurrentRight;
    private float mCurrentBottom;
    private float mCurrentRadius;
    private int mCurrentFillColor;
    private int mLastBlurRadiusPx = -1;
    private final RectF mHitRect = new RectF();

    public TransferDockPanel(@NonNull Context context) {
        this(context, null);
    }

    public TransferDockPanel(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        mDensity = context.getResources().getDisplayMetrics().density;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        mPanelHeightPx = Math.min(dp(PANEL_HEIGHT_DP), Math.max(dp(360), dm.heightPixels - dp(96)));
        mTheme = TransferDockTheme.resolve(context, false);
        mLastNotifiedNight = mTheme.night;
        init();
    }

    public void setController(TransferDockController controller) {
        this.mController = controller;
    }

    public void setOnDismissListener(OnPanelDismissListener listener) {
        this.mDismissListener = listener;
    }

    public void setOnThemeChangedListener(OnThemeChangedListener listener) {
        this.mThemeListener = listener;
    }

    public void setCollapseTargetProvider(CollapseTargetProvider provider) {
        this.mCollapseTargetProvider = provider;
    }

    public boolean isDismissing() {
        return mIsDismissing;
    }

    public void setRestBounds(float restLeft, float restTop) {
        mRestLeft = restLeft;
        mRestTop = restTop;
        mRestRight = restLeft + getPanelWidthPx();
        mRestBottom = restTop + mPanelHeightPx;
        if (!mIsMorphing && mAnim == null) {
            snapDrawerToRest();
        }
    }

    public int getPanelHeightPx() {
        return mPanelHeightPx;
    }

    public int getPanelWidthPx() {
        return dp(PANEL_WIDTH_DP);
    }

    private int dp(float value) {
        return (int) (value * mDensity + 0.5f);
    }

    private void init() {
        setClipChildren(false);
        setBackgroundColor(Color.TRANSPARENT);

        int panelW = getPanelWidthPx();
        mRestLeft = 0f;
        mRestTop = 0f;
        mRestRight = panelW;
        mRestBottom = mPanelHeightPx;
        mCurrentLeft = mRestLeft;
        mCurrentTop = mRestTop;
        mCurrentRight = mRestRight;
        mCurrentBottom = mRestBottom;
        mCurrentRadius = dp(PANEL_RADIUS_DP);
        mCurrentFillColor = mTheme.panelFill;

        // 1. Morphing surface container.  Its outline and local blur track the
        // animated bounds directly, while mContentRoot stays at full panel size
        // so text and cards never re-measure or wrap during the transition.
        mDrawerLayout = new FrameLayout(getContext());
        mDrawerLayout.setClipChildren(true);
        mDrawerLayout.setClipToOutline(true);
        mDrawerLayout.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                int w = view.getWidth();
                int h = view.getHeight();
                if (w > 0 && h > 0) {
                    outline.setRoundRect(0, 0, w, h, mCurrentRadius);
                }
            }
        });
        mPanelTintDrawable = new GradientDrawable();
        mPanelTintDrawable.setColor(mTheme.panelFill);
        mPanelTintDrawable.setCornerRadius(mCurrentRadius);
        mDrawerLayout.setBackground(mPanelTintDrawable);
        FrameLayout.LayoutParams drawerLp = new FrameLayout.LayoutParams(panelW, mPanelHeightPx);
        drawerLp.gravity = Gravity.TOP | Gravity.START;
        addView(mDrawerLayout, drawerLp);

        mContentRoot = new LinearLayout(getContext());
        mContentRoot.setOrientation(LinearLayout.VERTICAL);
        FrameLayout.LayoutParams contentRootLp = new FrameLayout.LayoutParams(panelW, mPanelHeightPx);
        contentRootLp.gravity = Gravity.CENTER;
        mDrawerLayout.addView(mContentRoot, contentRootLp);

        // 2. Header: back / centered title / overflow, matching layout_transfer_panel.
        mHeaderBar = new RelativeLayout(getContext());
        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(HEADER_HEIGHT_DP));
        headerLp.topMargin = dp(8);
        mContentRoot.addView(mHeaderBar, headerLp);

        mBackBtn = new ImageView(getContext());
        mBackBtn.setScaleType(ImageView.ScaleType.FIT_CENTER);
        mBackBtn.setPadding(dp(8), dp(8), dp(8), dp(8));
        mBackBtn.setContentDescription("关闭");
        mBackBtn.setOnClickListener(v -> requestDismiss());
        RelativeLayout.LayoutParams backLp = new RelativeLayout.LayoutParams(dp(40), dp(40));
        backLp.addRule(RelativeLayout.ALIGN_PARENT_START);
        backLp.addRule(RelativeLayout.CENTER_VERTICAL);
        backLp.leftMargin = dp(4);
        mHeaderBar.addView(mBackBtn, backLp);

        mTitleView = new TextView(getContext());
        mTitleView.setText("中转站");
        mTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        mTitleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        mTitleView.setGravity(Gravity.CENTER);
        mTitleView.setSingleLine(true);
        mTitleView.setIncludeFontPadding(false);
        RelativeLayout.LayoutParams titleLp = new RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.MATCH_PARENT);
        titleLp.addRule(RelativeLayout.CENTER_IN_PARENT);
        mHeaderBar.addView(mTitleView, titleLp);

        // 3. Scrollable list.
        mContentContainer = new FrameLayout(getContext());
        LinearLayout.LayoutParams contentLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.0f);
        mContentRoot.addView(mContentContainer, contentLp);

        mEmptyView = new LinearLayout(getContext());
        mEmptyView.setOrientation(LinearLayout.VERTICAL);
        mEmptyView.setGravity(Gravity.CENTER);
        mEmptyView.setPadding(dp(12), dp(20), dp(12), dp(20));

        mEmptyIcon = new ImageView(getContext());
        mEmptyIcon.setImageDrawable(TransferDockRes.getFileDockIcon(getContext()));
        mEmptyView.addView(mEmptyIcon, new LinearLayout.LayoutParams(dp(36), dp(36)));

        mEmptyTitle = new TextView(getContext());
        mEmptyTitle.setText("暂无内容");
        mEmptyTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mEmptyTitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams emptyTitleLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        emptyTitleLp.topMargin = dp(8);
        mEmptyView.addView(mEmptyTitle, emptyTitleLp);

        mEmptyHint = new TextView(getContext());
        mEmptyHint.setText("拖入图文随时存");
        mEmptyHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        mEmptyHint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams emptyHintLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        emptyHintLp.topMargin = dp(3);
        mEmptyView.addView(mEmptyHint, emptyHintLp);

        mContentContainer.addView(mEmptyView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        mScrollView = new ScrollView(getContext());
        mScrollView.setVerticalScrollBarEnabled(false);
        mScrollView.setOverScrollMode(OVER_SCROLL_NEVER);
        mScrollView.setClipToPadding(false);
        mScrollView.setPadding(dp(8), dp(6), dp(8), dp(6));

        mCardContainer = new LinearLayout(getContext());
        mCardContainer.setOrientation(LinearLayout.VERTICAL);
        mCardContainer.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        mScrollView.addView(mCardContainer, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        mContentContainer.addView(mScrollView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 4. Bottom clear button: 72dp footer, 114dp x 40dp pill.
        mFooter = new FrameLayout(getContext());
        LinearLayout.LayoutParams footerLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(FOOTER_HEIGHT_DP));
        mContentRoot.addView(mFooter, footerLp);

        mClearBtn = new TextView(getContext());
        mClearBtn.setText("清空");
        mClearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        mClearBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        mClearBtn.setGravity(Gravity.CENTER);
        mClearBtn.setIncludeFontPadding(false);
        mClearBtn.setOnClickListener(v -> clearTransferDock());
        FrameLayout.LayoutParams clearLp = new FrameLayout.LayoutParams(dp(114), dp(40));
        clearLp.gravity = Gravity.CENTER;
        mFooter.addView(mClearBtn, clearLp);

        View footerDivider = new View(getContext());
        FrameLayout.LayoutParams dividerLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f)));
        dividerLp.gravity = Gravity.TOP;
        mFooter.addView(footerDivider, dividerLp);
        mFooter.setTag(footerDivider);

        // 5. Drag listener: MUST return true on ACTION_DRAG_STARTED to receive ACTION_DRAG_ENDED.
        setOnDragListener((v, event) -> {
            int action = event.getAction();
            if (action == DragEvent.ACTION_DRAG_STARTED) {
                mDragActive = true;
                mDragPanelAside = true;
                mDragStartedAt = android.os.SystemClock.uptimeMillis();
                mDragScreenX = -1f;
                return true;
            }
            if (action == DragEvent.ACTION_DRAG_ENTERED
                    || action == DragEvent.ACTION_DRAG_LOCATION) {
                // getX() is WINDOW-local and this window is sliding while it
                // yields, so convert to a screen-absolute X.  Ignore the
                // (0,0) placeholder events some firmware emits.
                if (event.getX() != 0f || event.getY() != 0f) {
                    int[] loc = new int[2];
                    v.getLocationOnScreen(loc);
                    mDragScreenX = loc[0] + event.getX();
                    // The initial ENTERED fires on the card, before the panel
                    // has slid aside.  Ignore make-way events until the yield
                    // animation has settled; the drag STARTED at the dock, so
                    // no expansion is possible before it moves out anyway.
                    if (android.os.SystemClock.uptimeMillis() - mDragStartedAt
                            >= DRAG_START_GUARD_MS) {
                        updateDragMakeWay();
                    }
                }
                return true;
            }
            if (action == DragEvent.ACTION_DRAG_EXITED) {
                // Never collapse unconditionally.  EXITED also fires when the
                // sliding window moves out from under a stationary finger, and
                // a finger continuing right leaves the expanded window through
                // its right edge (only 8dp from the screen edge).  Collapsing
                // on either is what made the dock snap shut again on the same
                // gesture.  Only a real exit back into the app area -- far from
                // the right edge in screen-absolute coordinates -- re-yields.
                if (mDragActive && !mDragPanelAside && mDragScreenX >= 0f
                        && distanceFromRightEdge() > DRAG_BACK_EXIT_DP * mDensity) {
                    setDragPanelAside(true);
                }
                return true;
            }
            if (action == DragEvent.ACTION_DRAG_ENDED) {
                mDragActive = false;
                mDragPanelAside = false;
                mDragScreenX = -1f;
                boolean success = event.getResult();
                PortalLog.i(TAG, "ACTION_DRAG_ENDED received in TransferDockPanel, success=" + success);
                if (mController != null) {
                    mController.onPanelDragEnded(success);
                } else {
                    restoreFromDrag();
                }
                return true;
            }
            return false;
        });

        applyTheme();
        reloadItems();
    }

    private void ensureTintDrawable() {
        if (mPanelTintDrawable == null) {
            mPanelTintDrawable = new GradientDrawable();
        }
        if (!mIsMorphing) {
            mCurrentFillColor = mTheme.panelFill;
            mCurrentRadius = dp(PANEL_RADIUS_DP);
        }
        mPanelTintDrawable.setColor(mCurrentFillColor);
        mPanelTintDrawable.setCornerRadius(mCurrentRadius);
    }

    private Drawable buildPanelBackground() {
        ensureTintDrawable();
        return mPanelTintDrawable;
    }

    private Drawable buildCardBackground() {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(mTheme.cardBackground);
        bg.setCornerRadius(dp(CARD_RADIUS_DP));
        return bg;
    }

    private Drawable buildIconBackground() {
        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(mTheme.pressedOverlay);
        pressed.setCornerRadius(dp(20));

        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, pressed);
        states.addState(new int[]{}, new GradientDrawable());
        return states;
    }

    private Drawable buildFooterBackground() {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(mTheme.footerBackground);
        shape.setCornerRadius(dp(20));
        return new RippleDrawable(ColorStateList.valueOf(mTheme.pressedOverlay), shape, null);
    }

    private void applyTheme() {
        mTheme = TransferDockTheme.resolve(getContext(), mBlurAvailable);

        if (mLocalBlurDrawable != null && configureLocalBlur()) {
            mDrawerLayout.setBackground(buildLocalBlurBackground());
        } else {
            mDrawerLayout.setBackground(buildPanelBackground());
        }
        mTitleView.setText("中转站");
        mTitleView.setTextColor(mTheme.primaryText);
        mBackBtn.setImageDrawable(TransferDockRes.getBackIcon(
                getContext(), mDensity, mTheme.primaryText));
        mBackBtn.setBackground(buildIconBackground());

        mEmptyIcon.setColorFilter(mTheme.emptyIcon);
        mEmptyTitle.setTextColor(mTheme.secondaryText);
        mEmptyHint.setTextColor(mTheme.secondaryText);
        mEmptyHint.setAlpha(0.72f);

        mClearBtn.setTextColor(mTheme.footerText);
        mClearBtn.setBackground(buildFooterBackground());

        Object tag = mFooter.getTag();
        if (tag instanceof View) {
            ((View) tag).setBackgroundColor(mTheme.divider);
        }

        if (mThemeListener != null && mLastNotifiedNight != mTheme.night) {
            mLastNotifiedNight = mTheme.night;
            mThemeListener.onThemeChanged(mTheme.night);
        }
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyTheme();
        reloadItems();
    }

    /**
     * Called by the controller when the compositor blur state changes.
     * The panel keeps a readable translucent fallback when blur is disabled.
     */
    /**
     * Re-resolve the system night mode.  A detached View does not receive
     * onConfigurationChanged(), so the controller calls this before every open.
     */
    public void refreshTheme() {
        applyTheme();
        reloadItems();
    }

    public void setBackdropBlurAvailable(boolean available) {
        // Once the local BackgroundBlurDrawable is installed it is independent
        // of the cross-window blur switch.  Do not downgrade it.
        if (mLocalBlurDrawable != null || mBlurAvailable == available) {
            return;
        }
        mBlurAvailable = available;
        applyTheme();
        reloadItems();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        // The platform BackgroundBlurDrawable is local: it records a blur
        // region around this view's render node instead of the whole display.
        mDrawerLayout.post(this::installLocalBlur);
    }

    private void installLocalBlur() {
        if (mLocalBlurDrawable != null || !isAttachedToWindow()) {
            return;
        }
        try {
            Method getViewRootImpl = View.class.getDeclaredMethod("getViewRootImpl");
            getViewRootImpl.setAccessible(true);
            Object viewRoot = getViewRootImpl.invoke(mDrawerLayout);
            if (viewRoot == null) {
                throw new IllegalStateException("ViewRootImpl is null");
            }
            Method create = viewRoot.getClass().getMethod("createBackgroundBlurDrawable");
            Object drawable = create.invoke(viewRoot);
            if (!(drawable instanceof Drawable)) {
                throw new IllegalStateException("no BackgroundBlurDrawable");
            }
            mLocalBlurDrawable = (Drawable) drawable;
            mBlurSetRadius = drawable.getClass().getMethod("setBlurRadius", int.class);
            mBlurSetCorner = drawable.getClass().getMethod("setCornerRadius", float.class);
            mBlurSetColor = drawable.getClass().getMethod("setColor", int.class);
            if (!configureLocalBlur()) {
                throw new IllegalStateException("cannot configure BackgroundBlurDrawable");
            }
            mBlurAvailable = true;
            mDrawerLayout.setBackground(buildLocalBlurBackground());
            applyTheme();
            PortalLog.i(TAG, "local BackgroundBlurDrawable installed");
        } catch (Throwable t) {
            mLocalBlurDrawable = null;
            mBlurSetRadius = null;
            mBlurSetCorner = null;
            mBlurSetColor = null;
            mBlurAvailable = false;
            mDrawerLayout.setBackground(buildPanelBackground());
            applyTheme();
            PortalLog.w(TAG, "local blur unavailable, using translucent panel", t);
        }
    }

    private boolean configureLocalBlur() {
        if (mLocalBlurDrawable == null || mBlurSetRadius == null
                || mBlurSetCorner == null || mBlurSetColor == null) {
            return false;
        }
        try {
            int blurRadius = mIsMorphing && mLastBlurRadiusPx >= 0 ? mLastBlurRadiusPx : dp(32);
            float corner = mIsMorphing ? mCurrentRadius : (float) dp(PANEL_RADIUS_DP);
            mBlurSetRadius.invoke(mLocalBlurDrawable, blurRadius);
            mBlurSetCorner.invoke(mLocalBlurDrawable, corner);
            // The tint is a separate layer below the content so the blur
            // drawable can remain transparent and the panel keeps its color.
            mBlurSetColor.invoke(mLocalBlurDrawable, Color.TRANSPARENT);
            mLocalBlurDrawable.invalidateSelf();
            return true;
        } catch (Throwable t) {
            PortalLog.w(TAG, "configure local blur failed", t);
            return false;
        }
    }

    private Drawable buildLocalBlurBackground() {
        ensureTintDrawable();
        return new LayerDrawable(new Drawable[]{mLocalBlurDrawable, mPanelTintDrawable});
    }

    public void restoreFromDrag() {
        mDrawerLayout.animate().cancel();
        mDrawerLayout.animate().alpha(1.0f).setDuration(180).start();
    }

    public void reloadItems() {
        final int generation = ++mLoadGeneration;
        TransferDockIo.execute(() -> {
            if (generation != mLoadGeneration) return;
            try {
                TransferDockManager mgr = TransferDockManager.getInstance(getContext());
                mgr.initialize();
                List<TransferDockItem> list = mgr.getItems();
                mIoResults.post(() -> {
                    if (generation == mLoadGeneration && isAttachedToWindow()) bindItems(list);
                });
            } catch (Throwable ignored) { }
        });
    }

    private void bindItems(List<TransferDockItem> list) {
        mCardContainer.removeAllViews();

        boolean empty = list.isEmpty();
        mEmptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        mScrollView.setVisibility(empty ? View.GONE : View.VISIBLE);
        mFooter.setVisibility(empty ? View.GONE : View.VISIBLE);

        if (empty) {
            return;
        }

        for (TransferDockItem item : list) {
            mCardContainer.addView(createCardView(item));
        }
        mScrollView.scrollTo(0, 0);
    }

    private View createCardView(TransferDockItem item) {
        FrameLayout card = new FrameLayout(getContext());
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                dp(CARD_WIDTH_DP), dp(CARD_HEIGHT_DP));
        cardLp.gravity = Gravity.CENTER_HORIZONTAL;
        cardLp.bottomMargin = dp(8);
        card.setLayoutParams(cardLp);
        card.setBackground(buildCardBackground());
        card.setClipToOutline(true);
        card.setContentDescription(item.getTitle());

        if (item.getType() == TransferDockItem.TYPE_IMAGE && item.getThumbnailPath() != null) {
            ImageView thumbView = new ImageView(getContext());
            thumbView.setScaleType(ImageView.ScaleType.CENTER_CROP);
            final int generation = mLoadGeneration;
            TransferDockIo.execute(() -> {
                if (generation != mLoadGeneration) return;
                Bitmap loaded;
                try { loaded = BoundedBitmapDecoder.thumbnail(item.getThumbnailPath()); }
                catch (Throwable ignored) { return; }
                if (loaded == null) return;
                mIoResults.post(() -> {
                    if (generation == mLoadGeneration && thumbView.isAttachedToWindow()) {
                        thumbView.setImageBitmap(loaded);
                    } else loaded.recycle();
                });
            });
            card.addView(thumbView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        } else {
            LinearLayout textLayout = new LinearLayout(getContext());
            textLayout.setOrientation(LinearLayout.VERTICAL);
            textLayout.setPadding(dp(10), dp(9), dp(10), dp(8));

            TextView titleView = new TextView(getContext());
            titleView.setText(item.getTitle());
            titleView.setTextColor(mTheme.cardText);
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            titleView.setMaxLines(3);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            titleView.setLineSpacing(dp(1.5f), 1.0f);
            LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.0f);
            textLayout.addView(titleView, titleLp);

            TextView timeView = new TextView(getContext());
            timeView.setText(item.getDetail());
            timeView.setTextColor(mTheme.cardSecondaryText);
            timeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
            timeView.setSingleLine(true);
            timeView.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams timeLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            textLayout.addView(timeView, timeLp);

            card.addView(textLayout, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }

        card.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == android.view.MotionEvent.ACTION_DOWN) {
                v.animate().cancel();
                v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90).start();
            } else if (action == android.view.MotionEvent.ACTION_UP
                    || action == android.view.MotionEvent.ACTION_CANCEL) {
                v.animate().cancel();
                v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(120).start();
            }
            return false;
        });

        card.setOnLongClickListener(v -> {
            v.animate().cancel();
            v.setScaleX(1.0f);
            v.setScaleY(1.0f);
            startDragOut(card, item);
            return true;
        });

        card.setOnClickListener(v -> showItemOptions(card, item));
        return card;
    }

    /**
     * Single source of truth for the make-way transitions, driven by the
     * finger's ABSOLUTE distance from the right screen edge (invariant while
     * the panel window slides ~110dp).
     *
     * Widely separated thresholds give hysteresis: the panel yields on drag
     * start, expands again only when the payload comes back within
     * {@link #DRAG_BACK_ENTER_DP} of the edge, and re-yields only beyond
     * {@link #DRAG_BACK_EXIT_DP}.  Moving right toward the edge can therefore
     * never collapse it -- the reported bug.
     */
    private void updateDragMakeWay() {
        if (!mDragActive || mDragScreenX < 0f) {
            return;
        }
        float distance = distanceFromRightEdge();
        if (mDragPanelAside) {
            if (distance <= DRAG_BACK_ENTER_DP * mDensity) {
                setDragPanelAside(false);
            }
        } else if (distance > DRAG_BACK_EXIT_DP * mDensity) {
            setDragPanelAside(true);
        }
    }

    private float distanceFromRightEdge() {
        return getResources().getDisplayMetrics().widthPixels - mDragScreenX;
    }

    private void setDragPanelAside(boolean aside) {
        if (mDragPanelAside == aside) {
            return;
        }
        mDragPanelAside = aside;
        if (mController == null) {
            return;
        }
        if (aside) {
            mController.onPanelDragExited();
        } else {
            mController.onPanelDragEntered();
        }
    }

    @Nullable
    private ClipData buildDragClip(TransferDockItem item) {
        if (item.getType() != TransferDockItem.TYPE_TEXT) {
            Uri uri = TransferDockFiles.uriFor(item);
            if (uri == null) {
                PortalLog.w(TAG, "cannot export non-text item for drag: " + item.getTitle());
                return null;
            }
            String mime = item.getMimeType();
            if (TextUtils.isEmpty(mime)) {
                mime = "application/octet-stream";
            }
            List<String> mimeTypes = new ArrayList<>();
            mimeTypes.add(mime);
            if (mime.startsWith("image/")) {
                if (!"image/*".equals(mime)) {
                    mimeTypes.add("image/*");
                }
            } else if (!"*/*".equals(mime)) {
                mimeTypes.add("*/*");
            }
            mimeTypes.add(ClipDescription.MIMETYPE_TEXT_URILIST);
            mimeTypes.add(TransferDockContract.DRAG_MIME);

            ClipDescription desc = new ClipDescription(
                    TextUtils.isEmpty(item.getTitle()) ? "内容" : item.getTitle(),
                    mimeTypes.toArray(new String[0]));
            // The URI is the entire payload.  Never put the card title in
            // the text slot: text/plain targets would otherwise accept the
            // image drag and insert a title string instead of the bitmap.
            ClipData.Item clipItem = new ClipData.Item(null, null, null, uri);
            PortalLog.i(TAG, "startDragOut: uri=" + uri + " mime=" + mime
                    + " types=" + mimeTypes);
            return new ClipData(desc, clipItem);
        }

        String text = item.getText();
        if (TextUtils.isEmpty(text)) text = item.getTitle();
        ClipDescription description = new ClipDescription("TransferDock",
                new String[]{ClipDescription.MIMETYPE_TEXT_PLAIN, TransferDockContract.DRAG_MIME});
        return new ClipData(description, new ClipData.Item(text));
    }

    private void startDragOut(View cardView, TransferDockItem item) {
        cardView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);

        ClipData clipData = buildDragClip(item);
        if (clipData == null) {
            Toast.makeText(getContext(), "图片准备失败，请重试", Toast.LENGTH_SHORT).show();
            return;
        }

        View.DragShadowBuilder shadow = new View.DragShadowBuilder(cardView) {
            @Override
            public void onProvideShadowMetrics(android.graphics.Point outShadowSize,
                                               android.graphics.Point outShadowTouchPoint) {
                outShadowSize.set(cardView.getWidth(), cardView.getHeight());
                outShadowTouchPoint.set(cardView.getWidth() / 2, cardView.getHeight() / 2);
            }

            @Override
            public void onDrawShadow(Canvas canvas) {
                float prevAlpha = cardView.getAlpha();
                cardView.setAlpha(1.0f);
                super.onDrawShadow(canvas);
                cardView.setAlpha(prevAlpha);
            }
        };

        mDrawerLayout.animate().cancel();
        mDrawerLayout.setAlpha(1.0f);
        mDragActive = true;
        mDragPanelAside = true;
        mDragStartedAt = android.os.SystemClock.uptimeMillis();
        mDragScreenX = -1f;

        if (mController != null) {
            mController.onPanelDragStarted();
        }

        int flags = View.DRAG_FLAG_GLOBAL | View.DRAG_FLAG_GLOBAL_URI_READ;
        boolean started;
        try { started = cardView.startDragAndDrop(clipData, shadow, item, flags); }
        catch (RuntimeException failure) { started = false; }
        if (!started) {
            mDragActive = false;
            mDragPanelAside = false;
            mDragScreenX = -1f;
            if (mController != null) {
                mController.onPanelDragEnded(false);
            } else {
                restoreFromDrag();
            }
        }
    }

    private void copyItem(TransferDockItem item) {
        ClipboardManager cm = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
        if (item.getType() != TransferDockItem.TYPE_TEXT) {
            Uri uri = TransferDockFiles.uriFor(item);
            if (uri != null) {
                cm.setPrimaryClip(new ClipData(new ClipDescription("image",
                        new String[]{item.getMimeType()}), new ClipData.Item(uri)));
                Toast.makeText(getContext(), "图片已复制到剪贴板", Toast.LENGTH_SHORT).show();
                return;
            }
            Toast.makeText(getContext(), "图片准备失败，请重试", Toast.LENGTH_SHORT).show();
            return;
        }
        String t = item.getText() != null ? item.getText() : item.getTitle();
        cm.setPrimaryClip(ClipData.newPlainText("TransferDock", t));
        Toast.makeText(getContext(), "文本已复制到剪贴板", Toast.LENGTH_SHORT).show();
    }

    private TransferDockDialogHost getDialogHost() {
        if (mDialogHost == null) {
            mDialogHost = new TransferDockDialogHost(getContext());
        }
        return mDialogHost;
    }

    private void editItem(View anchor, TransferDockItem item) {
        String text = item.getText() != null ? item.getText() : item.getTitle();
        if (TextUtils.isEmpty(text)) {
            Toast.makeText(getContext(), "没有可编辑的文本", Toast.LENGTH_SHORT).show();
            return;
        }
        int touchX = -1;
        int touchY = -1;
        if (anchor != null) {
            int[] loc = new int[2];
            anchor.getLocationOnScreen(loc);
            touchX = loc[0] + anchor.getWidth() / 2;
            touchY = loc[1] + anchor.getHeight() / 2;
        }
        try {
            Intent intent = com.github.leaf.hyperportal.bigbang.BigBangContract.createEditIntent(
                    getContext(), text, item.getId(), touchX, touchY);
            getContext().startActivity(intent);
            dismissWithAnim();
        } catch (RuntimeException failure) {
            PortalLog.w(TAG, "failed to launch BigBang editor", failure);
            Toast.makeText(getContext(), "无法打开编辑", Toast.LENGTH_SHORT).show();
        }
    }

    private void showItemOptions(View anchor, TransferDockItem item) {
        Runnable onEdit = item.getType() == TransferDockItem.TYPE_TEXT
                ? () -> editItem(anchor, item)
                : null;
        try {
            getDialogHost().showItemOptions(
                    item,
                    onEdit,
                    () -> copyItem(item),
                    () -> shareItem(item),
                    () -> deleteItem(item));
        } catch (Throwable t) {
            PortalLog.w(TAG, "Miuix item dialog failed, using platform fallback", t);
            showItemOptionsLegacy(anchor, item);
        }
    }

    private void shareItem(TransferDockItem item) {
        Intent shareIntent = new Intent(Intent.ACTION_SEND);
        Uri uri = item.getType() != TransferDockItem.TYPE_TEXT
                ? TransferDockFiles.uriFor(item)
                : null;
        if (item.getType() != TransferDockItem.TYPE_TEXT && uri == null) {
            Toast.makeText(getContext(), "图片准备失败，请重试", Toast.LENGTH_SHORT).show();
            return;
        }
        if (uri != null) {
            String mime = item.getMimeType();
            if (TextUtils.isEmpty(mime)) {
                mime = item.getType() == TransferDockItem.TYPE_IMAGE ? "image/*" : "*/*";
            }
            shareIntent.setType(mime);
            shareIntent.putExtra(Intent.EXTRA_STREAM, uri);
            shareIntent.setClipData(new ClipData(new ClipDescription("内容",
                    new String[]{mime}), new ClipData.Item(uri)));
            shareIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else {
            shareIntent.setType("text/plain");
            shareIntent.putExtra(Intent.EXTRA_TEXT,
                    item.getText() != null ? item.getText() : item.getTitle());
        }
        shareIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Intent chooser = Intent.createChooser(shareIntent, "分享到");
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        TransferDockIo.execute(() -> {
            if (uri != null) com.github.leaf.hyperportal.system.PortalSystemUiModule.grantReadToCommonTargets(getContext(), uri);
            mIoResults.post(() -> {
                if (!isAttachedToWindow()) return;
                try {
                    getContext().startActivity(chooser);
                    dismissWithAnim();
                } catch (RuntimeException failure) {
                    Toast.makeText(getContext(), "无法打开分享", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void deleteItem(TransferDockItem item) {
        TransferDockIo.execute(() -> {
            boolean removed;
            try { removed = TransferDockManager.getInstance(getContext()).removeItem(item.getId()); }
            catch (Throwable ignored) { removed = false; }
            final boolean success = removed;
            mIoResults.post(() -> {
                if (!isAttachedToWindow()) return;
                reloadItems();
                Toast.makeText(getContext(), success ? "已删除" : "删除失败", Toast.LENGTH_SHORT).show();
                if (mController != null && TransferDockManager.getInstance(getContext()).getItemCount() == 0) {
                    mController.hideFloatBar();
                }
            });
        });
    }

    private void showItemOptionsLegacy(View anchor, TransferDockItem item) {
        try {
            boolean editable = item.getType() == TransferDockItem.TYPE_TEXT;
            String[] options = editable
                    ? new String[]{"编辑", "复制", "分享", "删除"}
                    : new String[]{"复制", "分享", "删除"};
            android.app.AlertDialog.Builder builder = new android.app.AlertDialog.Builder(
                    getContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert);
            builder.setTitle(item.getTitle());
            builder.setItems(options, (dialog, which) -> {
                int actionIndex = editable ? which : which + 1;
                if (actionIndex == 0) {
                    editItem(anchor, item);
                } else if (actionIndex == 1) {
                    copyItem(item);
                } else if (actionIndex == 2) {
                    shareItem(item);
                } else if (actionIndex == 3) {
                    deleteItem(item);
                }
            });
            builder.setNegativeButton("取消", null);
            android.app.AlertDialog dialog = builder.create();
            if (dialog.getWindow() != null) {
                dialog.getWindow().setType(resolveDialogWindowType());
            }
            dialog.show();
        } catch (Throwable t) {
            PortalLog.w(TAG, "showItemOptionsLegacy dialog failed, fallback to copy", t);
            copyItem(item);
        }
    }

    private int resolveDialogWindowType() {
        if ("com.android.systemui".equals(getContext().getPackageName())) {
            return 2024; // TYPE_NAVIGATION_BAR_PANEL
        }
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
    }

    private void clearTransferDock() {
        TransferDockIo.execute(() -> {
            boolean cleared;
            try { cleared = TransferDockManager.getInstance(getContext()).clearAll(); }
            catch (Throwable ignored) { cleared = false; }
            final boolean success = cleared;
            mIoResults.post(() -> {
                if (!isAttachedToWindow()) return;
                reloadItems();
                Toast.makeText(getContext(), success ? "中转站已清空" : "清空失败", Toast.LENGTH_SHORT).show();
                if (success && mController != null) mController.hideFloatBar();
            });
        });
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!mDragActive && !mIsDismissing) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mHitRect.set(
                            mDrawerLayout.getLeft(),
                            mDrawerLayout.getTop(),
                            mDrawerLayout.getRight(),
                            mDrawerLayout.getBottom());
                    mOutsideTouchDown = !mHitRect.contains(event.getX(), event.getY());
                    if (mOutsideTouchDown) {
                        return true;
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    if (mOutsideTouchDown) {
                        mOutsideTouchDown = false;
                        requestDismiss();
                        return true;
                    }
                    break;
                case MotionEvent.ACTION_CANCEL:
                    mOutsideTouchDown = false;
                    break;
            }
        }
        return super.onTouchEvent(event);
    }

    private void snapDrawerToRest() {
        mIsMorphing = false;
        mLastBlurRadiusPx = dp(32);
        applyMorphFrame(
                mRestLeft, mRestTop, mRestRight, mRestBottom,
                dp(PANEL_RADIUS_DP), mTheme.panelFill, 1.0f, 1.0f, 1.0f);
        mDrawerLayout.setAlpha(1.0f);
        mDrawerLayout.setTranslationX(0f);
        mDrawerLayout.setScaleX(1.0f);
        mDrawerLayout.setScaleY(1.0f);
    }

    private MorphEndpoint captureCurrentEndpoint() {
        return new MorphEndpoint(
                mCurrentLeft, mCurrentTop, mCurrentRight, mCurrentBottom,
                mCurrentRadius, mCurrentFillColor, true);
    }

    private void applyMorphFrame(float left, float top, float right, float bottom,
                                 float radius, int fillColor, float blurProgress,
                                 float contentAlpha, float contentScale) {
        mCurrentLeft = left;
        mCurrentTop = top;
        mCurrentRight = right;
        mCurrentBottom = bottom;
        mCurrentRadius = Math.max(0f, radius);
        mCurrentFillColor = fillColor;

        int w = Math.max(1, Math.round(right - left));
        int h = Math.max(1, Math.round(bottom - top));
        int l = Math.round(left);
        int t = Math.round(top);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) mDrawerLayout.getLayoutParams();
        if (lp.width != w || lp.height != h || lp.leftMargin != l || lp.topMargin != t) {
            lp.width = w;
            lp.height = h;
            lp.leftMargin = l;
            lp.topMargin = t;
            mDrawerLayout.setLayoutParams(lp);
        }

        ensureTintDrawable();
        mPanelTintDrawable.setColor(fillColor);
        mPanelTintDrawable.setCornerRadius(mCurrentRadius);
        mDrawerLayout.invalidateOutline();

        int targetBlurPx = Math.max(0, Math.round(dp(32) * clamp01(blurProgress)));
        if (mLocalBlurDrawable != null && mBlurSetCorner != null && mBlurSetRadius != null) {
            try {
                mBlurSetCorner.invoke(mLocalBlurDrawable, mCurrentRadius);
                if (targetBlurPx != mLastBlurRadiusPx) {
                    mBlurSetRadius.invoke(mLocalBlurDrawable, targetBlurPx);
                    mLastBlurRadiusPx = targetBlurPx;
                }
                mLocalBlurDrawable.invalidateSelf();
            } catch (Throwable ignored) {
            }
        }

        mContentRoot.setPivotX(getPanelWidthPx() / 2f);
        mContentRoot.setPivotY(mPanelHeightPx / 2f);
        mContentRoot.setAlpha(clamp01(contentAlpha));
        mContentRoot.setScaleX(contentScale);
        mContentRoot.setScaleY(contentScale);
    }

    private static float lerp(float start, float end, float t) {
        return start + (end - start) * t;
    }

    private static float clamp01(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    private static int blendColor(int from, int to, float fraction) {
        float f = clamp01(fraction);
        int a = Math.round(Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * f);
        int r = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * f);
        int g = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * f);
        int b = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * f);
        return Color.argb(a, r, g, b);
    }

    public void showWithAnim() {
        showWithMorph(null);
    }

    public void showWithMorph(@Nullable MorphEndpoint origin) {
        boolean interrupted = mAnim != null && mAnim.isRunning();
        MorphEndpoint start = interrupted ? captureCurrentEndpoint() : origin;
        float startContentAlpha = interrupted ? mContentRoot.getAlpha() : 0f;
        float startContentScale = interrupted ? mContentRoot.getScaleX() : 0f;

        mIsDismissing = false;
        if (mAnim != null) {
            mAnim.removeAllListeners();
            mAnim.cancel();
            mAnim = null;
        }
        mDrawerLayout.animate().cancel();
        mDrawerLayout.setAlpha(1.0f);
        mDrawerLayout.setTranslationX(0f);
        mDrawerLayout.setScaleX(1.0f);
        mDrawerLayout.setScaleY(1.0f);
        setVisibility(View.VISIBLE);

        if (start == null) {
            snapDrawerToRest();
            mDrawerLayout.setPivotX(getPanelWidthPx());
            mDrawerLayout.setPivotY(mPanelHeightPx / 2f);
            mDrawerLayout.setScaleX(0.94f);
            mDrawerLayout.setScaleY(0.97f);
            mAnim = ValueAnimator.ofFloat(0f, 1f);
            mAnim.setDuration(280);
            mAnim.setInterpolator(sEaseInterpolator);
            mAnim.addUpdateListener(animation -> {
                float frac = (Float) animation.getAnimatedValue();
                mDrawerLayout.setScaleX(0.94f + 0.06f * frac);
                mDrawerLayout.setScaleY(0.97f + 0.03f * frac);
            });
            mAnim.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (mAnim == animation) {
                        mAnim = null;
                    }
                }
            });
            mAnim.start();
            return;
        }

        final float startLeft = start.left;
        final float startTop = start.top;
        final float startRight = start.right;
        final float startBottom = start.bottom;
        final float startRadius = start.radius;
        final int startColor = start.useCustomColor ? start.fillColor : mTheme.panelFill;
        final float endRadius = dp(PANEL_RADIUS_DP);
        final int endColor = mTheme.panelFill;
        final boolean wideOrigin = (startRight - startLeft) >= getPanelWidthPx() * 0.5f;
        final float baseScale = interrupted ? startContentScale : (wideOrigin ? 0.94f : 0.86f);
        final float baseAlpha = interrupted ? startContentAlpha : 0f;

        mIsMorphing = true;
        applyMorphFrame(
                startLeft, startTop, startRight, startBottom,
                startRadius, startColor, wideOrigin ? 0.6f : 0f, baseAlpha, baseScale);

        mAnim = ValueAnimator.ofFloat(0f, (float) OPEN_MORPH_DURATION_MS);
        mAnim.setDuration(OPEN_MORPH_DURATION_MS);
        mAnim.setInterpolator(sLinearInterpolator);
        mAnim.addUpdateListener(animation -> {
            float elapsedMs = (Float) animation.getAnimatedValue();
            float geomFrac = evalNormalizedSpring(
                    OPEN_BOUNDS_DAMPING, OPEN_BOUNDS_RESPONSE, elapsedMs, OPEN_MORPH_DURATION_MS);
            float l = lerp(startLeft, mRestLeft, geomFrac);
            float t = lerp(startTop, mRestTop, geomFrac);
            float r = lerp(startRight, mRestRight, geomFrac);
            float b = lerp(startBottom, mRestBottom, geomFrac);
            float rad = Math.max(0f, lerp(startRadius, endRadius, geomFrac));

            // Container color & blur follow HyperOS N(200) fast ease-out.
            float surfaceFrac = decelerateQuad(elapsedMs / 220f);
            int col = blendColor(startColor, endColor, surfaceFrac);
            float blurProgress = wideOrigin ? lerp(0.6f, 1.0f, surfaceFrac) : surfaceFrac;

            // Inner content scale is critically damped (1.0, 0.424s) with zero bounce;
            // inner alpha fades linearly over ~280-300ms after the bar begins opening.
            float scaleFrac = evalNormalizedSpring(
                    OPEN_CONTENT_DAMPING, OPEN_CONTENT_RESPONSE, elapsedMs, OPEN_MORPH_DURATION_MS);
            float contentScale = lerp(baseScale, 1.0f, scaleFrac);
            float alphaStartMs = wideOrigin ? 0f : 35f;
            float alphaSpanMs = wideOrigin ? 240f : 265f;
            float revealed = clamp01((elapsedMs - alphaStartMs) / alphaSpanMs);
            float contentAlpha = interrupted ? lerp(baseAlpha, 1.0f, clamp01(elapsedMs / 240f)) : revealed;

            applyMorphFrame(l, t, r, b, rad, col, blurProgress, contentAlpha, contentScale);
        });
        mAnim.addListener(new AnimatorListenerAdapter() {
            private boolean mCancelled = false;

            @Override
            public void onAnimationCancel(Animator animation) {
                mCancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (mAnim == animation) {
                    mAnim = null;
                }
                if (!mCancelled) {
                    snapDrawerToRest();
                }
            }
        });
        mAnim.start();
    }

    private void requestDismiss() {
        if (mController != null) {
            mController.dismissDrawer();
        } else {
            dismissWithAnim();
        }
    }

    public void dismissWithAnim() {
        if (mIsDismissing) return;
        mIsDismissing = true;

        if (mAnim != null) {
            mAnim.removeAllListeners();
            mAnim.cancel();
            mAnim = null;
        }
        mDrawerLayout.animate().cancel();

        final MorphEndpoint target = mCollapseTargetProvider != null
                ? mCollapseTargetProvider.getCollapseTarget()
                : null;

        if (target == null) {
            mIsMorphing = false;
            final float startScaleX = mDrawerLayout.getScaleX();
            final float startScaleY = mDrawerLayout.getScaleY();
            final float startAlpha = mDrawerLayout.getAlpha();
            final float startTx = mDrawerLayout.getTranslationX();
            mDrawerLayout.setPivotX(mDrawerLayout.getWidth());
            mDrawerLayout.setPivotY(mDrawerLayout.getHeight() / 2f);
            mAnim = ValueAnimator.ofFloat(0f, 1f);
            mAnim.setDuration(200);
            mAnim.setInterpolator(sCollapseInterpolator);
            mAnim.addUpdateListener(animation -> {
                float frac = (Float) animation.getAnimatedValue();
                mDrawerLayout.setScaleX(lerp(startScaleX, 0.86f, frac));
                mDrawerLayout.setScaleY(lerp(startScaleY, 0.90f, frac));
                mDrawerLayout.setTranslationX(lerp(startTx, dp(24), frac));
                mDrawerLayout.setAlpha(startAlpha * (1.0f - frac));
            });
            mAnim.addListener(new AnimatorListenerAdapter() {
                private boolean mCancelled = false;

                @Override
                public void onAnimationCancel(Animator animation) {
                    mCancelled = true;
                }

                @Override
                public void onAnimationEnd(Animator animation) {
                    if (mAnim == animation) {
                        mAnim = null;
                    }
                    if (!mCancelled) {
                        setVisibility(View.GONE);
                        if (mDismissListener != null) {
                            mDismissListener.onPanelDismiss();
                        }
                    }
                }
            });
            mAnim.start();
            return;
        }

        final float startLeft = mCurrentLeft;
        final float startTop = mCurrentTop;
        final float startRight = mCurrentRight;
        final float startBottom = mCurrentBottom;
        final float startRadius = mCurrentRadius;
        final int startColor = mCurrentFillColor;
        final float startContentAlpha = mContentRoot.getAlpha();
        final float startContentScale = mContentRoot.getScaleX();
        final int targetColor = target.useCustomColor ? target.fillColor : mTheme.panelFill;

        mIsMorphing = true;
        mAnim = ValueAnimator.ofFloat(0f, (float) CLOSE_MORPH_DURATION_MS);
        mAnim.setDuration(CLOSE_MORPH_DURATION_MS);
        mAnim.setInterpolator(sLinearInterpolator);
        mAnim.addUpdateListener(animation -> {
            float elapsedMs = (Float) animation.getAnimatedValue();
            float geomFrac = clamp01(evalNormalizedSpring(
                    CLOSE_BOUNDS_DAMPING, CLOSE_BOUNDS_RESPONSE, elapsedMs, CLOSE_MORPH_DURATION_MS));
            float l = lerp(startLeft, target.left, geomFrac);
            float t = lerp(startTop, target.top, geomFrac);
            float r = lerp(startRight, target.right, geomFrac);
            float b = lerp(startBottom, target.bottom, geomFrac);
            float rad = Math.max(0f, lerp(startRadius, target.radius, geomFrac));

            float surfaceFrac = clamp01(elapsedMs / 280f);
            int col = blendColor(startColor, targetColor, surfaceFrac);
            float blurProgress = 1.0f - surfaceFrac;

            float scaleFrac = evalNormalizedSpring(
                    CLOSE_CONTENT_DAMPING, CLOSE_CONTENT_RESPONSE, elapsedMs, CLOSE_MORPH_DURATION_MS);
            float contentScale = lerp(startContentScale, 0.86f, scaleFrac);
            float contentAlpha = startContentAlpha * (1.0f - clamp01(elapsedMs / 200f));

            applyMorphFrame(l, t, r, b, rad, col, blurProgress, contentAlpha, contentScale);
        });
        mAnim.addListener(new AnimatorListenerAdapter() {
            private boolean mCancelled = false;

            @Override
            public void onAnimationCancel(Animator animation) {
                mCancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (mAnim == animation) {
                    mAnim = null;
                }
                mIsMorphing = false;
                if (!mCancelled) {
                    setVisibility(View.GONE);
                    if (mDismissListener != null) {
                        mDismissListener.onPanelDismiss();
                    }
                }
            }
        });
        mAnim.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        mLoadGeneration++;
        mIoResults.removeCallbacksAndMessages(null);
        mDragActive = false;
        if (mDialogHost != null) {
            mDialogHost.dismiss();
        }
        if (mAnim != null) {
            mAnim.removeAllListeners();
            mAnim.cancel();
            mAnim = null;
        }
        mDrawerLayout.animate().cancel();
        mIsMorphing = false;
        mIsDismissing = false;
        mOutsideTouchDown = false;
        mLastBlurRadiusPx = -1;
        mLocalBlurDrawable = null;
        mBlurSetRadius = null;
        mBlurSetCorner = null;
        mBlurSetColor = null;
        super.onDetachedFromWindow();
    }
}
