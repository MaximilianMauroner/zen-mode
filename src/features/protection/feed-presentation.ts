import type { ZenGuardStatus } from '../../../modules/zen-guard/src/ZenGuardModule';
import { getSupportedAppAvailability, type SupportedAppKey } from './target-availability.ts';
import { getXFeedReadiness } from './x-readiness.ts';
import { getYouTubeFeedReadiness } from './youtube-readiness.ts';

type Feed = 'youtubeHome' | 'shorts' | 'reels' | 'home' | 'explore' | 'xHome' | 'xVideos';

/** Describe the effective result separately from a saved rule that cannot run. */
export function getFeedPresentation(status: ZenGuardStatus | null, feed: Feed, loading = false) {
  if (!status) return { statusLabel: loading ? 'Checking' : 'Unavailable', detail: loading ? 'Reading the current status.' : 'The current status could not be read.', tone: 'neutral' as const };
  if (!status.available) return { statusLabel: 'Unavailable', detail: 'Feed protection needs the Android app.', tone: 'neutral' as const };
  if ((feed === 'youtubeHome' && !status.youtubeHomeEnabled) || (feed === 'shorts' && !status.shortsEnabled) || (feed === 'xHome' && !status.xHomeEnabled) || (feed === 'xVideos' && !status.xVideosEnabled)) {
    return { statusLabel: 'Allowed', detail: feed === 'youtubeHome' ? 'The recommendation feed is allowed.' : feed === 'xHome' ? 'No X breaks are set.' : 'Scrolling has no feed limit.', tone: 'neutral' as const };
  }
  if (feed === 'explore' && !status.instagramExploreBlocked) {
    return { statusLabel: 'Allowed', detail: 'No Explore block is set.', tone: 'neutral' as const };
  }
  const target = feed === 'shorts' || feed === 'youtubeHome' ? 'youtube' : feed === 'xHome' || feed === 'xVideos' ? 'x' : 'instagram';
  const availability = getSupportedAppAvailability(status, target);
  if (availability === 'absent') return unavailableTarget('not installed', target);
  if (availability === 'disabled') return unavailableTarget('disabled in Android', target);
  if (availability === 'unknown') return unavailableTarget('availability could not be confirmed', target);
  if (availability === 'unavailable') return { statusLabel: 'Unavailable', detail: 'Feed protection needs the Android app.', tone: 'neutral' as const };
  if (feed === 'xHome' || feed === 'xVideos') return xPresentation(status, feed);
  if (feed === 'youtubeHome') {
    const saved = 'Switch Home to Subscriptions after 10 seconds';
    if (!status.youtubeHomeDetectionSupported) return { statusLabel: 'Unavailable', detail: `Saved: ${saved}. This build cannot recognize Home, so no Home action will run.`, tone: 'neutral' as const };
    if (!status.serviceEnabled) return { statusLabel: 'Not running', detail: `Saved: ${saved}. Android access is needed.`, tone: 'neutral' as const };
    if (!status.protectionEnabled) return { statusLabel: 'Not running', detail: `Saved: ${saved}. Protection is paused.`, tone: 'neutral' as const };
    if (status.observationMode) return { statusLabel: 'Set up', detail: `Saved: ${saved}. Open Home, then return here to start protection. Setup only checks the screen.`, tone: 'neutral' as const };
    if (getYouTubeFeedReadiness(status, 'home') === 'awaiting') return { statusLabel: 'Check', detail: `Saved: ${saved}. Open Home once. If it stays undetected, this layout is unsupported.`, tone: 'neutral' as const };
    return { statusLabel: 'Limited', detail: 'Zen Mode tries to open Subscriptions after 10 seconds on a recognized Home feed. If the switch fails, Zen Mode leaves YouTube. Unknown layouts stay available.', tone: 'accent' as const };
  }
  const saved = feed === 'shorts' ? 'One Short per visit' : feed === 'reels' ? `${status.instagramWaitSeconds}s pause, ${status.instagramReelsMinutes}m viewing window` : feed === 'home' ? `${status.instagramHomeMinutes}m of home-feed viewing` : 'Block Explore';
  const reason = !status.serviceEnabled ? 'Android access is needed.' : !status.protectionEnabled ? 'Protection is paused.' : feed === 'shorts' ? !isShortsReady(status) ? 'Finish feed setup.' : null : status.instagramObservationMode || (status.instagramSignalMask & 3) !== 3 ? 'Finish feed setup.' : null;
  if (reason) return { statusLabel: 'Not running', detail: `Saved: ${saved}. ${reason}`, tone: 'neutral' as const };
  if (feed === 'home' && status.instagramHomeUsageState === 'unknown') {
    return { statusLabel: 'Unavailable', detail: `${saved}. Instagram Home usage could not be verified; wait for Zen Mode to reconnect.`, tone: 'neutral' as const };
  }
  const detail = feed === 'shorts' ? 'Watch one Short. Scrolling to another is blocked.' : feed === 'reels' ? `A Reel from a message plays. Swipe on: wait ${status.instagramWaitSeconds}s, then ${status.instagramReelsMinutes}m of Reels. Other ways into Reels are closed.` : feed === 'home' ? `${status.instagramHomeMinutes}m of home-feed viewing.` : 'The Explore grid cannot open.';
  return { statusLabel: feed === 'explore' ? 'Blocked' : 'Limited', detail, tone: 'accent' as const };
}

