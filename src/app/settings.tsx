import { useRef, useState } from 'react';
import { Platform, RefreshControl, Switch, Text, View } from 'react-native';
import Constants from 'expo-constants';
import { router } from 'expo-router';

import { DangerButton, PrimaryButton, SecondaryButton } from '@/components/ui/button';
import { ChoiceCard } from '@/components/ui/choice';
import { Row, RowGroup } from '@/components/ui/card';
import { GuardNotes } from '@/components/ui/guard-notes';
import { Screen, ScreenHeader } from '@/components/ui/screen';
import { useWeakeningGate, WeakeningGateDialog } from '@/components/ui/weakening-gate';
import { sendReport } from '@/features/feedback/reports';
import { protectionStatusLabel } from '@/features/protection/setup-policy';
import { getFeedPresentation } from '@/features/protection/feed-presentation';
import { authorizeWeakening } from '@/features/protection/authorize-weakening';
import { actionFailure, IDLE_ACTION, isReading, readValue, RUNNING_ACTION, type ActionState } from '@/features/protection/control-state';
import { useGuardStatusFocus, useSharedGuardStatus } from '@/features/protection/guard-status-context';
import { diagnosticsAvailable, getZenGuardStatus, openAccessibilitySettings, openInstagram, openYouTube, openYouTubeNotificationSettings, openX, setNativeProtectionEnabled, setEndScreen, setShowRemainingTime } from '@/features/protection/native';
import { colors } from '@/theme/colors';

