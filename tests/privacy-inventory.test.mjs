import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const read = (path) => readFileSync(new URL(`../${path}`, import.meta.url), 'utf8');
const policy = read('PRIVACY.md').replace(/\s+/g, ' ');
const preferences = read('modules/zen-guard/android/src/main/java/com/maxmauroner/zenguard/ZenGuardPreferences.kt');

// Each stored guard preference maps to the PRIVACY.md phrase that discloses it.
const DISCLOSED_BY = {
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
