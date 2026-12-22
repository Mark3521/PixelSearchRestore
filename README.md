# Pixel Search Restore

An LSPosed module for Pixel Launcher that restores the classic bottom search-box behavior: tapping the primary Google search area opens Pixel Launcher's own All Apps search instead of Google App search.

## Target device

The first device tested is a Pixel 9 Pro on Android 17 DEV / API 37, with Pixel Launcher versionCode 907.

Packages:
- Launcher: `com.google.android.apps.nexuslauncher`
- Google App: `com.google.android.googlequicksearchbox`

The native Launcher action was verified on-device:

```sh
am start -W \
  -a launcher.intent_action_all_apps_toggle \
  -c android.intent.category.HOME \
  -n com.google.android.apps.nexuslauncher/.NexusLauncherActivity
```

## Implementation

The module uses the modern **libxposed API 102**.

- Entry point: `META-INF/xposed/java_init.list`
- Module metadata: `META-INF/xposed/module.prop`
- Recommended scope: `META-INF/xposed/scope.list`
- Hook lifecycle: `XposedModule.onPackageReady()`
- Hook engine: the libxposed interceptor-chain API

Android 17 uses the `RemoteViews.RemoteResponse` / `RemoteViews.InteractionHandler` click path. The module hooks `RemoteResponse.handleViewInteraction(View, InteractionHandler)` and the default `RemoteViews.startPendingIntent(...)` path. A legacy `RemoteViews.OnClickHandler` hook remains as a fallback for older Android releases.

The hook:
- Runs only in the Pixel Launcher process.
- Redirects only PendingIntents created by Google App.
- Walks up to the `AppWidgetHostView` to obtain the Launcher's host Context. RemoteViews child views may carry a provider-side Context, so using the clicked view's Context directly is unreliable.
- Checks the clicked view and its ancestor path for search identifiers.
- Excludes microphone, voice, Lens, camera, assistant, settings, menu, Translate, weather and other shortcut controls.
- Logs the widget provider and view hierarchy to LSPosed for further matching if Google changes resource IDs.

The hook does not disable or modify Google App components. When it cannot positively identify the primary search control, it leaves the original click untouched.

## Install

1. Download the APK from the **Build APK** GitHub Actions artifact, or from Releases.
2. Install the APK.
3. In LSPosed, enable **Pixel Search Restore** and select:
   `com.google.android.apps.nexuslauncher`
4. Force-stop Pixel Launcher or reboot the device.
5. Tap the primary search area of the bottom Google search widget.

The module requires a framework implementing **libxposed API 102**.

## Diagnostics

Filter LSPosed logs for:

```
PixelSearchRestore
```

Useful messages:
- `Loaded in process=...`: confirms modern module entry loading and framework API version.
- `Hook status modernRemoteResponse=...`: confirms which framework hook installed.
- `Google widget interaction`: includes PendingIntent creator, widget provider and clicked view/ancestor path.
- `Redirected primary Google search click...`: confirms that the original action was replaced.

Share the diagnostics after tapping the search area if it still opens Google App. Remove unrelated private log entries before sharing.

## Build

GitHub Actions runs on pushes to `main` and manual dispatch. It builds a debug APK and uploads it as an artifact. Version tags beginning with `v` trigger a signed Release build.

Local build:

```sh
gradle assembleDebug
```

Output:

```
app/build/outputs/apk/debug/app-debug.apk
```

## Compatibility

- Uses libxposed API 102.0.0.
- Minimum framework API: 102.
- Scope list recommends Pixel Launcher; `staticScope=false` leaves scope management to LSPosed.
- Google may change widget view IDs, descriptions or click routing in future updates; diagnostic logs are used to adjust the target predicate safely.
