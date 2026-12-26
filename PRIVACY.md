# Zen Mode privacy policy

Effective date: December 4, 2026

Zen Mode is provided by Maximilian Mauroner (Lab4Code), Italy. This policy
explains how the Android app processes information. Questions or privacy
requests can be sent to [support@lab4code.com](mailto:support@lab4code.com).

## Scope

Zen Mode lets people aged 13 and older create screen-time, feed, app, and
website rules on their own Android device. It does not require or provide a Zen
Mode account. It has no advertising and does not sell personal information.

Zen Mode uses an Android Accessibility service only after the user accepts the
in-app disclosure and enables the service in Android Settings. Android always
allows the user to return to Accessibility Settings and disable the service.

## Information processed on the device

When the Accessibility service and protection are enabled, Zen Mode processes
the following information locally:

- accessibility screen data exposed by YouTube, Instagram, and X, including
  view identifiers, selected state, and limited visible text or descriptions,
  to recognize supported feed surfaces;
- the current address exposed by exact, known address-bar fields in supported
  browsers while website blocking is enabled, to compare its hostname with
  local website rules;
- foreground-app events and app identifiers to apply user-selected whole-app
  limits;
- the list of launchable apps, including package names and labels, while the
  user chooses an app for a rule;
- if the user grants optional Android Notification access, information about
  the media playing in YouTube and other enforced apps, to support Watch 1
  video and to pause or stop playback when Zen Mode exits an app. Android can
  share all notifications with Zen Mode, but Zen Mode uses only media playback
  information and does not save or send it; and
- the rules and local state described below.

Zen Mode does not take screenshots, record typing, inspect browser page
content, or save accessibility screen text, visited addresses, or the complete
launchable-app list. Accessibility screen data, browser addresses, and the app
inventory are not sent to Lab4Code or another server.

## Information stored on the device

Zen Mode stores the following in Android app-private storage:

- feed, app-limit, timed-visit, rolling-window, earned-time, intent-question,
  and website rules;
- selected app package names and user-added blocked hostnames;
- consent, setup, protection, observation, browser-readiness, and settings-lock
  state;
- Accessibility service status, such as when the service was last enabled,
  disabled, or running;
- display choices such as the end screen and the remaining-time countdown;
- daily and rolling usage totals, earned-time balances, feed usage and lockout
  timing, stop/continue counts, visit end times, downtime between visits, and
  rolling timestamp slices;
- intervention counts by category, with the last action and its time; and
- privacy-reduced detection summaries such as timestamps, counters, fixed
  surface/reason values, and observed-signal flags.

Expo SecureStore holds the lock, setup completion and the latest
setup draft. The draft excludes passcodes. The lock records whether a
parent controls edits, a time limit or salted passcode verifier, and failed
attempts. Android keeps edited app rules and their revisions in a private
Room database. SharedPreferences holds a recovery copy of app rules and
removal records, older rules, confirmed usage,
boot identifiers, visit deadlines and other guard state. Active enforcement
also uses memory while the Accessibility service runs.

On iPhone and iPad, the native preview stores opaque Screen Time app
tokens, rules, deadlines, lock references and the Safari preference in a
local App Group. The Keychain holds passcode verifiers and retry counters.
The optional Safari extension checks the Shorts preference when loading
m.youtube.com. It runs only on that site and does not send page contents
to Zen Mode.

## Optional recordings and reports

Test builds of Zen Mode, such as Google Play internal testing builds, let users
start a diagnostic recording for a duration they choose. Store builds do not
offer diagnostic recordings. A recording holds up to 800 local events,
including guard actions, service status, timing, supported app categories,
known screen markers, and some rule settings and usage state. It does not
record screen text, messages, visited addresses, or screenshots. The user can
stop, review, share, or delete the recording. A new recording replaces the
previous one.

Users can write a problem report or idea. The report contains:

- whether it is a problem or an idea;
- the text the user types, and the optional steps or reasons they add;
- an email address, only if the user enters one for a reply; and
- the Zen Mode version and build number, and the operating system name and
  version (for example, Android 15).

Release builds send reports to the Lab4Code reports inbox at
tools.mauroner.net when the user taps Send report. Lab4Code uses those reports to
fix problems, consider ideas, and reply when an email is given. Requests to
delete a report can be sent to support@lab4code.com.

In a test build, the user can also share a problem report with a diagnostic
recording. The user chooses the destination in the Android share sheet. The
receiving app or service handles the shared data under its own privacy policy.

## Use and sharing

Zen Mode uses locally processed information to recognize supported surfaces,
apply the user's rules, show usage and protection status, complete setup, and
enforce the settings lock. Diagnostic data leaves the device only when the
user chooses to share it with another app. Zen Mode does not include analytics
or advertising.

## Retention and deletion

Rules and configuration remain until the user changes them, clears Zen Mode's
storage, or uninstalls the app. More specific behavior is:

- daily usage and stop/continue counts apply only to the recorded local day.
  The two most recent daily usage records let the app restore a local day's
  total if a time zone change moves the clock back across midnight.
- rolling usage slices are pruned as they leave the configured rolling window
  and are capped by the app. Inactive rules can retain their last slices,
  balances and visit end times until overwritten or app data is cleared.
  A removal record prevents reactivating a previous rule on upgrade.
- removing a daily-limit rule does not currently remove that app's saved usage
  field, although it no longer enforces without a rule;
- detection summaries and other settings remain until overwritten, app storage
  is cleared, or the app is uninstalled; and
- diagnostic recordings remain until the user deletes them, starts a new
  recording, clears app storage, or uninstalls the app. Cached export files can
  remain until the user deletes the recording, Android clears the cache, app
  storage is cleared, or the app is uninstalled. Shared copies are controlled
  by the receiving app or service.

Zen Mode does not currently have a single in-app erase button. Android's
**Clear storage** control or uninstalling Zen Mode removes its app-private
data. The app opts out of Android cloud backup. Device-to-device transfer
behavior can still depend on Android and the device manufacturer.

## User choices

Users can leave consent unchecked, pause protection, change or remove rules
subject to an active settings lock, disable the Accessibility service at any
time in Android Settings, revoke Notification access in Android Settings, clear
app storage, or uninstall Zen Mode. Disabling
the Accessibility service stops accessibility processing and enforcement while
saved local rules remain until deleted.

## Security

Zen Mode limits its processing to the functionality described above and stores
guard state in Android app-private storage. No method of storage is guaranteed
to be perfectly secure. Users should keep Android and their device security
updates current.

## Children

Zen Mode is intended for people aged 13 and older and is not directed to
children under 13. The app does not create user profiles or knowingly collect
personal information from children through an app-owned service. A parent or
guardian who has a concern can contact support@lab4code.com.

## Changes and contact

Material changes will be reflected in this public document with a new effective
date. For privacy questions, deletion requests concerning direct support
communications, or other requests, contact:

Maximilian Mauroner (Lab4Code)<br>
Italy<br>
[support@lab4code.com](mailto:support@lab4code.com)
