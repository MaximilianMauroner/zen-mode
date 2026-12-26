import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import test from 'node:test';

const read = (path) => readFileSync(new URL(`../${path}`, import.meta.url), 'utf8');
const NATIVE_SOURCE = 'modules/zen-guard/android/src/main/java/com/maxmauroner/zenguard';
const policy = read('PRIVACY.md').replace(/\s+/g, ' ');
const preferences = read(`${NATIVE_SOURCE}/ZenGuardPreferences.kt`);

const DISCLOSED_BY = {
  x_all_screens: 'feed, app-limit',
  end_screen: 'display choices',
  show_remaining_time: 'display choices',
  consent_version: 'consent',
  protection_enabled: 'protection',
  observation_mode: 'observation',
  instagram_observation_mode: 'observation',
  youtube_home_enabled: 'feed, app-limit',
  instagram_wait_seconds: 'feed, app-limit',
  instagram_reels_minutes: 'feed, app-limit',
  instagram_home_minutes: 'feed, app-limit',
  instagram_explore_blocked: 'feed, app-limit',
  last_event_at: 'detection summaries',
  last_detection_at: 'detection summaries',
  detection_count: 'detection summaries',
  last_detection_reason: 'detection summaries',
  youtube_home_observed: 'detection summaries',
  instagram_last_detection_at: 'detection summaries',
  instagram_detection_count: 'detection summaries',
  instagram_signal_mask: 'detection summaries',
  instagram_last_detection_reason: 'detection summaries',
};

const STORE_DISCLOSED_BY = {
  zen_guard_preferences: 'display choices',
  zen_guard_accessibility_access: 'Accessibility service status',
  zen_guard_adult_sites: 'website rules',
  zen_guard_app_limits: 'daily and rolling usage totals',
  zen_guard_daily_tally: 'stop/continue counts',
  zen_guard_earned_time: 'earned-time balances',
  zen_guard_enforcement_stats: 'intervention counts',
  zen_guard_home_feed_integrity: 'feed usage and lockout timing',
  zen_guard_home_feed_status: 'feed usage and lockout timing',
  zen_guard_intent_apps: 'intent-question',
  zen_guard_rolling_limits: 'rolling timestamp slices',
  zen_rule_backup: 'recovery copy of app rules and removal records',
  x_diagnostics: 'diagnostic recording',
};

test('every guard preferences file is disclosed in PRIVACY.md', () => {
  const sources = Object.fromEntries(readdirSync(new URL(`../${NATIVE_SOURCE}`, import.meta.url))
    .filter((file) => file.endsWith('.kt'))
    .map((file) => [file.slice(0, -3), read(`${NATIVE_SOURCE}/${file}`)]));
  const constant = (owner, name) => sources[owner]?.match(new RegExp(`const val ${name} = "([^"]+)"`))?.[1];
  const files = new Set(Object.entries(sources).flatMap(([owner, source]) =>
    [...source.matchAll(/getSharedPreferences\(\s*([^,)]+)/g)].map(([, argument]) => {
      const name = argument.trim();
      const [, literal] = name.match(/^"([^"]+)"$/) ?? [];
      const [, qualifier, constantName] = name.match(/^(?:(\w+)\.)?([A-Z_]+)$/) ?? [];
      const file = literal ?? (constantName && constant(qualifier ?? owner, constantName));
      assert.ok(file, `${owner}.kt opens preferences with ${name}. Use a string literal or a const val so this inventory can read the file name.`);
      return file;
    })));
  assert.ok(files.size >= 10, 'Expected the guard preferences files.');
  const undisclosed = [...files].filter((file) => !STORE_DISCLOSED_BY[file]);
  assert.deepEqual(
    undisclosed,
    [],
    'Describe what each new preferences file stores under "Information stored on the device" in PRIVACY.md, then map it here.',
  );
  for (const [file, phrase] of Object.entries(STORE_DISCLOSED_BY)) {
    assert.ok(policy.includes(phrase), `PRIVACY.md must still say "${phrase}" to disclose ${file}.`);
  }
});

test('every stored guard preference is disclosed in PRIVACY.md', () => {
  const stored = [...preferences.matchAll(/const val KEY_\w+ = "([^"]+)"/g)].map(([, key]) => key);
  assert.ok(stored.length >= 20, 'Expected the ZenGuardPreferences keys.');
  const undisclosed = stored.filter((key) => !DISCLOSED_BY[key]);
  assert.deepEqual(
    undisclosed,
    [],
    'Describe each new stored setting under "Information stored on the device" in PRIVACY.md, then map its key here.',
  );
  for (const [key, phrase] of Object.entries(DISCLOSED_BY)) {
    assert.ok(policy.includes(phrase), `PRIVACY.md must still say "${phrase}" to disclose ${key}.`);
  }
});

const ACCESS_DISCLOSED_BY = {
  'android.permission.BIND_ACCESSIBILITY_SERVICE': 'Accessibility service',
  'android.permission.BIND_NOTIFICATION_LISTENER_SERVICE': 'Notification access',
};

test('every Android access the guard can be granted is disclosed in PRIVACY.md', () => {
  const manifest = read('modules/zen-guard/android/src/main/AndroidManifest.xml');
  const accesses = [...manifest.matchAll(/android:permission="([^"]+)"/g)].map(([, permission]) => permission);
  assert.ok(accesses.length >= 2, 'Expected the guard service permissions.');
  for (const access of accesses) {
    const phrase = ACCESS_DISCLOSED_BY[access];
    assert.ok(phrase, `Describe what ${access} lets Zen Mode read in PRIVACY.md, then map it here.`);
    assert.ok(policy.includes(phrase), `PRIVACY.md must say "${phrase}" to disclose ${access}.`);
  }
});

test('a PRIVACY.md claim that reports leave the device "only" one way names every way they leave', () => {
  const screen = read('src/app/report.tsx');
  const paths = [
    [/\bsendReport\b/, /Send report/],
    [/shareDiagnostics\(\s*formatReport/, /share/i],
  ].filter(([code]) => code.test(screen));
  const claims = policy.split(/(?<=\.)\s/).filter((sentence) => /\breports?\b|\bideas?\b/i.test(sentence) && /leaves? the device only/i.test(sentence));
  for (const claim of claims) {
    for (const [, phrase] of paths) {
      assert.match(claim, phrase, `"${claim}" omits a way reports leave the device. Name every path in src/app/report.tsx, or drop "only".`);
    }
  }
});
