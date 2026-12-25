# Zen Mode

Zen Mode sets local app limits and stop times. The Android app uses Expo,
Jetpack Compose, Room and an Accessibility service. The [Apple preview](apple/README.md)
uses SwiftUI and Screen Time on iPhone and iPad. It needs signed-device tests.

## What it protects

After the user enables Android Accessibility access, the native service can:

- apply daily, rolling-window, or timed-visit rules to launchable Android apps;
- manage YouTube Shorts, Instagram Reels, Home, and Explore, and X Home and
  video feeds. You can also count every foreground screen in X, including
  posts, videos, search and messages.
- close a bundled set of adult websites plus user-added domains in supported
  Android browsers; and
- show an overlay or return to Home when a configured rule is reached.

Feed detection depends on accessibility data exposed by YouTube, Instagram,
and X. Setup observes supported surfaces before feed enforcement starts. If a
surface is unknown or ambiguous, Zen Mode does not enforce that feed rule.
Updates to those apps can change detection behavior.

Website blocking reads only exact, known address-bar nodes in Chrome, Samsung
Internet, Opera, and Firefox. Each browser stays marked as needing a check until
the service observes a valid address-bar signal. Unknown browsers, in-app pages,
and ambiguous or hidden address bars are left alone. This is a focus boundary,
not network-level filtering; a page can begin loading before the browser exposes
its address. If the custom list is damaged, Zen Mode uses the built-in list
and any recoverable copy of the last saved hosts. Sites shows a warning.

Protection is off until you enable it. A personal lock protects against
loosening rules. A parent lock covers every rule change. A time lock opens
on the displayed date.

## Interface

Today shows the next restriction and remaining time for each app. Expand
a row for app limits and feed controls.

- YouTube controls Shorts.
- Instagram controls Reels, Home, and Explore.
- X offers an all-screen timer and a separate video scrolling rule. On upgrade,
  choose **Today → Review the new all-screen X timer → Count all of X**
  to keep the current interval,
  confirmed usage and any active break. Home-only rules stay in place until
  you accept the change.
- Sites controls the adult-site switch, browser readiness, and extra domains.

App limits manages whole-app daily, rolling-window, and timed-visit rules.
Lock manages the settings lock for feeds, websites, and app limits.

For distribution requirements, see [Google Play readiness](docs/google-play-readiness.md)
and the [store listing](docs/store-listing.md).

## Run locally

Install dependencies with the lockfile:

```bash
pnpm install --frozen-lockfile
```

Start the interface preview:

```bash
pnpm run web
```

Build and install the Android native app on an emulator or connected device:

```bash
pnpm run android
```

Then enable Zen Mode in Android Accessibility settings and complete the
in-app setup. `pnpm run phone:mirror` mirrors exactly one ADB-connected Android
device. It uses `scrcpy` when available.

## Check changes

```bash
pnpm run verify      # app checks and Kotlin tests (needs the Android SDK and a JDK)
pnpm run verify:app  # app checks only
```

Run `pnpm run android` after a change to `modules/zen-guard/` or Android app
configuration. Test the affected rule on a real device when accessibility
events or overlays change.

## Preview and release limits

Web export checks routing and the interface. It cannot enforce Android app or
feed limits. Use the separate Xcode project for the Apple preview.

Expo Go cannot include this project's local Android module. Use `pnpm run
android` for native development and testing. The scheduled nightly build to
the Play Internal track is described in [nightly](docs/nightly.md).

## Standalone ARM64 debug preview

This local build requires the Android SDK and a JDK.

```bash
pnpm exec expo prebuild --platform android --no-install
cd android
./gradlew :app:assembleDebug -PreactNativeArchitectures=arm64-v8a
```

The generated debug APK is suitable for local preview only and must not be
uploaded. Release builds fail closed unless external upload-key configuration
is complete. See [Android release signing](docs/android-release-signing.md) for
the verified App Bundle workflow.

## Internal testing releases

Run `pnpm run release:internal` for a changed, committed `origin/main` in the
Zen Mode or Moodinator checkout. The shared release ledger
reserves the next patch version and Android version code, builds locally,
and submits to Google Play Internal testing. Run `release:status` to see
the latest attempt. See [nightly releases](docs/nightly.md) for setup and
the daily limit. Do not upload a separately numbered build outside this flow.
