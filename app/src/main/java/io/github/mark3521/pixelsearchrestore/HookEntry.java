package io.github.mark3521.pixelsearchrestore;

import android.app.PendingIntent;
import android.appwidget.AppWidgetHostView;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.util.Pair;
import android.view.View;
import android.view.ViewParent;

import java.util.Locale;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Restores the classic Pixel Launcher bottom-search behavior by redirecting
 * the Google Search widget's primary search click to Launcher All Apps search.
 *
 * Android 17/API 37 uses RemoteViews.RemoteResponse + InteractionHandler.
 * Older Android releases used RemoteViews.OnClickHandler.
 */
public final class HookEntry implements IXposedHookLoadPackage {
    private static final String TAG = "PixelSearchRestore";
    private static final String LAUNCHER_PACKAGE = "com.google.android.apps.nexuslauncher";
    private static final String GOOGLE_APP_PACKAGE = "com.google.android.googlequicksearchbox";
    private static final String LAUNCHER_ACTIVITY =
            "com.google.android.apps.nexuslauncher.NexusLauncherActivity";
    private static final String OPEN_DRAWER_SEARCH_ACTION =
            "launcher.intent_action_all_apps_toggle";

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) {
        if (!LAUNCHER_PACKAGE.equals(lpparam.packageName)) {
            return;
        }

        XposedBridge.log(TAG + ": loaded in " + lpparam.packageName
                + ", process=" + lpparam.processName);

        boolean modernHook = installRemoteResponseHook(lpparam);
        boolean startHook = installStartPendingIntentHook(lpparam);
        boolean legacyHook = installLegacyHook(lpparam);

        XposedBridge.log(TAG + ": hook status modernRemoteResponse=" + modernHook
                + ", remoteViewsStartPendingIntent=" + startHook
                + ", legacyOnClickHandler=" + legacyHook);
    }

    /**
     * Android 12+ RemoteViews click path. Android 17's framework no longer
     * exposes the old OnClickHandler class; it routes clicks through
     * RemoteResponse.handleViewInteraction(View, InteractionHandler).
     */
    private static boolean installRemoteResponseHook(
            final XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> responseClass = XposedHelpers.findClass(
                    "android.widget.RemoteViews$RemoteResponse", lpparam.classLoader);
            Class<?> handlerClass = XposedHelpers.findClass(
                    "android.widget.RemoteViews$InteractionHandler", lpparam.classLoader);

            XposedHelpers.findAndHookMethod(
                    responseClass,
                    "handleViewInteraction",
                    View.class,
                    handlerClass,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            View view = (View) param.args[0];
                            if (view == null) {
                                return;
                            }

                            PendingIntent pendingIntent = null;
                            try {
                                Object value = XposedHelpers.getObjectField(
                                        param.thisObject, "mPendingIntent");
                                if (value instanceof PendingIntent) {
                                    pendingIntent = (PendingIntent) value;
                                }
                            } catch (Throwable error) {
                                XposedBridge.log(TAG
                                        + ": cannot read RemoteResponse.mPendingIntent: "
                                        + error);
                            }

                            if (pendingIntent == null) {
                                // Collection widgets may combine a fill-in Intent with
                                // an ancestor PendingIntent template. The secondary
                                // startPendingIntent hook handles that resolved path.
                                XposedBridge.log(TAG
                                        + ": RemoteResponse click has no direct PendingIntent"
                                        + "; view=" + describeViewPath(view));
                                return;
                            }

                            if (redirectIfPrimarySearch(view, pendingIntent,
                                    "RemoteResponse.handleViewInteraction")) {
                                // This method is void. Suppress the original handler so
                                // the Google App PendingIntent is not launched as well.
                                param.setResult(null);
                            }
                        }
                    });

            XposedBridge.log(TAG
                    + ": installed RemoteViews.RemoteResponse.handleViewInteraction hook");
            return true;
        } catch (Throwable error) {
            XposedBridge.log(TAG
                    + ": modern RemoteResponse hook unavailable: " + error);
            return false;
        }
    }

    /**
     * Secondary Android 12+ path. The framework's default AppWidgetHostView
     * InteractionHandler eventually calls this static method with the resolved
     * PendingIntent, including collection-item templates.
     */
    private static boolean installStartPendingIntentHook(
            final XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> remoteViewsClass = XposedHelpers.findClass(
                    "android.widget.RemoteViews", lpparam.classLoader);

            XposedHelpers.findAndHookMethod(
                    remoteViewsClass,
                    "startPendingIntent",
                    View.class,
                    PendingIntent.class,
                    Pair.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            View view = (View) param.args[0];
                            PendingIntent pendingIntent = (PendingIntent) param.args[1];

                            if (view != null && pendingIntent != null
                                    && redirectIfPrimarySearch(view, pendingIntent,
                                    "RemoteViews.startPendingIntent")) {
                                // startPendingIntent returns boolean.
                                param.setResult(Boolean.TRUE);
                            }
                        }
                    });

            XposedBridge.log(TAG + ": installed RemoteViews.startPendingIntent hook");
            return true;
        } catch (Throwable error) {
            XposedBridge.log(TAG
                    + ": RemoteViews.startPendingIntent hook unavailable: " + error);
            return false;
        }
    }

    /** Compatibility fallback for older Android versions. */
    private static boolean installLegacyHook(
            final XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> clickHandlerClass = XposedHelpers.findClass(
                    "android.widget.RemoteViews$OnClickHandler", lpparam.classLoader);

            XposedHelpers.findAndHookMethod(
                    clickHandlerClass,
                    "onClickHandler",
                    View.class,
                    PendingIntent.class,
                    Intent.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            View view = (View) param.args[0];
                            PendingIntent pendingIntent = (PendingIntent) param.args[1];

                            if (view != null && pendingIntent != null
                                    && redirectIfPrimarySearch(view, pendingIntent,
                                    "RemoteViews.OnClickHandler")) {
                                param.setResult(Boolean.TRUE);
                            }
                        }
                    });

            XposedBridge.log(TAG + ": installed legacy RemoteViews.OnClickHandler hook");
            return true;
        } catch (Throwable error) {
            XposedBridge.log(TAG
                    + ": legacy OnClickHandler not present (normal on Android 17): "
                    + error.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Returns true only after successfully starting the Launcher's native
     * All Apps search. The original PendingIntent is left untouched on failure.
     */
    private static boolean redirectIfPrimarySearch(
            View clickedView, PendingIntent pendingIntent, String hookPoint) {
        final String creatorPackage;
        try {
            creatorPackage = pendingIntent.getCreatorPackage();
        } catch (Throwable error) {
            XposedBridge.log(TAG + ": " + hookPoint
                    + " cannot read PendingIntent creator: " + error);
            return false;
        }

        if (!GOOGLE_APP_PACKAGE.equals(creatorPackage)) {
            return false;
        }

        Context launcherContext = findLauncherHostContext(clickedView);
        if (launcherContext == null) {
            XposedBridge.log(TAG + ": Google PendingIntent found but no Launcher host context"
                    + "; hook=" + hookPoint
                    + "; viewPath=" + describeViewPath(clickedView));
            return false;
        }

        String viewPath = describeViewPath(clickedView);
        XposedBridge.log(TAG + ": Google widget interaction"
                + "; hook=" + hookPoint
                + "; creator=" + creatorPackage
                + "; host=" + launcherContext.getPackageName()
                + "; provider=" + getWidgetProviderPackage(clickedView)
                + "; viewPath=" + viewPath);

        if (!isPrimarySearchTarget(viewPath)) {
            XposedBridge.log(TAG + ": left non-primary Google widget control unchanged");
            return false;
        }

        try {
            Intent searchIntent = new Intent(OPEN_DRAWER_SEARCH_ACTION);
            searchIntent.addCategory(Intent.CATEGORY_HOME);
            searchIntent.setComponent(new ComponentName(
                    LAUNCHER_PACKAGE, LAUNCHER_ACTIVITY));
            searchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

            launcherContext.startActivity(searchIntent);
            XposedBridge.log(TAG
                    + ": redirected primary Google search click to Launcher All Apps search");
            return true;
        } catch (Throwable error) {
            XposedBridge.log(TAG + ": redirect failed; original PendingIntent will run: "
                    + error);
            return false;
        }
    }

    /**
     * RemoteViews child views can carry a provider-side Context. The host view
     * itself carries the Launcher's Context, so use it to start the Activity.
     */
    private static Context findLauncherHostContext(View view) {
        View current = view;
        for (int depth = 0; current != null && depth < 32; depth++) {
            if (current instanceof AppWidgetHostView) {
                Context context = current.getContext();
                if (context != null
                        && LAUNCHER_PACKAGE.equals(context.getPackageName())) {
                    return context;
                }
            }

            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }

        Context viewContext = view.getContext();
        if (viewContext != null
                && LAUNCHER_PACKAGE.equals(viewContext.getPackageName())) {
            return viewContext;
        }

        return null;
    }

    private static String getWidgetProviderPackage(View view) {
        View current = view;
        for (int depth = 0; current != null && depth < 32; depth++) {
            if (current instanceof AppWidgetHostView) {
                try {
                    Object info = XposedHelpers.getObjectField(current, "mInfo");
                    if (info != null) {
                        Object provider = XposedHelpers.getObjectField(info, "provider");
                        if (provider instanceof ComponentName) {
                            return ((ComponentName) provider).getPackageName();
                        }
                    }
                } catch (Throwable ignored) {
                    return "unknown";
                }
                return "unknown";
            }

            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return "not-an-AppWidgetHostView";
    }

    /** Build diagnostics from the clicked view through its widget host. */
    private static String describeViewPath(View view) {
        StringBuilder result = new StringBuilder();
        View current = view;

        for (int depth = 0; current != null && depth < 12; depth++) {
            if (depth > 0) {
                result.append(" <- ");
            }
            result.append(current.getClass().getName());
            result.append("{id=").append(getViewIdName(current));
            result.append(",desc=").append(current.getContentDescription());
            result.append('}');

            if (current instanceof AppWidgetHostView) {
                break;
            }

            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }

        return result.toString();
    }

    private static String getViewIdName(View view) {
        int id = view.getId();
        if (id == View.NO_ID) {
            return "";
        }

        try {
            return view.getResources().getResourceName(id)
                    .toLowerCase(Locale.ROOT);
        } catch (Throwable ignored) {
            try {
                return view.getResources().getResourceEntryName(id)
                        .toLowerCase(Locale.ROOT);
            } catch (Throwable ignoredAgain) {
                return "0x" + Integer.toHexString(id);
            }
        }
    }

    private static boolean isPrimarySearchTarget(String viewPath) {
        String target = viewPath.toLowerCase(Locale.ROOT);

        // Dedicated Google App controls must retain their original behavior.
        String[] excluded = {
                "microphone", "mic_button", "voice", "lens", "camera",
                "assistant", "google_lens", "voice_search", "settings", "menu",
                "translate", "weather", "song", "homework", "finance", "sports"
        };
        for (String token : excluded) {
            if (target.contains(token)) {
                return false;
            }
        }

        return target.contains("search")
                || target.contains("搜索")
                || target.contains("検索")
                || target.contains("qsb")
                || target.contains("query");
    }
}
