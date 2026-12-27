import { useFocusEffect } from 'expo-router';
import { useCallback } from 'react';
import { Platform } from 'react-native';
import { getRuleSnapshot } from './native';
import { useScreenRead } from './use-protection-read';

async function budgets() {
  // App limits are only counted on Android; the preview module cannot read them.
  if (Platform.OS !== 'android') return { kind: 'ready' as const, value: null };
  return { kind: 'ready' as const, value: await getRuleSnapshot() };
}

/** App limit usage for Today, read again when the next visit, rest or day ends. */
export function useTodaySnapshot() {
  const { read, refresh } = useScreenRead(budgets, 'App time is unavailable.');
  const snapshot = read.kind === 'ready' ? read.value : null;
  useFocusEffect(useCallback(() => {
    if (!snapshot) return;
    const boundaries = [
      new Date(snapshot.now).setHours(24, 0, 0, 0),
      ...snapshot.intents.flatMap((visit) => [visit.endsAt, visit.restUntil]),
      ...snapshot.rolling.map((rule) => rule.availableAt),
    ];
    const next = Math.min(...boundaries.filter((at): at is number => !!at && at > snapshot.now));
    const timer = setInterval(() => {
      if (Date.now() >= next) void refresh();
    }, next - snapshot.now <= 60_000 ? 1000 : 15_000);
    return () => clearInterval(timer);
  }, [snapshot, refresh]));
  return { snapshot, failed: read.kind === 'failed', refresh };
}
