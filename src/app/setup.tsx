import { Card } from '@/components/ui/card';
import { ChipGroup, ChoiceCard } from '@/components/ui/choice';
import { PrimaryButton, SecondaryButton } from '@/components/ui/button';
import { ErrorNote, Screen, ScreenTitle } from '@/components/ui/screen';
import { PasscodeInput } from '@/components/ui/weakening-gate';
import { LOCK_DAY_OPTIONS, passcodeEntryRefusal, readLockState } from '@/features/protection/lock';
import { acceptSetupConsent, finishAndroidSetup, loadDraft, saveDraft, markSetupComplete, readSetupProgress, type SetupLock, type SetupPlan } from '@/features/protection/setup';
import { KIDS_DAILY_CAP_MINUTES, RECOMMENDED_DEFAULTS_SUMMARY, guidedChoices, newVisit, type GuidedChoices, type GuidedSetupMode } from '@/features/protection/recommended-defaults';
import { getSupportedAppAvailability, SUPPORTED_APPS } from '@/features/protection/target-availability';
import { getZenGuardStatus, type ZenGuardStatus, openAccessibilitySettings, openYouTubeNotificationSettings } from '@/features/protection/native';
import { colors } from '@/theme/colors';
import { Check, Eye } from 'lucide-react-native';
import { openURL } from 'expo-linking';
import { router } from 'expo-router';
import { useCallback, useEffect, useRef, useState } from 'react';
import { AppState, Platform, Pressable, Text, View } from 'react-native';

type SetupMode = GuidedSetupMode | 'customize';
type StartingRules = 'recommended' | 'customize';
type SetupStep =
  | { step: 'loading' }
  | { step: 'read-error' }
  | { step: 'family-link' }
  | { step: 'mode'; mode?: SetupMode }
  | { step: 'starting-rules'; choice?: StartingRules }
  | { step: 'apps'; mode: GuidedSetupMode }
  | { step: 'lock'; mode: GuidedSetupMode; lock?: SetupLock }
  | { step: 'access'; plan: SetupPlan; requested: boolean };

const SETUP_MODES = [
  { mode: 'kids', title: 'For a child', detail: `Timed visits, a ${KIDS_DAILY_CAP_MINUTES}-minute daily cap per app, and a Kids end screen.` },
  { mode: 'focus', title: 'For me', detail: 'Choose a stop time each visit and a daily cap for each app.' },
  { mode: 'customize', title: 'Customize', detail: 'Review the healthy defaults or choose your own rules.' },
] as const;
const STARTING_RULES = [
  { value: 'recommended', label: 'Use healthy defaults' },
  { value: 'customize', label: 'Customize' },
] as const;

