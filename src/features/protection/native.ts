import { Platform } from 'react-native';
import Constants from 'expo-constants';

import ZenGuardModule, { type AdultSiteSettings, type AppLimit, type DiagnosticRecording, type EarnRule, type EnforcementStats, type EndScreen, type InstalledApp, type IntentApp, type RollingLimit, type ZenGuardStatus } from '../../../modules/zen-guard/src/ZenGuardModule';
import { getAddDomainErrorMessage } from './site-rule-errors';

export type { EndScreen, AdultSiteSettings, AppLimit, DiagnosticRecording, EarnRule, EnforcementStats, InstalledApp, IntentApp, RollingLimit, ZenGuardStatus };

export const diagnosticsAvailable = Platform.OS === 'android' && (__DEV__ || Constants.expoConfig?.extra?.testBuild === true);

export const startDiagnostics = (durationSeconds: number) => ZenGuardModule.startDiagnostics(durationSeconds);
export const stopDiagnostics = () => ZenGuardModule.stopDiagnostics();
export const clearDiagnostics = () => ZenGuardModule.clearDiagnostics();
export const getDiagnostics = () => ZenGuardModule.getDiagnostics();
export const shareDiagnostics = (reportText = '') => ZenGuardModule.shareDiagnostics(reportText);
export const setEndScreen = (value: EndScreen) => ZenGuardModule.setEndScreen(value);
export const setShowRemainingTime = (enabled: boolean) => ZenGuardModule.setShowRemainingTime(enabled);
export const getZenGuardStatus = () => ZenGuardModule.getStatus();
export const acknowledgeServiceDisabled = (disabledThrough: number) => ZenGuardModule.acknowledgeServiceDisabled(disabledThrough);
export const getEnforcementStats = () => ZenGuardModule.getEnforcementStats();
export const openAccessibilitySettings = () => ZenGuardModule.openAccessibilitySettings();
export const openYouTubeNotificationSettings = () => ZenGuardModule.openYouTubeNotificationSettings();
export const openYouTube = () => ZenGuardModule.openYouTube();
export const openInstagram = () => ZenGuardModule.openInstagram();
export const hasCurrentNativeConsent = () => ZenGuardModule.hasCurrentConsent();
export const acceptCurrentNativeConsent = () => ZenGuardModule.acceptCurrentConsent();
export const setNativeProtectionEnabled = (enabled: boolean) => ZenGuardModule.setProtectionEnabled(enabled);
export const setObservationMode = (enabled: boolean) => ZenGuardModule.setObservationMode(enabled);
export const setInstagramObservationMode = (enabled: boolean) => ZenGuardModule.setInstagramObservationMode(enabled);
export const setInstagramSettings = (
  waitSeconds: number,
  reelsMinutes: number,
  homeMinutes: number,
  exploreBlocked: boolean,
) => ZenGuardModule.setInstagramSettings(waitSeconds, reelsMinutes, homeMinutes, exploreBlocked);

export const getRuleSnapshot = () => ZenGuardModule.getRuleSnapshot();
export const replaceRules = (commands: { packageName: string; revision: number; rule: import('./lock-policy').AppRule | null }[]) =>
  ZenGuardModule.replaceRules(JSON.stringify(commands));
// Android added PBKDF2WithHmacSHA256 in API 26. Save the choice so an OS upgrade can verify old locks.
export const needsLegacyPbkdf = Platform.OS === 'android' && Number(Platform.Version) < 26;
export const derivePasscode = (salt: string, passcode: string, sha1: boolean) =>
  ZenGuardModule.derivePasscode(salt, passcode, sha1);
export const getInstalledApps = () => ZenGuardModule.getInstalledApps();
export const removePendingGuidedCaps = () => ZenGuardModule.removePendingGuidedCaps();

export const openX = () => ZenGuardModule.openX();
export const setYouTubeSettings = (shortsEnabled: boolean, homeEnabled: boolean) => ZenGuardModule.setYouTubeSettings(shortsEnabled, homeEnabled);
export const enableAllXScreens = () => ZenGuardModule.enableAllXScreens();
export const setXSettings = (homeEnabled: boolean, videosEnabled: boolean, homeMinutes: number) => ZenGuardModule.setXSettings(homeEnabled, videosEnabled, homeMinutes);
export const setXObservationMode = (enabled: boolean) => ZenGuardModule.setXObservationMode(enabled);
export const getAdultSiteSettings = () => ZenGuardModule.getAdultSiteSettings();
export const setAdultSiteBlockingEnabled = (enabled: boolean) => ZenGuardModule.setAdultSiteBlockingEnabled(enabled);
export const addBlockedDomain = (input: string) =>
  ZenGuardModule.addBlockedDomain(input).catch((cause: unknown) => {
    throw new Error(getAddDomainErrorMessage(cause));
  });
export const removeBlockedDomain = (host: string) => ZenGuardModule.removeBlockedDomain(host);
export const resetBlockedDomains = () => ZenGuardModule.resetBlockedDomains();
export const openBrowserCheck = () => ZenGuardModule.openBrowserCheck();