function unavailableTarget(reason: string, app: SupportedAppKey) {
  const label = app === 'youtube' ? 'YouTube' : app === 'instagram' ? 'Instagram' : 'X';
  return { statusLabel: reason === 'not installed' ? 'Not installed' : reason === 'disabled in Android' ? 'Disabled' : 'Unknown', detail: `Saved rule not active: ${label} is ${reason}.`, tone: 'neutral' as const };
}

/**
 * X reports per feed. Each one waits for its own observed signal, so a feed
 * switched on after setup says what it is still waiting for instead of
 * claiming the whole guard is back in setup.
 */
function xPresentation(status: ZenGuardStatus, feed: 'xHome' | 'xVideos') {
  const saved = feed === 'xHome' ? `Break after ${status.xHomeMinutes}m` : 'One video per visit';
  const neutral = 'neutral' as const;

  if (!status.serviceEnabled) return { statusLabel: 'Not running', detail: `Saved: ${saved}. Android access is needed.`, tone: neutral };
  if (!status.protectionEnabled) return { statusLabel: 'Not running', detail: `Saved: ${saved}. Protection is paused.`, tone: neutral };
  if (status.xObservationMode && !(status.allOfX && feed === 'xHome')) return { statusLabel: 'Set up', detail: `Saved: ${saved}. Finish X setup.`, tone: neutral };

  if (getXFeedReadiness(status, feed === 'xHome' ? 'home' : 'videos') === 'awaiting') {
    const surface = feed === 'xHome' ? 'the Home feed' : 'one video';
    return { statusLabel: 'Check', detail: `Saved: ${saved}. Open ${surface} in X once to start.`, tone: neutral };
  }
  if (feed === 'xHome' && status.xHomeUsageState === 'unknown') {
    return { statusLabel: 'Unavailable', detail: `${saved}. Zen Mode could not verify time in X. Leave X and wait for Zen Mode to reconnect.`, tone: neutral };
  }
  if (feed === 'xHome' && status.allOfX) return { statusLabel: 'Limited', detail: `One hour off after ${status.xHomeMinutes}m across all screens.`, tone: 'accent' as const };
  return { statusLabel: 'Limited', detail: `${saved}.`, tone: 'accent' as const };
}

function isShortsReady(status: ZenGuardStatus): boolean {
  return !status.observationMode && typeof status.lastDetectionAt === 'number' && status.lastDetectionAt > 0;
}