export default function SetupScreen() {
  const android = Platform.OS === 'android';
  const [flow, setFlow] = useState<SetupStep>({ step: 'loading' });
  const [previewTime, setPreviewTime] = useState(() => Date.now());
  const [targets, setTargets] = useState<ZenGuardStatus | null>(null);
  const [choices, setChoices] = useState<GuidedChoices>({ apps: {}, sites: false, allX: true });
  const [consented, setConsented] = useState(false);
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);
  const [retryCount, setRetryCount] = useState(0);
  const [showDetails, setShowDetails] = useState(false);
  const working = useRef(false);

  useEffect(() => {
    let mounted = true;
    void (async () => {
      try {
        const progress = await readSetupProgress();
        if (!mounted) return;
        if (progress === 'complete') {
          router.replace('/');
          return;
        }
        if (progress === 'family-link') {
          setFlow({ step: 'family-link' });
          return;
        }
        if (!android) {
          setFlow({ step: 'mode' });
          return;
        }
        const lock = await readLockState();
        if (lock.kind === 'open') {
          const [status, draft] = await Promise.all([getZenGuardStatus(), loadDraft()]);
          if (!mounted) return;
          setTargets(status);
          setChoices(guidedChoices(status, draft));
        }
        if (mounted) setFlow(lock.kind === 'open'
          ? { step: 'mode' }
          : { step: 'access', plan: { mode: 'restore' }, requested: false });
      } catch {
        if (mounted) {
          setFlow({ step: 'read-error' });
          setError('Could not read your setup. Try again.');
        }
      }
    })();

    return () => {
      mounted = false;
    };
  }, [android, retryCount]);

  const run = useCallback(async (action: () => Promise<unknown>, fallback: string) => {
    if (working.current) return;
    working.current = true;
    setSaving(true);
    setError('');
    try {
      await action();
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : fallback);
    } finally {
      setSaving(false);
      working.current = false;
    }
  }, []);

  const checkAccess = useCallback(async () => {
    if (flow.step !== 'access' || !flow.requested) return;
    await run(async () => {
      const destination = await finishAndroidSetup(flow.plan);
      if (destination === 'family-link') setFlow({ step: 'family-link' });
      else router.replace(destination === 'customize' ? '/?setup=customize' : '/');
    }, 'Could not finish setup. Try again.');
  }, [flow, run]);

  const timeLockDays = flow.step === 'access' && 'lock' in flow.plan && flow.plan.lock.kind === 'time'
    ? flow.plan.lock.days : null;

  useEffect(() => {
    if (flow.step !== 'access' || !flow.requested || timeLockDays !== null) return;
    const listener = AppState.addEventListener('change', (state) => {
      if (state === 'active') void checkAccess();
    });
    return () => listener.remove();
  }, [checkAccess, flow, timeLockDays]);

  const moveTo = (next: SetupStep) => {
    setError('');
    setFlow(next);
  };

  const finishSetup = () => run(async () => {
    await markSetupComplete();
    router.replace('/');
  }, 'Could not finish setup. Try again.');

  const continueSetup = (plan: SetupPlan) => {
    if ('lock' in plan && plan.lock.kind === 'passcode') {
      const refusal = passcodeEntryRefusal(plan.lock.passcode, plan.lock.confirmation);
      if (refusal) return setError(refusal);
    }
    moveTo({ step: 'access', plan, requested: false });
  };

  if (flow.step === 'loading' || flow.step === 'read-error') {
    return (
      <Screen>
        <ScreenTitle title="Set up Zen Mode" />
        {flow.step === 'loading' ? <Text className="text-body text-muted">Checking setup…</Text> : <>
          <ErrorNote message={error} />
          <PrimaryButton title="Try again" onPress={() => {
            moveTo({ step: 'loading' });
            setRetryCount((count) => count + 1);
          }} />
        </>}
      </Screen>
    );
  }

  if (!android) {
    return (
      <Screen>
        <ScreenTitle title="Preview Zen Mode" description="This preview shows the Android controls. It cannot limit apps or lock settings." />
        <PrimaryButton title="Explore the preview" disabled={saving} onPress={finishSetup} />
        <SecondaryButton title="Privacy" onPress={() => router.navigate('/privacy')} />
        <ErrorNote message={error} />
      </Screen>
    );
  }

  if (flow.step === 'mode') {
    const mode = flow.mode;
    return (
      <Screen key="mode">
        <ScreenTitle title="Set up Zen Mode" description="Choose who controls changes. Then choose apps, daily caps and stop times." />
        <View accessibilityRole="radiogroup" accessibilityLabel="Setup mode" className="gap-3">
          {SETUP_MODES.map((option) => (
            <ChoiceCard key={option.mode} title={option.title} detail={option.detail} selected={mode === option.mode} onPress={() => moveTo({ step: 'mode', mode: option.mode })} />
          ))}
        </View>
        <PrimaryButton title="Continue" disabled={!mode} onPress={() => {
          if (mode === 'customize') moveTo({ step: 'starting-rules' });
          else if (mode) moveTo({ step: 'apps', mode });
        }} />
        <SecondaryButton title="Privacy" onPress={() => router.navigate('/privacy')} />
      </Screen>
    );
  }

  if (flow.step === 'starting-rules') {
    const choice = flow.choice;
    return (
      <Screen key="starting-rules">
        <ScreenTitle title="Starting rules" />
        <ChipGroup label="Starting rules" options={STARTING_RULES} selected={choice} onSelect={(value) => moveTo({ step: 'starting-rules', choice: value })} />
        {choice === 'recommended' ? (
          <View className="gap-1.5">
            {RECOMMENDED_DEFAULTS_SUMMARY.map((line) => (
              <View key={line} className="flex-row gap-2">
                <Check color={colors.accent} size={15} style={{ marginTop: 2 }} />
                <Text className="flex-1 text-support text-muted">{line}</Text>
              </View>
            ))}
          </View>
        ) : choice === 'customize' ? <Text className="text-support text-muted">Protection stays paused while you choose rules.</Text> : null}
        <ErrorNote message={error} />
        <PrimaryButton title="Continue" disabled={!choice || saving} onPress={() => { if (choice) return continueSetup({ mode: choice }); }} />
        <SecondaryButton title="Back" onPress={() => moveTo({ step: 'mode', mode: 'customize' })} />
      </Screen>
    );
  }

  if (flow.step === 'apps') {
    const revise = (next: GuidedChoices) => {
      if (working.current) return;
      setChoices(next);
      void saveDraft(next).catch(() => setError('Could not save your draft. Review limits to try again.'));
    };
    const update = (name: string, value: ReturnType<typeof newVisit> | null) => {
      const apps = { ...choices.apps };
      if (value) apps[name] = value;
      else delete apps[name];
      revise({ ...choices, apps });
    };
    const empty = !Object.keys(choices.apps).length;
    return (
      <Screen key="apps">
        <ScreenTitle title="Choose apps" description="Only time in the foreground counts toward the daily cap. A visit ends at the chosen time even if you leave. Existing limits stay in place." />
        {SUPPORTED_APPS.map(({ key, label, packageName }) => {
          const availability = getSupportedAppAvailability(targets, key);
          const visit = choices.apps[packageName];
          return <View key={key} className="gap-3">
            <ChoiceCard title={label} disabled={availability !== 'installed'} selected={!!visit}
              detail={availability !== 'installed' ? availability : visit ? 'Included' : 'Tap to include'}
              onPress={() => update(packageName, visit ? null : newVisit())} />
            {visit ? <Card className="gap-3">
              {(['dailyMinutes', 'sessionMinutes', 'cooldownMinutes'] as const).map(field =>
                <ChipGroup key={field} label={{ dailyMinutes: 'Daily cap', sessionMinutes: 'Longest visit', cooldownMinutes: 'Rest after a visit' }[field]}
                  options={({ dailyMinutes: [15, 30, 60, 120], sessionMinutes: [1, 5, 10, 15], cooldownMinutes: [0, 5, 15, 60] })[field].map(value => ({ value, label: value ? value + 'm' : 'None' }))}
                  selected={visit[field]} onSelect={value => update(packageName, { ...visit, [field]: value })} />)}
              {key === 'x' ? <ChoiceCard title="Count all of X" selected={choices.allX} detail="Messages, search, posts and videos count toward the X timer. The default is five minutes followed by an hour off. Existing settings stay in place." onPress={() => revise({ ...choices, allX: !choices.allX })} /> : null}
            </Card> : null}
          </View>;
        })}
        <ChoiceCard title="Block adult sites" detail="Check addresses in supported browsers against the local block list." selected={choices.sites} onPress={() => revise({ ...choices, sites: !choices.sites })} />
        {empty ? <Text className="text-body text-muted">Choose an installed app to add a lock, or go back and choose Customize to finish later.</Text> : null}
        <ErrorNote message={error} />
        <PrimaryButton title="Review limits" disabled={empty || saving} onPress={() => run(async () => {
          await saveDraft(choices);
          moveTo({ step: 'lock', mode: flow.mode });
        }, 'Could not save your choices.')} />
        <SecondaryButton title="Back" onPress={() => moveTo({ step: 'mode', mode: flow.mode })} />
      </Screen>
    );
  }

  if (flow.step === 'lock') {
    const { mode, lock } = flow;
    const selectLock = (next: SetupLock) => {
      if (next.kind === 'time') setPreviewTime(Date.now());
      moveTo({ step: 'lock', mode, lock: next });
    };
    return (
      <Screen key="lock">
        <ScreenTitle title="Lock settings" description={mode === 'kids' ? 'A parent passcode protects every edit. A time lock freezes all edits until expiry. Neither prevents permission changes or removal.' : 'You can tighten your limits while locked. Looser settings require your passcode or the end of the lock.'} />
        <Card className="gap-2">
          {SUPPORTED_APPS.map(({ label, packageName }) => {
            const rule = choices.apps[packageName];
            return rule ? <Text className="text-body text-copy" key={packageName}>{label} · {rule.dailyMinutes}m daily · up to {rule.sessionMinutes}m per visit · {rule.cooldownMinutes}m rest</Text> : null;
          })}
          <Text className="text-support text-muted">Existing rules stay in place. {choices.sites ? 'Adult sites will be blocked.' : 'Site settings stay unchanged.'}</Text>
        </Card>
        <View accessibilityRole="radiogroup" accessibilityLabel="Lock type" className="gap-3">
          <ChoiceCard title="Passcode" detail={mode === 'kids' ? 'Recommended for parent approval on every edit.' : 'Enter the passcode to loosen rules.'} selected={lock?.kind === 'passcode'} onPress={() => {
            if (lock?.kind !== 'passcode') selectLock({ kind: 'passcode', passcode: '', confirmation: '' });
          }} />
          <ChoiceCard title="Time lock" detail="Anyone can edit after the lock ends." selected={lock?.kind === 'time'} onPress={() => {
            if (lock?.kind !== 'time') selectLock({ kind: 'time', days: 7 });
          }} />
        </View>
        {lock?.kind === 'passcode' ? (
          <Card className="gap-3">
            <Text className="text-support text-muted">Use at least 6 characters.</Text>
            <PasscodeInput label="Passcode" value={lock.passcode} onChangeText={(passcode) => selectLock({ ...lock, passcode })} />
            <PasscodeInput label="Confirm passcode" value={lock.confirmation} onChangeText={(confirmation) => selectLock({ ...lock, confirmation })} />
          </Card>
        ) : null}
        {lock?.kind === 'time' ? (
          <View className="gap-2"><Text className="text-support text-muted">If locked now, opens {new Date(previewTime + lock.days * 86400000).toLocaleString()}</Text><ChipGroup label="Lock length" options={LOCK_DAY_OPTIONS.map((days) => ({ value: days, label: `${days}d` }))} selected={lock.days} onSelect={(days) => selectLock({ kind: 'time', days })} /></View>
        ) : null}
        <ErrorNote message={error} />
        <PrimaryButton title="Continue" disabled={!lock || saving} onPress={() => { if (lock) return continueSetup({ mode, lock, choices }); }} />
        <SecondaryButton title="Back" onPress={() => moveTo({ step: 'apps', mode })} />
      </Screen>
    );
  }

  if (flow.step === 'family-link') {
    return (
      <Screen key="family-link">
        <ScreenTitle title="Keep Zen Mode on" />
        <Text className="text-body text-muted">Use Google Family Link to restrict your child from uninstalling Zen Mode or turning off its accessibility access.</Text>
        <SecondaryButton title="Open Google Family Link" disabled={saving} onPress={() => run(
          () => openURL('https://families.google/familylink/'),
          'Could not open Google Family Link.',
        )} />
        <ErrorNote message={error} />
        <PrimaryButton title="Finish setup" disabled={saving} onPress={finishSetup} />
      </Screen>
    );
  }

  const { plan, requested } = flow;
  const openAccess = () => {
    if (!consented) return setError('Read the note above and tick the box first.');
    return run(async () => {
      await acceptSetupConsent();
      moveTo({ step: 'access', plan, requested: true });
      await openAccessibilitySettings();
    }, 'Could not open Android settings.');
  };
  const back = () => {
    if ('lock' in plan) moveTo({ step: 'lock', mode: plan.mode, lock: plan.lock });
    else if (plan.mode !== 'restore') moveTo({ step: 'starting-rules', choice: plan.mode });
  };
  const selectionDisabled = saving || requested;
  const checkAccessTitle = timeLockDays === null
    ? 'Check Android access again'
    : `Lock for ${timeLockDays} ${timeLockDays === 1 ? 'day' : 'days'} and finish`;

  return (
    <Screen key="access">
      <ScreenTitle title="Set up Android access" />
      {plan.mode === 'restore' ? <Text className="text-body text-muted">Grant access again to use your saved rules and settings lock.</Text> : null}
      <Card>
        <View className="flex-row items-center">
          <Eye color={colors.accent} size={18} />
          <Text accessibilityRole="header" className="ml-2.5 text-item font-semibold text-copy">Accessibility access</Text>
        </View>
        <Text className="mt-3 text-body text-muted">
          Zen Mode uses accessibility access to see supported feeds, the current app, and browser addresses when site blocking is on. It uses this information to apply your rules. Screen text and addresses stay on your phone.
        </Text>
        <Pressable accessibilityRole="button" accessibilityState={{ expanded: showDetails, disabled: saving }} disabled={saving} onPress={() => setShowDetails((value) => !value)} className="mt-1 min-h-[48px] justify-center self-start">
          <Text className="text-support font-semibold text-accent">{showDetails ? 'Hide access details' : 'More about this access'}</Text>
        </Pressable>
        {showDetails ? <Text className="mb-1 text-support text-muted">When you add an app limit or timed visit, Zen Mode lists launchable apps on this device so you can choose one. It stores guard settings and local usage and detection summaries, not visited addresses, screen text, or the installed-app inventory. It does not inspect browser page content.</Text> : null}
        <Pressable
          accessibilityRole="checkbox"
          accessibilityState={{ checked: consented, disabled: selectionDisabled }}
          className={`mt-3 min-h-[48px] flex-row items-center rounded-2xl border px-3.5 ${consented ? 'border-accent bg-accentBg' : 'border-line2 bg-panel2'} ${selectionDisabled ? 'opacity-40' : 'active:opacity-70'}`}
          disabled={selectionDisabled}
          onPress={() => setConsented((value) => !value)}>
          <View className={`h-5 w-5 items-center justify-center rounded-md border-2 ${consented ? 'border-accent bg-accent' : 'border-muted'}`}>
            {consented ? <Check color={colors.onAccent} size={14} strokeWidth={3} /> : null}
          </View>
          <Text className="ml-3 flex-1 py-3 text-body font-medium text-copy">I understand, and I agree to this use.</Text>
        </Pressable>
      </Card>

      <ErrorNote message={error} />
      {requested ? <Text className="text-support text-muted">Setup is pending until Zen Mode confirms Android accessibility access. If you did not grant it, open Settings and try again.</Text> : null}
      <View className="gap-3">
        <PrimaryButton
          title={saving ? 'Checking access…' : requested ? checkAccessTitle : 'Continue to Android access'}
          disabled={saving}
          onPress={requested ? checkAccess : openAccess}
        />
        {requested ? <SecondaryButton title="Open Android settings" disabled={saving} onPress={() => run(openAccessibilitySettings, 'Could not open Android settings.')} /> : null}
        {!requested && plan.mode !== 'restore' ? <SecondaryButton title="Back" disabled={saving} onPress={back} /> : null}
        <SecondaryButton title="Privacy" disabled={saving} onPress={() => router.navigate('/privacy')} />
      </View>
      {!requested && (plan.mode === 'kids' || plan.mode === 'focus') ? (
        <Card className="gap-3">
          <Text accessibilityRole="header" className="text-item font-semibold text-copy">Watch 1 video on YouTube</Text>
          <Text className="text-body text-muted">Optional Android Notification access supports Watch 1 video and can pause or stop playback when Zen Mode exits an app. Android can share all notifications with Zen Mode. Zen Mode processes media session information on this device and never saves or sends it.</Text>
          <SecondaryButton title="Open Notification access" disabled={saving} onPress={() => run(openYouTubeNotificationSettings, 'Could not open Android Notification access.')} />
        </Card>
      ) : null}
    </Screen>
  );
}
