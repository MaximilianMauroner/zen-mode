import assert from 'node:assert/strict';
import test from 'node:test';
import { getHomeFeedTimeLabel } from '../src/features/protection/home-feed-time.ts';

const active = {
  available: true,
  serviceEnabled: true,
  protectionEnabled: true,
  instagramObservationMode: false,
  instagramHomeMinutes: 5,
  instagramHomeUsedMs: 125_000,
  instagramHomeBreakRemainingMs: 0,
  xObservationMode: false,
  xHomeEnabled: true,
  // The Home surface has been observed, which is what lets its rule run.
  xSignalMask: 1,
  xHomeMinutes: 5,
  xHomeUsedMs: 241_000,
  xHomeBreakRemainingMs: 0,
  appAvailability: { youtube: 'installed', instagram: 'installed', x: 'installed' },
};

test('shows remaining Home-feed time from native usage', () => {
  assert.equal(getHomeFeedTimeLabel(active, 'instagram'), '3m left');
  assert.equal(getHomeFeedTimeLabel(active, 'x'), '1m left');
});

test('shows when a Home-feed break ends', () => {
  assert.equal(getHomeFeedTimeLabel({ ...active, instagramHomeBreakRemainingMs: 2_520_000 }, 'instagram'), 'Available again in 42m');
});

test('a native expired-break snapshot presents the full next visit', () => {
  assert.equal(getHomeFeedTimeLabel({ ...active, xHomeUsedMs: 0, xHomeBreakRemainingMs: 0 }, 'x'), '5m left');
});

test('an unobserved X interval does not claim a confident countdown', () => {
  assert.equal(getHomeFeedTimeLabel({ ...active, xHomeUsedMs: 0, xHomeUsageState: 'unknown' }, 'x'), 'Time unavailable');
});

test('a Home-only X timer keeps the last confirmed time after leaving Home', () => {
  assert.equal(getHomeFeedTimeLabel({ ...active, xHomeUsageState: 'unknown' }, 'x'), 'Last confirmed 0:59 left');
});

test('an unavailable Instagram interval does not claim a confident countdown', () => {
  assert.equal(getHomeFeedTimeLabel({ ...active, instagramHomeUsageState: 'unknown' }, 'instagram'), 'Time unavailable');
});

test('never presents runtime time for a rule that is not running', () => {
  assert.equal(getHomeFeedTimeLabel({ ...active, protectionEnabled: false }, 'instagram'), null);
  assert.equal(getHomeFeedTimeLabel({ ...active, xHomeEnabled: false }, 'x'), null);
  assert.equal(getHomeFeedTimeLabel({ ...active, instagramObservationMode: true }, 'instagram'), null);
});

test('an X Home rule waiting for its own signal reports no allowance yet', () => {
  // Switched on, but the service has never seen the Home timeline, so nothing
  // is being counted and there is no time to show.
  assert.equal(getHomeFeedTimeLabel({ ...active, xSignalMask: 0 }, 'x'), null);
  // The video signal alone does not start the Home rule.
  assert.equal(getHomeFeedTimeLabel({ ...active, xSignalMask: 2 }, 'x'), null);
});

test('all-screen X timing is independent of video setup and keeps the last known seconds', () => {
  const x = { ...active, xObservationMode: true, xSignalMask: 0, allOfX: true };
  assert.equal(getHomeFeedTimeLabel(x, 'x'), '0:59 until an hour off');
  assert.equal(getHomeFeedTimeLabel({ ...x, xHomeUsageState: 'unknown' }, 'x'), 'Last confirmed 0:59 left');
  assert.equal(getHomeFeedTimeLabel({ ...x, xHomeBreakRemainingMs: 3600000 }, 'x'), 'Available again in 1h');
});
