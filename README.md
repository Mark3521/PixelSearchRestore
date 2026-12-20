# Pixel Search Restore

An LSPosed module for Pixel Launcher that restores the classic bottom search-box behavior: tapping the main search area opens Pixel Launcher's own All Apps search instead of launching Google App search.

## Status

**Experimental initial implementation** for:
- Android API 37
- Pixel Launcher package: `com.google.android.apps.nexuslauncher`
- Google App package: `com.google.android.googlequicksearchbox`
- Pixel Launcher build observed during development: versionCode `907`

The action used to open Launcher search was verified on the target device:

```sh
am start -W \
  -a launcher.intent_action_all_apps_toggle \
  -c android.intent.category.HOME \
  -n com.google.android.apps.nexuslauncher/.NexusLauncherActivity
```

The module hooks Android's `RemoteViews.OnClickHandler` in the Launcher process. It only considers PendingIntents created by Google App and only redirects views whose resource ID or content description looks like the primary search control. Voice, microphone, Lens, camera, assistant and other controls are excluded.

Because Google can change the widget's internal view IDs, the hook logs matching Google-widget clicks to the Xposed log. If the search box is not redirected, share the log so the view-ID predicate can be adjusted for the installed Google App / Launcher versions.

## Install

1. Build or download `app-debug.apk` from the **Build APK** GitHub Actions artifact.
2. Install the APK.
3. In LSPosed, enable **Pixel Search Restore** and select scope:
   `com.google.android.apps.nexuslauncher`
4. Force-stop Pixel Launcher or reboot the device.
5. Tap the main search area of the bottom Google search widget.

No Google App components are disabled or modified. The other widget buttons should continue to use their original actions.

## Diagnostics

Filter the LSPosed log for:

```
PixelSearchRestore
```

The first test build logs the resource ID, content description, view class and PendingIntent creator package for clicks originating from Google App's widget. Do not share logs containing unrelated personal information.

## Build

GitHub Actions runs on pushes to `main` and manual dispatch. It builds a debug-signed APK and uploads it as the `PixelSearchRestore-debug-apk` artifact.

Local build:

```sh
gradle assembleDebug
```

Output:

```
app/build/outputs/apk/debug/app-debug.apk
```

## Compatibility notes

- This is a legacy Xposed API module (`de.robv.android.xposed:api:82`) for broad LSPosed compatibility.
- It targets the Launcher process only; do not add Google App to LSPosed scope.
- The widget click hook is deliberately conservative. A mismatched resource ID will be logged but not redirected, rather than redirecting microphone or Lens actions accidentally.
