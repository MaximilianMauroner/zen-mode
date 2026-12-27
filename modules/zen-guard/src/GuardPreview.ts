import type { EnforcementStats, ZenGuardStatus } from './ZenGuardModule';

/** A method missing here fails the type check, not the web preview at run time. */
type EventMethods = 'addListener' | 'removeListener' | 'removeAllListeners' | 'emit' | 'listenerCount';
type GuardApi = Omit<typeof import('./ZenGuardModule').default, EventMethods>;

class GuardPreview implements GuardApi {
  async getStatus(): Promise<ZenGuardStatus> {
    return {
      available: false,
      endScreen: 'focus',
      showRemainingTime: false,
      serviceEnabled: false,
      serviceReady: false,
      serviceDisabledAt: null,
      serviceDisabledThrough: null,
      currentConsent: false,
      protectionEnabled: false,
      observationMode: true,
      shortsEnabled: true,
      youtubeHomeEnabled: false,
      youtubeHomeObserved: false,
      youtubeHomeDetectionSupported: false,
      youtubeNotificationAccessGranted: false,
      xHomeEnabled: true,
      xVideosEnabled: true,
      xHomeMinutes: 5,
      xHomeUsedMs: 0,
      xHomeBreakRemainingMs: 0,
      xHomeUsageState: 'unknown',
      xObservationMode: true,
      xSignalMask: 0,
      lastEventAt: 0,
      lastDetectionAt: 0,
      detectionCount: 0,
      lastDetectionReason: '',
      instagramObservationMode: true,
      instagramWaitSeconds: 30,
      instagramReelsMinutes: 5,
      instagramHomeMinutes: 5,
      instagramHomeUsedMs: 0,
      instagramHomeBreakRemainingMs: 0,
      instagramHomeUsageState: 'unknown',
      instagramExploreBlocked: true,
      instagramLastDetectionAt: 0,
      instagramDetectionCount: 0,
      instagramSignalMask: 0,
      instagramLastDetectionReason: '',
      adultSiteEnabled: false,
      adultSiteCustomCount: 0,
      adultSiteListUnreadable: false,
      browserSignalMask: 0,
      appAvailability: { youtube: 'unavailable', instagram: 'unavailable', x: 'unavailable' },
      browserAvailability: { chrome: 'unavailable', samsungInternet: 'unavailable', opera: 'unavailable', firefox: 'unavailable' },
    };
  }

  async setEndScreen() {}
  async setShowRemainingTime() {}
  async acknowledgeServiceDisabled() {}
  async startDiagnostics() { throw new Error('Diagnostic recording requires Android.'); }
  async stopDiagnostics() { throw new Error('Diagnostic recording requires Android.'); }
  async clearDiagnostics() { throw new Error('Diagnostic recording requires Android.'); }
  async shareDiagnostics() { throw new Error('Diagnostic export requires Android.'); }
  async getDiagnostics() { return { state: 'empty' as const }; }

  async getEnforcementStats(): Promise<EnforcementStats> {
    return { total: 0, counts: {}, lastEventAt: 0 };
  }

  async openAccessibilitySettings() {}
  async openYouTubeNotificationSettings() {}
  async openYouTube() {}
  async openInstagram() {}
  async openX() {}
  async setYouTubeSettings() {}
  async setXSettings() {}
  async setXObservationMode() {}
  async enableAllXScreens() {}
  async getRuleSnapshot() { return { now: Date.now(), revisions: {}, limits: [], intents: [], rolling: [], earn: [] }; }
  async replaceRules() {}
  async derivePasscode(): Promise<string> { throw new Error('Passcodes require Android.'); }
  async getInstalledApps() { return []; }
  async removePendingGuidedCaps() {}
  async hasCurrentConsent() { return false; }
  async acceptCurrentConsent() {}
  async setProtectionEnabled() {}
  async setObservationMode() {}
  async setInstagramObservationMode() {}
  async setInstagramSettings() {}
  async getAdultSiteSettings() { return { available: false, enabled: false, customHosts: [], customHostsUnreadable: false, browserSignalMask: 0 }; }
  async setAdultSiteBlockingEnabled() {}
  async enableDefaultAdultSiteBlocking() {}
  async addBlockedDomain(input: string) { return input; }
  async removeBlockedDomain() {}
  async resetBlockedDomains() {}
  async openBrowserCheck() {}
}

export default new GuardPreview();
