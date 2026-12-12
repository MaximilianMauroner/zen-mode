# Zen Mode for iPhone and iPad

Open [ZenMode.xcodeproj](ZenMode.xcodeproj) and choose the ZenMode scheme.
The minimum deployment target is iOS 17.4. This is a feasibility build.
The simulator can show setup. Enforcement requires a supported device
and a signed build.

## Signing and device checks

1. Set the same Apple development team on the app and each extension.
   Register the App Group `group.com.lab4code.zenmode` for all five targets.
2. Enable Family Controls for the app, Monitor, ShieldAction and
   ShieldConfiguration. Request [distribution access](https://developer.apple.com/documentation/familycontrols/requesting-the-family-controls-entitlement)
   for each of those bundle IDs. Confirm the entitlements in the signed
   products before distribution.
3. Allow individual Screen Time access. Select individual apps in the
   system picker. The app stores opaque tokens locally. A parent can set
   a passcode for edits, but individual authorization allows revocation.
4. Save a cap and visit limits. Verify the app is shielded. Start one-,
   five- and fifteen-minute visits, leave Zen Mode and measure when the
   shield returns. Repeat after terminating Zen Mode, switching apps,
   locking the screen, rebooting and revoking access. Repeat on iPad.
5. On iOS 26.5 or later the shield can open Zen Mode. On earlier versions,
   close the shield and open Zen Mode yourself. Verify a daily threshold
   takes precedence over a longer visit and that a duplicate callback
   cannot end a newer visit.
6. For Safari, select the Shorts option, enable the extension in Safari
   and reload m.youtube.com. Check that disabling the option and reloading
   restores Shorts. No native-app feed controls run on Apple devices.

A daily monitor includes prior usage. Each visit uses a separate one-shot
monitor whose interval starts at the selected stop and lasts 16 minutes.
The stop depends on a system callback. A successful build does not verify
callback delivery or lateness. Exact usage remaining is unavailable in this
preview. Keep distribution gated until device results establish supported
stop times and failure handling.

## Local checks

Run these commands from the repository root on a Mac with Xcode 26.5 or newer.

```sh
pnpm run test:apple
xcodebuild -project apple/ZenMode.xcodeproj -scheme ZenMode -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build
```
