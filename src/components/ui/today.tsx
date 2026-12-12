import type { FeedDrawer } from './feed-controls-drawer';
import type { ZenGuardStatus } from '@/features/protection/native';

export type TodayProps = { status: ZenGuardStatus; onFeed: (feed: FeedDrawer) => void };
export function Today(_props: TodayProps) { return null; }
