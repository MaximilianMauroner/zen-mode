export const CONSENT_VERSION = 3;

export function isSetupComplete(platform: string, secureStoreComplete: boolean, nativeConsent: boolean): boolean {
  return secureStoreComplete && (platform !== 'android' || nativeConsent);
}

export function canFinishAndroidSetup(status: { available: boolean; serviceEnabled: boolean; serviceReady: boolean; currentConsent: boolean }, nativeConsent: boolean): boolean {
  return status.available && status.serviceEnabled && status.serviceReady && status.currentConsent && nativeConsent;
}

export function shouldShowCustomizePrompt(setup: string | undefined, status: { available: boolean; protectionEnabled: boolean } | null): boolean {
  return setup === 'customize' && status?.available === true && !status.protectionEnabled;
}

export function protectionStatusLabel(status: { serviceEnabled: boolean; serviceReady: boolean; protectionEnabled: boolean }) {
  if (!status.serviceEnabled) return 'Access needed';
  if (!status.protectionEnabled) return 'Paused';
  return status.serviceReady ? 'Running' : 'Reconnecting';
}
