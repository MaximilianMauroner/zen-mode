import { DEFAULT_TIMED_VISIT } from './app-limits-state.ts';
import type { ZenGuardStatus } from './native';
import { getSupportedAppAvailability, SUPPORTED_APPS } from './target-availability.ts';

export type GuidedSetupMode = 'kids' | 'focus';
export const KIDS_DAILY_CAP_MINUTES = 60;

/** Feed actions wait for a matching signal. The X app timer starts independently. */
export const RECOMMENDED_DEFAULTS = {
  shortsEnabled: true,
  // Home stays off until a positive accessibility signal and safe action are proven on-device.
  youtubeHomeEnabled: false,
  xHomeEnabled: true,
  xVideosEnabled: true,
  xHomeMinutes: 5,
  instagramWaitSeconds: 30,
  instagramReelsMinutes: 5,
  instagramHomeMinutes: 5,
  instagramExploreBlocked: true,
  adultSiteBlockingEnabled: false,
} as const;

export const RECOMMENDED_DEFAULTS_SUMMARY: readonly string[] = [
  'YouTube: one Short per visit',
  'Instagram: 30s pause, 5m Reels, 5m Home, Explore blocked',
  'X: 5 minutes across all screens, then an hour off. Stop after one video.',
  'Sites stay off unless you enable them.',
] as const;

export async function applyRecommendedDefaults(): Promise<void> {
  const native = await import('./native');
  await native.setYouTubeSettings(RECOMMENDED_DEFAULTS.shortsEnabled, RECOMMENDED_DEFAULTS.youtubeHomeEnabled);
  await native.setXSettings(
    RECOMMENDED_DEFAULTS.xHomeEnabled,
    RECOMMENDED_DEFAULTS.xVideosEnabled,
    RECOMMENDED_DEFAULTS.xHomeMinutes,
  );
  await native.enableAllXScreens();
  await native.setXObservationMode(true);
  await native.setInstagramSettings(
    RECOMMENDED_DEFAULTS.instagramWaitSeconds,
    RECOMMENDED_DEFAULTS.instagramReelsMinutes,
    RECOMMENDED_DEFAULTS.instagramHomeMinutes,
    RECOMMENDED_DEFAULTS.instagramExploreBlocked,
  );
  await native.setInstagramObservationMode(true);
  await native.setObservationMode(true);
}

export type VisitChoice = { dailyMinutes: number; sessionMinutes: number; cooldownMinutes: number };
export type GuidedChoices = { apps: Record<string, VisitChoice>; sites: boolean; allX: boolean };
export const newVisit = (): VisitChoice => ({ dailyMinutes: KIDS_DAILY_CAP_MINUTES, ...DEFAULT_TIMED_VISIT });

export function guidedChoices(status: ZenGuardStatus, draft?: GuidedChoices): GuidedChoices {
  const installed = SUPPORTED_APPS.filter(app => getSupportedAppAvailability(status, app.key) === 'installed');
  const apps = Object.fromEntries(installed.flatMap(({ packageName }) => {
    const visit = draft ? draft.apps[packageName] : newVisit();
    return visit ? [[packageName, visit]] : [];
  }));
  return { apps, sites: draft?.sites ?? false, allX: draft?.allX ?? true };
}

export async function applyGuidedDefaults(mode: GuidedSetupMode, status: ZenGuardStatus, choices: GuidedChoices): Promise<void> {
  const native = await import('./native');
  const selected = Object.entries(guidedChoices(status, choices).apps);
  if (!selected.length || selected.length !== Object.keys(choices.apps).length) {
    throw new Error('Review your selection. Choose at least one installed app before locking settings.');
  }
  const { limits: caps, intents: visits, rolling, earn, revisions } = await native.getRuleSnapshot();
  const configured = new Set([...visits, ...rolling, ...earn, ...caps.filter(cap => !cap.guidedVisitPending)]
    .map(rule => rule.packageName));
  const commands = selected.flatMap(([packageName, choice]) => configured.has(packageName) ? [] : [{
    packageName, revision: revisions[packageName] ?? 0, rule: { mode: 'visit' as const, ...choice },
  }]);
  if (commands.length) await native.replaceRules(commands);
  if (choices.sites) await native.setAdultSiteBlockingEnabled(true);
  if (choices.allX && choices.apps['com.twitter.android']) await native.enableAllXScreens();
  await native.setEndScreen(mode);
}
