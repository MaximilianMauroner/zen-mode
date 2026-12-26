import { NativeModule, requireNativeModule } from 'expo';

export type EndScreen = 'off' | 'kids' | 'focus';

export type PackageAvailability = 'installed' | 'disabled' | 'absent' | 'unknown' | 'unavailable';
export type SupportedAppAvailability = Record<'youtube' | 'instagram' | 'x', PackageAvailability>;
export type SupportedBrowserAvailability = Record<'chrome' | 'samsungInternet' | 'opera' | 'firefox', PackageAvailability>;

export type ZenGuardStatus = {
  available: boolean;
  endScreen: EndScreen;
  showRemainingTime: boolean;
  serviceEnabled: boolean;
  serviceReady: boolean;
  serviceDisabledAt: number | null;
  serviceDisabledThrough: number | null;
  currentConsent: boolean;
  protectionEnabled: boolean;
  observationMode: boolean;
  shortsEnabled: boolean;
  youtubeHomeEnabled: boolean;
  youtubeHomeObserved: boolean;
  youtubeHomeDetectionSupported: boolean;
  youtubeNotificationAccessGranted: boolean;
  allOfX?: boolean;
  xHomeEnabled: boolean;
  xVideosEnabled: boolean;
  xHomeMinutes: number;
  xHomeUsedMs: number;
  xHomeBreakRemainingMs: number;
  xHomeUsageState: 'active' | 'paused' | 'unknown';
  xObservationMode: boolean;
  xSignalMask: number;
  lastEventAt: number;
  lastDetectionAt: number;
  detectionCount: number;
  lastDetectionReason: string;
  instagramObservationMode: boolean;
  instagramWaitSeconds: number;
  instagramReelsMinutes: number;
  instagramHomeMinutes: number;
  instagramHomeUsedMs: number;
  instagramHomeBreakRemainingMs: number;
  instagramHomeUsageState: 'active' | 'paused' | 'unknown';
  instagramExploreBlocked: boolean;
  instagramLastDetectionAt: number;
  instagramDetectionCount: number;
  instagramSignalMask: number;
  instagramLastDetectionReason: string;
  adultSiteEnabled: boolean;
  adultSiteCustomCount: number;
  /** The stored list of added sites cannot be read. Every page is closed until the user resets it. */
  adultSiteListUnreadable: boolean;
  browserSignalMask: number;
  /** Optional for compatibility with an older installed native module; missing is unknown. */
  appAvailability?: SupportedAppAvailability;
  /** Optional for compatibility with an older installed native module; missing is unknown. */
  browserAvailability?: SupportedBrowserAvailability;
};

export type EnforcementStats = {
  total: number;
  counts: Record<string, number>;
  lastEventAt: number;
};

export type DiagnosticRecording =
  | { state: 'empty' }
  | { state: 'recording'; remainingSeconds: number }
  | { state: 'complete'; json: string };

export type AdultSiteSettings = {
  available: boolean;
  enabled: boolean;
  customHosts: string[];
  /** The stored list cannot be read. `customHosts` is empty and only a reset can change it. */
  customHostsUnreadable: boolean;
  browserSignalMask: number;
};

/** A launchable app on this device. */
export type InstalledApp = {
  packageName: string;
  label: string;
};

/** An app with a daily budget, plus how much of today it has spent. */
export type AppLimit = InstalledApp & {
  minutes: number;
  usedMs: number;
  guidedVisitPending: boolean;
};

/** An app that asks first, with a fixed visit length and downtime between visits. */
export type IntentApp = InstalledApp & {
  endsAt?: number;
  restUntil?: number;
  sessionMinutes: number;
  cooldownMinutes: number;
};

/** An app with a rolling allowance, plus what it spent inside its window. */
export type RollingLimit = InstalledApp & {
  availableAt?: number;
  allowanceMinutes: number;
  windowMinutes: number;
  usedMs: number;
};

/** An app that opens only on time earned in a habit app, plus its unspent balance. */
export type EarnRule = InstalledApp & {
  habitPackage: string;
  habitLabel: string;
  habitMinutes: number;
  rewardMinutes: number;
  balanceMs: number;
  suspendedByCycle: boolean;
};

declare class ZenGuardModule extends NativeModule<{}> {
  getStatus(): Promise<ZenGuardStatus>;
  acknowledgeServiceDisabled(disabledThrough: number): Promise<void>;
  setEndScreen(value: EndScreen): Promise<void>;
  setShowRemainingTime(enabled: boolean): Promise<void>;
  startDiagnostics(durationSeconds: number): Promise<void>;
  stopDiagnostics(): Promise<void>;
  clearDiagnostics(): Promise<void>;
  shareDiagnostics(reportText: string): Promise<void>;
  getDiagnostics(): Promise<DiagnosticRecording>;
  getEnforcementStats(): Promise<EnforcementStats>;
  openAccessibilitySettings(): Promise<void>;
  openYouTubeNotificationSettings(): Promise<void>;
  openYouTube(): Promise<void>;
  openInstagram(): Promise<void>;
  openX(): Promise<void>;
  setYouTubeSettings(shortsEnabled: boolean, homeEnabled: boolean): Promise<void>;
  enableAllXScreens(): Promise<void>;
  setXSettings(homeEnabled: boolean, videosEnabled: boolean, homeMinutes: number): Promise<void>;
  setXObservationMode(enabled: boolean): Promise<void>;
  hasCurrentConsent(): Promise<boolean>;
  acceptCurrentConsent(): Promise<void>;
  setProtectionEnabled(enabled: boolean): Promise<void>;
  setObservationMode(enabled: boolean): Promise<void>;
  setInstagramObservationMode(enabled: boolean): Promise<void>;
  setInstagramSettings(waitSeconds: number, reelsMinutes: number, homeMinutes: number, exploreBlocked: boolean): Promise<void>;
  getRuleSnapshot(): Promise<{
    now: number;
    revisions: Record<string, number>;
    limits: AppLimit[];
    intents: IntentApp[];
    rolling: RollingLimit[];
    earn: EarnRule[];
  }>;
  replaceRules(json: string): Promise<void>;
  derivePasscode(salt: string, passcode: string, sha1: boolean): Promise<string>;
  getInstalledApps(): Promise<InstalledApp[]>;
  removePendingGuidedCaps(): Promise<void>;
  getAdultSiteSettings(): Promise<AdultSiteSettings>;
  setAdultSiteBlockingEnabled(enabled: boolean): Promise<void>;
  addBlockedDomain(input: string): Promise<string>;
  removeBlockedDomain(host: string): Promise<void>;
  resetBlockedDomains(): Promise<void>;
  openBrowserCheck(): Promise<void>;
}

export default requireNativeModule<ZenGuardModule>('ZenGuard');
