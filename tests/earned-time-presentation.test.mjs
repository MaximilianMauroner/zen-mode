import assert from 'node:assert/strict';
import test from 'node:test';
import { getEarnPresentation } from '../src/features/protection/app-rule-presentation.ts';

test('circular rules explain how to resume earned time regardless of balance', () => {
  const rule = { habitLabel: 'Reading', habitMinutes: 5, rewardMinutes: 1 };
  for (const balanceMs of [0, 60_000]) {
    const paused = getEarnPresentation({ ...rule, balanceMs, suspendedByCycle: true });
    assert.equal(paused.pill, 'Paused');
    assert.match(paused.summary, /circle/);
    assert.match(paused.summary, /different habit app/);
    const repaired = getEarnPresentation({ ...rule, balanceMs, suspendedByCycle: false });
    assert.equal(repaired.pill, balanceMs ? 'Earn' : 'Closed');
    assert.match(repaired.summary, /Reading/);
  }
});
