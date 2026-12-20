// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.smart;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Android PackageManager implementation of {@link SmartActionMatcher.PackageProbe}.
 * Always invoke off SystemUI's main thread.
 */
public final class AndroidSmartPackageProbe implements SmartActionMatcher.PackageProbe {

    private final PackageManager mPm;
    private final Map<String, String> mLabelCache = new ConcurrentHashMap<>();
    private final Map<String, Boolean> mInstalledCache = new ConcurrentHashMap<>();
    private String mDefaultBrowser;
    private boolean mDefaultBrowserResolved;
    private String mDefaultDialer;
    private boolean mDefaultDialerResolved;
    private String mDefaultMail;
    private boolean mDefaultMailResolved;

    public AndroidSmartPackageProbe(Context context) {
        this.mPm = context.getPackageManager();
    }

    @Override
    public boolean isPackageInstalled(String packageName) {
        if (TextUtils.isEmpty(packageName)) return false;
        Boolean cached = mInstalledCache.get(packageName);
        if (cached != null) return cached;
        boolean installed;
        try {
            mPm.getApplicationInfo(packageName, 0);
            installed = true;
        } catch (Throwable ignored) {
            installed = false;
        }
        mInstalledCache.put(packageName, installed);
        return installed;
    }

    @Override
    public List<String> resolveViewPackages(String uri) {
        if (TextUtils.isEmpty(uri)) return Collections.emptyList();
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
            List<ResolveInfo> list = mPm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY);
            if (list == null || list.isEmpty()) return Collections.emptyList();
            List<String> pkgs = new ArrayList<>(list.size());
            for (ResolveInfo ri : list) {
                if (ri != null && ri.activityInfo != null && !TextUtils.isEmpty(ri.activityInfo.packageName)) {
                    pkgs.add(ri.activityInfo.packageName);
                }
            }
            return pkgs;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    @Override
    public String resolveOpenActivity(String uri, String packageName) {
        if (TextUtils.isEmpty(uri) || TextUtils.isEmpty(packageName)) return null;
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
            intent.setPackage(packageName);
            ResolveInfo ri = mPm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null && packageName.equals(ri.activityInfo.packageName)) {
                return ri.activityInfo.name;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    @Override
    public String resolveDefaultBrowser() {
        if (mDefaultBrowserResolved) return mDefaultBrowser;
        mDefaultBrowserResolved = true;
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse("http://"));
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            ResolveInfo ri = mPm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null) {
                String pkg = ri.activityInfo.packageName;
                if (!"android".equals(pkg) && !"com.android.intentresolver".equals(pkg)) {
                    mDefaultBrowser = pkg;
                }
            }
        } catch (Throwable ignored) {
        }
        return mDefaultBrowser;
    }

    @Override
    public String resolveDefaultDialer() {
        if (mDefaultDialerResolved) return mDefaultDialer;
        mDefaultDialerResolved = true;
        try {
            Intent intent = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:"));
            ResolveInfo ri = mPm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null) {
                String pkg = ri.activityInfo.packageName;
                if (!"android".equals(pkg) && !"com.android.intentresolver".equals(pkg)) {
                    mDefaultDialer = pkg;
                }
            }
        } catch (Throwable ignored) {
        }
        return mDefaultDialer;
    }

    @Override
    public String resolveDefaultMail() {
        if (mDefaultMailResolved) return mDefaultMail;
        mDefaultMailResolved = true;
        try {
            Intent intent = new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"));
            ResolveInfo ri = mPm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null) {
                String pkg = ri.activityInfo.packageName;
                if (!"android".equals(pkg) && !"com.android.intentresolver".equals(pkg)) {
                    mDefaultMail = pkg;
                }
            }
        } catch (Throwable ignored) {
        }
        return mDefaultMail;
    }

    @Override
    public String getAppLabel(String packageName) {
        if (TextUtils.isEmpty(packageName)) return "";
        String cached = mLabelCache.get(packageName);
        if (cached != null) return cached;
        String label = packageName;
        try {
            ApplicationInfo info = mPm.getApplicationInfo(packageName, 0);
            CharSequence cs = mPm.getApplicationLabel(info);
            if (!TextUtils.isEmpty(cs)) {
                label = cs.toString().trim();
            }
        } catch (Throwable ignored) {
        }
        mLabelCache.put(packageName, label);
        return label;
    }

    public Drawable loadAppIcon(String packageName) {
        if (TextUtils.isEmpty(packageName)) return null;
        try {
            return mPm.getApplicationIcon(packageName);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
