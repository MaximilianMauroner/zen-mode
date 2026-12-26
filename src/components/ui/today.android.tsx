import { Column, Host, Row, Text } from '@expo/ui/jetpack-compose';
import { background, clickable, fillMaxWidth, padding, weight, width as fixedWidth } from '@expo/ui/jetpack-compose/modifiers';
import { router, useFocusEffect } from 'expo-router';
import { useCallback, useState } from 'react';
import { View, useWindowDimensions } from 'react-native';
import { getEarnPresentation } from '@/features/protection/app-rule-presentation';
import { getFeedPresentation } from '@/features/protection/feed-presentation';
import { clock, getHomeFeedTimeLabel } from '@/features/protection/home-feed-time';
import { getRuleSnapshot } from '@/features/protection/native';
import { SUPPORTED_APPS } from '@/features/protection/target-availability';
import { useScreenRead } from '@/features/protection/use-protection-read';
import { colors } from '@/theme/colors';
import type { TodayProps } from './today';

const time = (date: number) => new Date(date).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
async function budgets() {
  return { kind: 'ready' as const, value: await getRuleSnapshot() };
}

export function Today({ status, onFeed }: TodayProps) {
  const { read, refresh } = useScreenRead(budgets, 'App time is unavailable.');
  const [selected, select] = useState('');
  const { width, fontScale } = useWindowDimensions();
  const [measured, measure] = useState(0);
  const split = width / fontScale >= 720;
  const snapshot = read.kind === 'ready' ? read.value : null;
  useFocusEffect(useCallback(() => {
    if (!snapshot) return;
    const boundaries = [
      new Date(snapshot.now).setHours(24, 0, 0, 0),
      ...snapshot.intents.flatMap(visit => [visit.endsAt, visit.restUntil]),
      ...snapshot.rolling.map(rule => rule.availableAt),
    ];
    const next = Math.min(...boundaries.filter((at): at is number => !!at && at > snapshot.now));
    const timer = setInterval(() => {
      if (Date.now() >= next) void refresh();
    }, next - snapshot.now <= 60_000 ? 1000 : 15_000);
    return () => clearInterval(timer);
  }, [snapshot, refresh]));
  if (read.kind !== 'ready') return <Host matchContents><Text color={colors.copy} modifiers={[clickable(refresh)]}>
    {read.kind === 'failed' ? 'App time unavailable. Tap to retry.' : 'Checking app time…'}
  </Text></Host>;
  const { limits: caps, intents: visits, rolling, earn, now } = read.value;
  const names = new Map([...caps, ...visits, ...rolling, ...earn].map(app => [app.packageName, app.label]));
  for (const app of SUPPORTED_APPS) {
    if (status.appAvailability?.[app.key] !== 'absent') names.set(app.packageName, app.label);
  }
  const rows = [...names].map(([name, label]) => {
    const key = SUPPORTED_APPS.find(a => a.packageName === name)?.key;
    const cap = caps.find(a => a.packageName === name);
    const visit = visits.find(a => a.packageName === name);
    const window = rolling.find(a => a.packageName === name);
    const credit = earn.find(a => a.packageName === name);
    const limits: { ms: number; text: string }[] = [];
    const pauses: number[] = [];
    if (cap) {
      const ms = cap.minutes * 60000 - cap.usedMs;
      if (ms <= 0) pauses.push(new Date(now).setHours(24, 0, 0, 0));
      limits.push({ ms, text: ms <= 0 ? 'Daily cap reached' : clock(ms) + ' left today' });
    }
    if (visit?.restUntil) pauses.push(visit.restUntil);
    if (visit?.endsAt) limits.push({ ms: visit.endsAt - now, text: 'Visit ends at ' + time(visit.endsAt) });
    if (window) {
      const ms = window.allowanceMinutes * 60000 - window.usedMs;
      if (window.availableAt) pauses.push(window.availableAt);
      limits.push({ ms, text: clock(ms) + ' left in ' + window.windowMinutes + 'm' });
    }
    if (credit && !credit.suspendedByCycle) limits.push({ ms: credit.balanceMs, text: clock(credit.balanceMs) + ' earned in ' + credit.habitLabel });
    if (key === 'x') {
      const text = getHomeFeedTimeLabel(status, 'x');
      if (text) limits.push({ ms: status.xHomeMinutes * 60000 - status.xHomeUsedMs, text });
      if (text && status.xHomeBreakRemainingMs > 0) pauses.push(now + status.xHomeBreakRemainingMs);
    }
    const lines = limits.sort((a,b) => a.ms - b.ms).map(item => item.text);
    if (pauses.length) {
      const until = Math.max(...pauses);
      lines.unshift('Available ' + (until >= new Date(now).setHours(24,0,0,0) ? 'tomorrow ' : '') + time(until));
    }
    if (credit?.suspendedByCycle) lines.push(getEarnPresentation(credit).summary);
    if (visit) lines.push('Up to ' + visit.sessionMinutes + 'm per visit, ' + visit.cooldownMinutes + 'm rest');
    const feed = (id: Parameters<typeof getFeedPresentation>[1]) => getFeedPresentation(status, id, false).statusLabel;
    if (key === 'x') lines.push('Videos · ' + feed('xVideos'));
    if (key === 'instagram') lines.push('Reels · ' + feed('reels'), 'Home · ' + (getHomeFeedTimeLabel(status, 'instagram') ?? feed('home')), 'Explore · ' + feed('explore'));
    if (key === 'youtube') lines.push('Shorts · ' + feed('shorts'), 'Home · ' + feed('youtubeHome'));
    return { name, label, key, lines };
  });
  const active = rows.find(row => row.name === selected) ?? (split ? rows[0] : undefined);
  const detail = (row: typeof rows[number]) => <Column modifiers={[background(colors.panel2), padding(16, 12, 16, 8)]}>
    {row.lines.map(line => <Text key={line} color={colors.copy} style={{ fontSize: 16 }}>{line}</Text>)}
    <Text color={colors.accent} modifiers={[fillMaxWidth(), clickable(() => router.navigate({ pathname: '/limits', params: { target: row.name, label: row.label } })), padding(0, 16, 0, 16)]}>Edit app limits</Text>
    {row.key ? <Text color={colors.accent} modifiers={[fillMaxWidth(), clickable(() => { if (row.key) onFeed(row.key); }), padding(0, 16, 0, 16)]}>
      {row.key === 'x' ? 'Time in X and videos' : 'Edit feed controls'}
    </Text> : null}
  </Column>;
  return <View style={{ width: '100%' }} onLayout={event => measure(event.nativeEvent.layout.width)}>
    <Host matchContents={{ vertical: true }} colorScheme="dark" style={{ width: '100%' }}>
    <Column modifiers={[fixedWidth(measured || Math.min(width, 896) - 40)]}>
      <Text color={colors.copy} style={{ fontSize: 28, fontWeight: '600' }}>Today</Text>
      {!rows.length ? <Text color={colors.muted}>Choose an app in App limits to start.</Text> : null}
      <Row modifiers={[fillMaxWidth()]}>
        <Column modifiers={[weight(1)]}>
          {rows.map(row => <Column key={row.name} modifiers={[fillMaxWidth()]}>
            <Column modifiers={[fillMaxWidth(), background(active === row ? colors.panel2 : colors.panel), clickable(() => select(selected === row.name ? '' : row.name)), padding(16, 14, 16, 14)]}>
              <Text color={colors.copy} style={{ fontSize: 18, fontWeight: '600' }}>{row.label}</Text>
              {active !== row || split ? <Text color={colors.accent} style={{ fontSize: 16 }}>{row.lines[0] ?? 'Choose limits'}</Text> : null}
            </Column>
            {!split && active === row ? detail(row) : null}
          </Column>)}
        </Column>
        {split && active ? <Column modifiers={[weight(1)]}>{detail(active)}</Column> : null}
      </Row>
    </Column>
  </Host></View>;
}
