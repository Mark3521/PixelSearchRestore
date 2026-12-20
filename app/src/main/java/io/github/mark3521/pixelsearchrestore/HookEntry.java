package io.github.mark3521.pixelsearchrestore;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.view.View;

import java.util.Locale;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Redirects the main Google Search widget area to Pixel Launcher's built-in
 * All Apps search. The hook runs only inside Pixel Launcher.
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

        try {
            /*
             * RemoteViews invokes this handler for clicks in hosted app widgets.
             * Hooking it in the Launcher process lets us replace only the
             * Google App widget's primary search target.
             */
            XposedHelpers.findAndHookMethod(
                    "android.widget.RemoteViews$OnClickHandler",
                    null,
                    "onClickHandler",
                    View.class,
                    PendingIntent.class,
                    Intent.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            final View clickedView = (View) param.args[0];
                            final PendingIntent pendingIntent =
                                    (PendingIntent) param.args[1];

                            if (clickedView == null || pendingIntent == null) {
                                return;
                            }

                            final Context context = clickedView.getContext();
                            if (context == null
                                    || !LAUNCHER_PACKAGE.equals(context.getPackageName())) {
                                return;
                            }

                            final String creatorPackage;
                            try {
                                creatorPackage = pendingIntent.getCreatorPackage();
                            } catch (Throwable error) {
                                XposedBridge.log(TAG + ": cannot read PendingIntent creator: "
                                        + error);
                                return;
                            }

                            if (!GOOGLE_APP_PACKAGE.equals(creatorPackage)) {
                                return;
                            }

                            final String viewIdName = getViewIdName(clickedView);
                            final CharSequence contentDescription =
                                    clickedView.getContentDescription();
                            final String description = contentDescription == null
                                    ? ""
                                    : contentDescription.toString();

                            XposedBridge.log(TAG + ": Google widget click"
                                    + " viewId=" + viewIdName
                                    + " id=0x" + Integer.toHexString(clickedView.getId())
                                    + " class=" + clickedView.getClass().getName()
                                    + " contentDescription=" + description);

                            if (!isPrimarySearchTarget(viewIdName, description)) {
                                return;
                            }

                            try {
                                Intent searchIntent = new Intent(OPEN_DRAWER_SEARCH_ACTION);
                                searchIntent.addCategory(Intent.CATEGORY_HOME);
                                searchIntent.setComponent(new ComponentName(
                                        LAUNCHER_PACKAGE,
                                        LAUNCHER_ACTIVITY));
                                searchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

                                context.startActivity(searchIntent);

                                // Suppress the Google App PendingIntent only after the
                                // Launcher search action has been started successfully.
                                param.setResult(Boolean.TRUE);
                                XposedBridge.log(TAG + ": redirected primary search click"
                                        + " to Launcher All Apps search");
                            } catch (Throwable error) {
                                // Let the original widget PendingIntent run if redirection fails.
                                XposedBridge.log(TAG + ": redirect failed; keeping original action: "
                                        + error);
                            }
                        }
                    });

            XposedBridge.log(TAG + ": RemoteViews.OnClickHandler hook installed");
        } catch (Throwable error) {
            XposedBridge.log(TAG + ": failed to install widget click hook: " + error);
        }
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
                return "";
            }
        }
    }

    private static boolean isPrimarySearchTarget(String viewIdName, String contentDescription) {
        String target = (viewIdName + " " + contentDescription).toLowerCase(Locale.ROOT);

        // Do not redirect dedicated Google App actions.
        String[] excluded = {
                "microphone", "mic_button", "voice", "lens", "camera",
                "assistant", "google_lens", "voice_search", "settings", "menu"
        };
        for (String token : excluded) {
            if (target.contains(token)) {
                return false;
            }
        }

        // Resource IDs are preferred; descriptions cover widgets whose IDs are generic.
        return target.contains("search")
                || target.contains("搜索")
                || target.contains("検索");
    }
}
