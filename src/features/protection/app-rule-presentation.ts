import type { EarnRule, InstalledApp } from '../../../modules/zen-guard/src/ZenGuardModule';
import type { AppRule } from './lock-policy';

export type ConfiguredAppAvailability = 'installed' | 'absent' | 'unknown';

export type ConfiguredAppPresentation = {
  label: string;
  availability: ConfiguredAppAvailability;
  detail: string | null;
};

/**
 * App-rule rows use the fresh launchable-app inventory only to refresh labels.
 * A missing picker row is not proof that an arbitrary package was uninstalled,
 * so the saved rule stays labelled as currently unavailable rather than being
 * called absent.
 */
export function getConfiguredAppPresentation(
  storedLabel: string,
  packageName: string,
  installedApps: readonly InstalledApp[] | null,
): ConfiguredAppPresentation {
  if (installedApps === null) return { label: storedLabel, availability: 'unknown', detail: null };
  const installed = installedApps.find((app) => app.packageName === packageName);
  if (installed) return { label: installed.label, availability: 'installed', detail: null };
  return {
    label: storedLabel,
    availability: 'unknown',
    detail: `${storedLabel} is not currently available in the app picker. The saved rule stays here and can apply if the app returns.`,
  };
}

function describeMinutes(minutes: number) {
  return `${minutes} ${minutes === 1 ? 'minute' : 'minutes'}`;
}

function describeRule(rule: AppRule): string {
  switch (rule.mode) {
    case 'daily':
      return `a daily limit of ${describeMinutes(rule.minutes)}`;
    case 'visit':
      return `a timed visit of up to ${describeMinutes(rule.sessionMinutes)} with a ${rule.cooldownMinutes}-minute cooldown${rule.dailyMinutes === null ? '' : ` and a daily cap of ${describeMinutes(rule.dailyMinutes)}`}`;
    case 'rolling':
      return `a rolling allowance of ${describeMinutes(rule.allowanceMinutes)} per ${rule.windowMinutes}-minute window`;
    case 'earn':
      return `earned time of ${describeMinutes(rule.rewardMinutes)} for every ${describeMinutes(rule.habitMinutes)} in ${rule.habitLabel}`;
  }
}

/** The final consent names every parameter and every rule the save replaces. */
export function getAppRuleChangeAction(label: string, stored: readonly AppRule[], proposed: AppRule): string {
  const nextRule = describeRule(proposed);
  if (stored.length === 0) return `set ${label}'s rule to ${nextRule}`;
  return `replace ${label}'s existing rules (${stored.map(describeRule).join('; ')}) with ${nextRule}`;
}

export function getEarnPresentation(rule: EarnRule) {
  if (rule.suspendedByCycle) {
    return {
      pill: 'Paused',
      summary: 'Earned time is paused because these apps depend on each other in a circle. Choose a different habit app to resume.',
    };
  }
  const banked = Math.floor(rule.balanceMs / 60_000);
  return {
    pill: rule.balanceMs <= 0 ? 'Closed' : 'Earn',
    summary: `${rule.habitMinutes}m in ${rule.habitLabel} earns ${rule.rewardMinutes}m · ${banked}m left`,
  };
}
