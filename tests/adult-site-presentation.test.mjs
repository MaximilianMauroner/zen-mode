import assert from 'node:assert/strict';
import test from 'node:test';
import { getAdultSitePresentation } from '../src/features/protection/adult-site-presentation.ts';

const status = {
  available: true,
  serviceEnabled: true,
  protectionEnabled: true,
  adultSiteEnabled: true,
  adultSiteCustomCount: 0,
  adultSiteListUnreadable: false,
  browserSignalMask: 0,
  browserAvailability: { chrome: 'installed', samsungInternet: 'installed', opera: 'installed', firefox: 'installed' },
};

test('website rules never claim blocking without runtime prerequisites', () => {
  assert.equal(getAdultSitePresentation({ ...status, available: false }).statusLabel, 'Android');
  assert.equal(getAdultSitePresentation({ ...status, serviceEnabled: false }).statusLabel, 'Saved');
  assert.equal(getAdultSitePresentation({ ...status, protectionEnabled: false }).statusLabel, 'Saved');
  assert.equal(getAdultSitePresentation({ ...status, adultSiteEnabled: false }).statusLabel, 'Off');
});

test('enabled rules require an observed browser before claiming active blocking', () => {
  assert.equal(getAdultSitePresentation(status).statusLabel, 'Check');
  assert.deepEqual(getAdultSitePresentation({ ...status, browserSignalMask: 3, adultSiteCustomCount: 2 }), {
    detail: 'Adult-site blocking in 2 checked supported browsers · 2 added.',
    statusLabel: 'On',
    tone: 'accent',
  });
  assert.deepEqual(getAdultSitePresentation({ ...status, browserAvailability: { chrome: 'disabled', samsungInternet: 'absent', opera: 'absent', firefox: 'absent' }, browserSignalMask: 15 }), {
    detail: 'On · enable a supported browser in Android.',
    statusLabel: 'Enable',
    tone: 'neutral',
  });
});

test('an unreadable site list asks for a reset instead of claiming ordinary blocking', () => {
  const unreadable = { ...status, browserSignalMask: 15, adultSiteListUnreadable: true };
  assert.deepEqual(getAdultSitePresentation(unreadable), {
    detail: 'Your added sites cannot be read · every page is closed. Reset the list.',
    statusLabel: 'Reset',
    tone: 'danger',
  });
  assert.equal(getAdultSitePresentation({ ...unreadable, adultSiteEnabled: false }).statusLabel, 'Off');
  assert.equal(getAdultSitePresentation({ ...unreadable, protectionEnabled: false }).statusLabel, 'Saved');
});

test('missing status stays unknown', () => {
  assert.equal(getAdultSitePresentation(null, true).detail, 'Checking the website rule.');
  assert.equal(getAdultSitePresentation(null, false).detail, 'Website status unavailable.');
});
