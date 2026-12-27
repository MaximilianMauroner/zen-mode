import type { ZenGuardStatus } from '../../../modules/zen-guard/src/ZenGuardModule';
import type { getRuleSnapshot } from './native';
import { getEarnPresentation } from './app-rule-presentation.ts';
import { getFeedPresentation } from './feed-presentation.ts';
import { clock, getHomeFeedTimeLabel } from './home-feed-time.ts';
import { SUPPORTED_APPS, type SupportedAppKey } from './target-availability.ts';

export type TodayRow = {
  packageName: string;
  label: string;
  /** Set for the apps whose feeds have their own controls. */
  key?: SupportedAppKey;
  /** What the user can still do, most restrictive first. */
  time?: string;
  /** The state of every feed, for supported apps. */
  feeds?: string;
};

type RuleSnapshot = Awaited<ReturnType<typeof getRuleSnapshot>>;

const clockTime = (date: number) => new Date(date).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });

/** One row per installed supported app and per app with its own limit. */
export function getTodayRows(status: ZenGuardStatus | null, snapshot: RuleSnapshot | null, loading = false): TodayRow[] {
  const { limits: caps = [], intents: visits = [], rolling = [], earn = [] } = snapshot ?? {};
  const now = snapshot?.now ?? 0;
  const midnight = new Date(now).setHours(24, 0, 0, 0);
  const names = new Map<string, string>();
  for (const app of SUPPORTED_APPS) {
    if (status?.appAvailability?.[app.key] !== 'absent') names.set(app.packageName, app.label);
  }
  for (const rule of [...caps, ...visits, ...rolling, ...earn]) names.set(rule.packageName, rule.label);
  const feed = (id: Parameters<typeof getFeedPresentation>[1]) => getFeedPresentation(status, id, loading).statusLabel;

  return [...names].map(([packageName, label]) => {
    // A removed app has no feeds to control, only its saved limit.
    const key = SUPPORTED_APPS.find((app) => app.packageName === packageName && status?.appAvailability?.[app.key] !== 'absent')?.key;
    const cap = caps.find((rule) => rule.packageName === packageName);
    const visit = visits.find((rule) => rule.packageName === packageName);
    const window = rolling.find((rule) => rule.packageName === packageName);
    const credit = earn.find((rule) => rule.packageName === packageName);
    const limits: { ms: number; text: string }[] = [];
    const pauses: number[] = [];
    if (cap) {
      const ms = cap.minutes * 60_000 - cap.usedMs;
      if (ms <= 0) pauses.push(midnight);
      limits.push({ ms, text: ms <= 0 ? 'Daily cap reached' : `${clock(ms)} left today` });
    }
    if (visit?.restUntil) pauses.push(visit.restUntil);
    if (visit?.endsAt) limits.push({ ms: visit.endsAt - now, text: `Visit ends at ${clockTime(visit.endsAt)}` });
    if (window) {
      const ms = window.allowanceMinutes * 60_000 - window.usedMs;
      if (window.availableAt) pauses.push(window.availableAt);
      limits.push({ ms, text: `${clock(ms)} left in ${window.windowMinutes}m` });
    }
    if (credit && !credit.suspendedByCycle) limits.push({ ms: credit.balanceMs, text: `${clock(credit.balanceMs)} earned in ${credit.habitLabel}` });

    let time: string | undefined;
    if (pauses.length) {
      const until = Math.max(...pauses);
      time = `Available ${until >= midnight ? 'tomorrow ' : ''}${clockTime(until)}`;
    } else if (limits.length) {
      time = limits.sort((a, b) => a.ms - b.ms)[0].text;
    } else if (credit?.suspendedByCycle) {
      time = getEarnPresentation(credit).summary;
    } else if (visit) {
      time = `Up to ${visit.sessionMinutes}m per visit, ${visit.cooldownMinutes}m rest`;
    }

    let feeds: string | undefined;
    if (key === 'youtube') feeds = `Shorts: ${feed('shorts')} · Home: ${feed('youtubeHome')}`;
    if (key === 'instagram') {
      const home = (status && getHomeFeedTimeLabel(status, 'instagram')) ?? feed('home');
      feeds = `Reels: ${feed('reels')} · Home: ${home} · Explore: ${feed('explore')}`;
    }
    if (key === 'x') {
      const home = (status && getHomeFeedTimeLabel(status, 'x')) ?? feed('xHome');
      feeds = `${status?.allOfX ? 'All screens' : 'Home'}: ${home} · Videos: ${feed('xVideos')}`;
    }
    return { packageName, label, key, time, feeds };
  });
}
