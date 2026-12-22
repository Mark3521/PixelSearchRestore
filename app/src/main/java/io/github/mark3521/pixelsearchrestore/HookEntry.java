package io.github.mark3521.pixelsearchrestore;

import android.app.PendingIntent;
import android.appwidget.AppWidgetHostView;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import android.util.Pair;
import android.view.View;
import android.view.ViewParent;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;

/**
 * Restores the classic Pixel Launcher bottom-search behavior by redirecting
 * the Google Search widget's primary search click to Launcher All Apps search.
 *
 * Uses the modern libxposed API. Android 17/API 37 routes RemoteViews clicks
 * through RemoteResponse + InteractionHandler; older paths remain fallbacks.
 */
public final class HookEntry extends XposedModule {
    private static final String TAG = "PixelSearchRestore";
    private static final String LAUNCHER_PACKAGE = "com.google.android.apps.nexuslauncher";
    private static final String GOOGLE_APP_PACKAGE = "com.google.android.googlequicksearchbox";
    private static final String LAUNCHER_ACTIVITY =
            "com.google.android.apps.nexuslauncher.NexusLauncherActivity";
    private static final String OPEN_DRAWER_SEARCH_ACTION =
            "launcher.intent_action_all_apps_toggle";

    private boolean hooksInstalled;

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        log(Log.INFO, TAG, "Loaded in process=" + param.getProcessName()
                + "; framework=" + getFrameworkName()
                + " " + getFrameworkVersion()
                + "; API=" + getApiVersion());
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!LAUNCHER_PACKAGE.equals(param.getPackageName())) {
            return;
        }
        if (hooksInstalled) {
            return;
        }
        hooksInstalled = true;

        ClassLoader classLoader = param.getClassLoader();
        log(Log.INFO, TAG, "Installing hooks in " + param.getPackageName());

        boolean modernHook = installRemoteResponseHook(classLoader);
        boolean startHook = installStartPendingIntentHook(classLoader);
        boolean legacyHook = installLegacyHook(classLoader);

        log(Log.INFO, TAG, "Hook status modernRemoteResponse=" + modernHook
                + ", remoteViewsStartPendingIntent=" + startHook
                + ", legacyOnClickHandler=" + legacyHook);
    }

    private boolean installRemoteResponseHook(ClassLoader classLoader) {
        try {
            Class<?> responseClass = classLoader.loadClass(
                    "android.widget.RemoteViews$RemoteResponse");
            Class<?> handlerClass = classLoader.loadClass(
                    "android.widget.RemoteViews$InteractionHandler");
            Method method = responseClass.getDeclaredMethod(
                    "handleViewInteraction", View.class, handlerClass);
            method.setAccessible(true);

            hook(method).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                View view = (View) chain.getArg(0);
                if (view == null) {
                    return chain.proceed();
                }

                PendingIntent pendingIntent = getPendingIntent(chain.getThisObject());
                if (pendingIntent == null) {
                    log(Log.DEBUG, TAG, "RemoteResponse click has no direct PendingIntent"
                            + "; view=" + describeViewPath(view));
                    return chain.proceed();
                }

                if (redirectIfPrimarySearch(view, pendingIntent,
                        "RemoteResponse.handleViewInteraction")) {
                    // The original method is void; do not invoke the Google App action.
                    return null;
                }
                return chain.proceed();
            });

            log(Log.INFO, TAG,
                    "Installed RemoteViews.RemoteResponse.handleViewInteraction");
            return true;
        } catch (Throwable error) {
            log(Log.WARN, TAG, "Modern RemoteResponse hook unavailable", error);
            return false;
        }
    }

    private boolean installStartPendingIntentHook(ClassLoader classLoader) {
        try {
            Class<?> remoteViewsClass = classLoader.loadClass("android.widget.RemoteViews");
            Method method = remoteViewsClass.getDeclaredMethod(
                    "startPendingIntent", View.class, PendingIntent.class, Pair.class);
            method.setAccessible(true);

            hook(method).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                View view = (View) chain.getArg(0);
                PendingIntent pendingIntent = (PendingIntent) chain.getArg(1);
                if (view != null && pendingIntent != null
                        && redirectIfPrimarySearch(view, pendingIntent,
                        "RemoteViews.startPendingIntent")) {
                    return Boolean.TRUE;
                }
                return chain.proceed();
            });

            log(Log.INFO, TAG, "Installed RemoteViews.startPendingIntent");
            return true;
        } catch (Throwable error) {
            log(Log.WARN, TAG, "RemoteViews.startPendingIntent hook unavailable", error);
            return false;
        }
    }

    private boolean installLegacyHook(ClassLoader classLoader) {
        try {
            Class<?> clickHandlerClass = classLoader.loadClass(
                    "android.widget.RemoteViews$OnClickHandler");
            Method method = clickHandlerClass.getDeclaredMethod(
                    "onClickHandler", View.class, PendingIntent.class, Intent.class);
            method.setAccessible(true);

            hook(method).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                View view = (View) chain.getArg(0);
                PendingIntent pendingIntent = (PendingIntent) chain.getArg(1);
                if (view != null && pendingIntent != null
                        && redirectIfPrimarySearch(view, pendingIntent,
                        "RemoteViews.OnClickHandler")) {
                    return Boolean.TRUE;
                }
                return chain.proceed();
            });

            log(Log.INFO, TAG, "Installed legacy RemoteViews.OnClickHandler");
            return true;
        } catch (Throwable error) {
            log(Log.DEBUG, TAG, "Legacy OnClickHandler unavailable (expected on Android 17)",
                    error);
            return false;
        }
    }

    private PendingIntent getPendingIntent(Object remoteResponse) {
        if (remoteResponse == null) {
            return null;
        }
        try {
            Field field = findField(remoteResponse.getClass(), "mPendingIntent");
            if (field == null) {
                return null;
            }
            field.setAccessible(true);
            Object value = field.get(remoteResponse);
            return value instanceof PendingIntent ? (PendingIntent) value : null;
        } catch (Throwable error) {
            log(Log.WARN, TAG, "Cannot read RemoteResponse.mPendingIntent", error);
            return null;
        }
    }

    /**
     * Returns true only after successfully starting the Launcher's native
     * All Apps search. The original PendingIntent is left untouched on failure.
     */
    private boolean redirectIfPrimarySearch(
            View clickedView, PendingIntent pendingIntent, String hookPoint) {
        final String creatorPackage;
        try {
            creatorPackage = pendingIntent.getCreatorPackage();
        } catch (Throwable error) {
            log(Log.WARN, TAG, hookPoint + " cannot read PendingIntent creator", error);
            return false;
        }

        if (!GOOGLE_APP_PACKAGE.equals(creatorPackage)) {
            return false;
        }

        Context launcherContext = findLauncherHostContext(clickedView);
        if (launcherContext == null) {
            log(Log.WARN, TAG, "Google PendingIntent found but no Launcher host context"
                    + "; hook=" + hookPoint
                    + "; viewPath=" + describeViewPath(clickedView));
            return false;
        }

        String viewPath = describeViewPath(clickedView);
        log(Log.INFO, TAG, "Google widget interaction"
                + "; hook=" + hookPoint
                + "; creator=" + creatorPackage
                + "; host=" + launcherContext.getPackageName()
                + "; provider=" + getWidgetProviderPackage(clickedView)
                + "; viewPath=" + viewPath);

        if (!isPrimarySearchTarget(viewPath)) {
            log(Log.DEBUG, TAG, "Left non-primary Google widget control unchanged");
            return false;
        }

        try {
            Intent searchIntent = new Intent(OPEN_DRAWER_SEARCH_ACTION);
            searchIntent.addCategory(Intent.CATEGORY_HOME);
            searchIntent.setComponent(new ComponentName(
                    LAUNCHER_PACKAGE, LAUNCHER_ACTIVITY));
            searchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

            launcherContext.startActivity(searchIntent);
            log(Log.INFO, TAG,
                    "Redirected primary Google search click to Launcher All Apps search");
            return true;
        } catch (Throwable error) {
            log(Log.ERROR, TAG, "Redirect failed; original PendingIntent will run", error);
            return false;
        }
    }

    /**
     * RemoteViews child views can carry a provider-side Context. The host view
     * itself carries the Launcher's Context, so use it to start the Activity.
     */
    private Context findLauncherHostContext(View view) {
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

    private String getWidgetProviderPackage(View view) {
        View current = view;
        for (int depth = 0; current != null && depth < 32; depth++) {
            if (current instanceof AppWidgetHostView) {
                try {
                    Field infoField = findField(current.getClass(), "mInfo");
                    if (infoField != null) {
                        infoField.setAccessible(true);
                        Object info = infoField.get(current);
                        Field providerField = info == null
                                ? null : findField(info.getClass(), "provider");
                        if (providerField != null) {
                            providerField.setAccessible(true);
                            Object provider = providerField.get(info);
                            if (provider instanceof ComponentName) {
                                return ((ComponentName) provider).getPackageName();
                            }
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

    private String describeViewPath(View view) {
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

    private String getViewIdName(View view) {
        int id = view.getId();
        if (id == View.NO_ID) {
            return "";
        }

        try {
            return view.getResources().getResourceName(id).toLowerCase(Locale.ROOT);
        } catch (Throwable ignored) {
            try {
                return view.getResources().getResourceEntryName(id)
                        .toLowerCase(Locale.ROOT);
            } catch (Throwable ignoredAgain) {
                return "0x" + Integer.toHexString(id);
            }
        }
    }

    private boolean isPrimarySearchTarget(String viewPath) {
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

    private static Field findField(Class<?> type, String name) {
        for (Class<?> current = type;
             current != null && current != Object.class;
             current = current.getSuperclass()) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                // Continue through the class hierarchy.
            }
        }
        return null;
    }
}
