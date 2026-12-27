import assert from 'node:assert/strict';
import test from 'node:test';
import { getTodayRows } from '../src/features/protection/today-rows.ts';

const status = { available: true, serviceEnabled: true, protectionEnabled: true, appAvailability: { youtube: 'installed', instagram: 'absent', x: 'installed' } };
const app = { packageName: 'com.example.chess', label: 'Chess' };
const now = new Date(2026, 0, 5, 12).getTime();
const snapshot = (rules) => ({ now, limits: [], intents: [], rolling: [], earn: [], ...rules });

test('lists installed supported apps with every feed, then apps with limits', () => {
  const rows = getTodayRows(status, snapshot({ limits: [{ ...app, minutes: 30, usedMs: 12 * 60_000 }] }));
  assert.deepEqual(rows.map((row) => row.label), ['YouTube', 'X', 'Chess']);
  assert.match(rows[0].feeds, /^Shorts: .+ · Home: .+/);
  assert.match(rows[1].feeds, /^Home: .+ · Videos: .+/);
  assert.match(rows[2].time, /left today$/);
  assert.equal(rows[2].feeds, undefined);
});

test('a reached cap says when the app is available again, over any time left', () => {
  const [row] = getTodayRows({ ...status, appAvailability: { youtube: 'absent', instagram: 'absent', x: 'absent' } }, snapshot({
    limits: [{ ...app, minutes: 30, usedMs: 30 * 60_000 }],
    rolling: [{ ...app, allowanceMinutes: 5, windowMinutes: 60, usedMs: 0, availableAt: 0 }],
  }));
  assert.match(row.time, /^Available tomorrow /);
});

test('shows supported apps before app usage has been read', () => {
  assert.deepEqual(getTodayRows(null, null).map((row) => row.label), ['YouTube', 'Instagram', 'X']);
});

test('a removed app with a saved limit keeps its row but opens the limit, not feed controls', () => {
  const rows = getTodayRows(status, snapshot({ limits: [{ packageName: 'com.instagram.android', label: 'Instagram', minutes: 30, usedMs: 0 }] }));
  const row = rows.find((entry) => entry.label === 'Instagram');
  assert.equal(row.key, undefined);
  assert.equal(row.feeds, undefined);
  assert.match(row.time, /left today$/);
});
