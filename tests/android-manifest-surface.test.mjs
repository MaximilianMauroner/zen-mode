import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const read = (path) => readFileSync(new URL(`../${path}`, import.meta.url), 'utf8');
const manifest = read('modules/zen-guard/android/src/main/AndroidManifest.xml');
const serviceConfig = read('modules/zen-guard/android/src/main/res/xml/zen_guard_accessibility_service.xml');
const appConfig = JSON.parse(read('app.json'));

const REVIEW = 'This widens what Zen Mode can see or do on Android. Review the manifest change, then update the allowlist in tests/android-manifest-surface.test.mjs in the same change.';

const attribute = (source, name) => source.match(new RegExp(`android:${name}="([^"]*)"`))?.[1];
const sorted = (values) => [...values].sort();

test('package visibility is limited to the supported apps, browsers, launcher apps, and Settings', () => {
  const queries = manifest.match(/<queries>([\s\S]*?)<\/queries>/)?.[1] ?? '';
  const packages = [...queries.matchAll(/<package android:name="([^"]+)"/g)].map(([, name]) => name);
  const intents = [...queries.matchAll(/<intent>([\s\S]*?)<\/intent>/g)].map(([, body]) =>
    [...body.matchAll(/android:name="([^"]+)"/g)].map(([, name]) => name).join(' + '),
  );
  assert.deepEqual(sorted(packages), sorted([
    'com.google.android.youtube', 'com.instagram.android', 'com.twitter.android',
    'com.android.chrome', 'com.sec.android.app.sbrowser', 'com.opera.browser', 'org.mozilla.firefox',
  ]), REVIEW);
  assert.deepEqual(sorted(intents), sorted([
    'android.intent.action.MAIN + android.intent.category.LAUNCHER',
    'android.settings.SETTINGS',
    'android.settings.ACCESSIBILITY_SETTINGS',
    'android.settings.ACCESSIBILITY_DETAILS_SETTINGS',
  ]), REVIEW);
  assert.doesNotMatch(manifest, /<uses-permission/, REVIEW);
});

test('the module declares only the accessibility service, the notification listener, and the diagnostics file provider', () => {
  const components = [...manifest.matchAll(/<(service|provider|activity|receiver)\b([^>]*)>/g)]
    .map(([, kind, tag]) => `${kind} ${attribute(tag, 'name')} ${attribute(tag, 'permission') ?? ''}`.trim());
  assert.deepEqual(sorted(components), sorted([
    'service com.maxmauroner.zenguard.YouTubeNotificationAccess android.permission.BIND_NOTIFICATION_LISTENER_SERVICE',
    'service com.maxmauroner.zenguard.ZenGuardAccessibilityService android.permission.BIND_ACCESSIBILITY_SERVICE',
    'provider androidx.core.content.FileProvider',
  ]), REVIEW);
});

test('the accessibility service reads windows but cannot take screenshots, perform gestures, or filter keys', () => {
  assert.deepEqual(
    {
      events: sorted(attribute(serviceConfig, 'accessibilityEventTypes').split('|')),
      flags: sorted(attribute(serviceConfig, 'accessibilityFlags').split('|')),
      windows: attribute(serviceConfig, 'canRetrieveWindowContent'),
      screenshots: attribute(serviceConfig, 'canTakeScreenshot'),
      gestures: attribute(serviceConfig, 'canPerformGestures'),
      keys: attribute(serviceConfig, 'canRequestFilterKeyEvents'),
      touch: attribute(serviceConfig, 'canRequestTouchExplorationMode'),
    },
    {
      events: sorted(['typeWindowStateChanged', 'typeWindowsChanged', 'typeWindowContentChanged', 'typeViewClicked', 'typeViewScrolled']),
      flags: sorted(['flagReportViewIds', 'flagRetrieveInteractiveWindows']),
      windows: 'true',
      screenshots: undefined,
      gestures: undefined,
      keys: undefined,
      touch: undefined,
    },
    REVIEW,
  );
});

test('the app blocks overlay and storage permissions that libraries could merge in', () => {
  assert.deepEqual(sorted(appConfig.expo.android.blockedPermissions), sorted([
    'android.permission.SYSTEM_ALERT_WINDOW',
    'android.permission.READ_EXTERNAL_STORAGE',
    'android.permission.WRITE_EXTERNAL_STORAGE',
  ]), REVIEW);
  assert.equal(appConfig.expo.android.permissions, undefined, REVIEW);
});