/** System controls stay separate from feed settings and whole-app budgets. */
export default function SettingsScreen() {
  const { read, refresh } = useSharedGuardStatus();
  useGuardStatusFocus();
  const status = readValue(read);
  const loading = isReading(read);
  const [action, setAction] = useState<ActionState>(IDLE_ACTION);
  const busy = action.kind === 'running';
  const busyRef = useRef(false);
  const gate = useWeakeningGate();
  const runAction = (task: () => Promise<void>) => {
    if (busyRef.current) return;
    busyRef.current = true;
    setAction(RUNNING_ACTION);
    void task().then(
      () => setAction(IDLE_ACTION),
      (cause: unknown) => setAction(actionFailure(cause, 'The action could not finish.')),
    ).finally(() => { busyRef.current = false; });
  };
  const statusKnown = Boolean(status?.available);
  const protectionLabel = status?.available ? protectionStatusLabel(status) : loading ? 'Checking' : 'Unavailable';
  const shortsDetection = !status?.available
    ? { detail: loading ? 'Reading the current status.' : 'Status unavailable', statusLabel: loading ? 'Checking' : 'Unavailable' }
    : { detail: `${status.detectionCount} detections recorded`, statusLabel: status.lastDetectionAt > 0 ? 'Found' : 'Waiting' };
  const instagramChecks = !status?.available
    ? { detail: loading ? 'Reading the current status.' : 'Status unavailable', statusLabel: loading ? 'Checking' : 'Unavailable' }
    : { detail: 'Messages and a Reel opened from a message', statusLabel: `${Number((status.instagramSignalMask & 1) !== 0) + Number((status.instagramSignalMask & 2) !== 0)}/2` };
  const disabled = busy || loading || !status?.available;
  const changeProtection = () => runAction(async () => {
    const fresh = await getZenGuardStatus();
    if (!fresh.available) return;
    await authorizeWeakening(fresh.protectionEnabled, fresh.protectionEnabled ? 'pause protection' : 'resume protection', gate.request, async () => {
      const current = await getZenGuardStatus();
      if (current.protectionEnabled !== fresh.protectionEnabled) throw new Error('Protection changed. Review it and try again.');
      await setNativeProtectionEnabled(!current.protectionEnabled);
    });
    await refresh();
  });

  return (
    <Screen refreshControl={<RefreshControl refreshing={loading} onRefresh={() => { if (!busy) void refresh(); }} tintColor={colors.accent} />}>
      <ScreenHeader title="Settings" onBack={() => router.back()} backDisabled={busy} />
      <RowGroup>
        <Row label="Android access" detail="Needed to apply your rules. Tap to open Android settings." statusLabel={statusKnown ? status?.serviceEnabled ? 'Granted' : 'Needed' : loading ? 'Checking' : 'Unavailable'} tone={statusKnown && status?.serviceEnabled ? 'accent' : 'neutral'} disabled={disabled} onPress={() => runAction(openAccessibilitySettings)} />
        {status?.available ? <Row label="Notification access" detail="Optional Android Notification access supports Watch 1 video and can pause or stop playback when Zen Mode exits an app. Android can share all notifications with Zen Mode. Zen Mode processes media session information on this device and never saves or sends it." statusLabel={status.youtubeNotificationAccessGranted ? 'Granted' : 'Off'} tone={status.youtubeNotificationAccessGranted ? 'accent' : 'neutral'} disabled={disabled} onPress={() => runAction(openYouTubeNotificationSettings)} /> : null}
        <Row label="Protection" detail={!statusKnown ? 'The current status could not be read.' : !status?.serviceEnabled ? 'Rules cannot run without Android access.' : protectionLabel === 'Reconnecting' ? 'Android access is granted. Waiting for the service to reconnect.' : status.protectionEnabled ? 'Applies configured rules. Feed status is shown below.' : 'Rules are saved but are not being applied.'} statusLabel={protectionLabel} tone={protectionLabel === 'Running' ? 'accent' : 'neutral'} />
      </RowGroup>
      {statusKnown && !status?.serviceEnabled ? (
        <PrimaryButton title="Open Android settings" disabled={disabled} onPress={() => runAction(openAccessibilitySettings)} />
      ) : status?.protectionEnabled ? (
        <DangerButton title={busy ? 'Working…' : 'Pause protection'} disabled={disabled} onPress={changeProtection} />
      ) : status?.available ? (
        <PrimaryButton title={busy ? 'Working…' : 'Resume protection'} disabled={disabled} onPress={changeProtection} />
      ) : null}
      <GuardNotes reads={[read]} action={action} />
      <WeakeningGateDialog gate={gate} />
      {action.kind === 'refused' || action.kind === 'failed' ? <SecondaryButton title="Manage lock" disabled={busy} onPress={() => router.navigate('/lock')} /> : null}
      {read.kind === 'failed' ? <SecondaryButton title="Try again" disabled={busy || loading} onPress={() => void refresh()} /> : null}
      <RowGroup>
        <View className="min-h-14 flex-row items-center justify-between gap-4 py-3">
          <View className="flex-1">
            <Text className="text-item font-semibold text-copy">See remaining time</Text>
            <Text className="mt-0.5 text-support text-muted">Show a translucent countdown over the current app while a time limit is active.</Text>
          </View>
          <Switch
            accessibilityLabel="See remaining time"
            accessibilityState={{ checked: status?.showRemainingTime === true, disabled }}
            disabled={disabled}
            value={status?.showRemainingTime === true}
            onValueChange={(value) => runAction(async () => { await authorizeWeakening(false, 'change the countdown display', gate.request, () => setShowRemainingTime(value)); await refresh(); })}
            trackColor={{ false: colors.track, true: colors.accent }}
            thumbColor={status?.showRemainingTime ? colors.onAccent : colors.copy}
          />
        </View>
      </RowGroup>
      <View className="gap-3">
        <Text accessibilityRole="header" className="text-title font-semibold text-copy">End screen</Text>
        <Text className="text-body text-muted">Choose what appears when a visit or daily limit ends.</Text>
        <View accessibilityRole="radiogroup" accessibilityLabel="End screen" className="gap-2">
          {([
            { value: 'off', label: 'Off', detail: 'The app closes with no screen.' },
            { value: 'kids', label: 'Kids', detail: 'Show a friendly full screen.' },
            { value: 'focus', label: 'Focus', detail: 'Show the usual card.' },
          ] as const).map(({ value, label, detail }) => (
            <ChoiceCard key={value} title={label} detail={detail} selected={status?.endScreen === value} disabled={disabled} onPress={() => runAction(async () => { await authorizeWeakening(false, 'change the end screen', gate.request, () => setEndScreen(value)); await refresh(); })} />
          ))}
        </View>
      </View>
      <View className="gap-3">
        <Text accessibilityRole="header" className="text-title font-semibold text-copy">Guard details</Text>
        <RowGroup>
          <Row label="Shorts detection" {...shortsDetection} />
          <Row label="YouTube Shorts" {...getFeedPresentation(status, 'shorts', loading)} />
          <Row label="YouTube home feed" {...getFeedPresentation(status, 'youtubeHome', loading)} />
          <Row label="Instagram checks" {...instagramChecks} />
          <Row label="Instagram Reels" {...getFeedPresentation(status, 'reels', loading)} />
          <Row label="Instagram home feed" {...getFeedPresentation(status, 'home', loading)} />
          <Row label="Instagram Explore" {...getFeedPresentation(status, 'explore', loading)} />
          <Row label={status?.allOfX ? "Time in X" : "X home feed"} {...getFeedPresentation(status, 'xHome', loading)} />
          <Row label="X videos" {...getFeedPresentation(status, 'xVideos', loading)} />
        </RowGroup>
      </View>
      <View className="gap-3">
        <Text accessibilityRole="header" className="text-title font-semibold text-copy">About</Text>
        <RowGroup>
          <Row label="Zen Mode" detail="Version installed on this device" value={[Constants.expoConfig?.version ?? 'Unknown', Constants.expoConfig?.extra?.commit].filter(Boolean).join(' · ')} />
          <Row label="View statistics" disabled={busy} onPress={() => router.navigate('/stats')} />
          <Row label="Privacy" disabled={busy} onPress={() => router.navigate('/privacy')} />
          {diagnosticsAvailable ? <Row label="Diagnostic recording" detail="Record and review local guard events" disabled={busy} onPress={() => router.navigate('/diagnostics')} /> : null}
          {(diagnosticsAvailable || (Platform.OS === 'android' && sendReport)) ? <Row label="Report a problem or idea" disabled={busy} onPress={() => router.navigate('/report')} /> : null}
        </RowGroup>
      </View>
      <View className="gap-3">
        <Text accessibilityRole="header" className="text-title font-semibold text-copy">App openers</Text>
        <RowGroup>
          <Row label="Check YouTube app opener" disabled={disabled} onPress={() => runAction(openYouTube)} />
          <Row label="Check Instagram app opener" disabled={disabled} onPress={() => runAction(openInstagram)} />
          <Row label="Check X app opener" disabled={disabled} onPress={() => runAction(openX)} />
        </RowGroup>
      </View>
    </Screen>
  );
}
