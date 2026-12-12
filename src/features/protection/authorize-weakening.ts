import { commitWithLock, readLockRecord, requirePasscode } from './lock';
import { stateOf } from './lock-policy';
import type { RequestWeakeningPrompt } from './weakening-challenge';

/** Authorize one proposed edit and serialize its commit with lock changes. */
export async function authorizeWeakening(
  isWeaker: boolean,
  action: string,
  request: RequestWeakeningPrompt,
  commit?: () => Promise<void>,
): Promise<boolean> {
  const record = await readLockRecord();
  if (!isWeaker && (!record?.parent || stateOf(record, Date.now()).kind === 'open')) {
    if (commit) await commitWithLock(record, commit);
    return true;
  }
  if (record?.version === 2) {
    let verified = false;
    const verifyPasscode = async (passcode: string) => {
      await requirePasscode(passcode, record);
      verified = true;
    };
    const answer = await request({ kind: 'passcode', action, verifyPasscode });
    if (typeof answer !== 'string') return false;
    if (!verified) await verifyPasscode(answer);
    const current = await readLockRecord();
    if (current?.version !== 2 || current.salt !== record.salt || (record.kdf && current.hash !== record.hash)) {
      throw new Error('The passcode lock changed. Try again.');
    }
    if (commit) await commitWithLock(current, commit);
    return true;
  }

  if (stateOf(record, Date.now()).kind !== 'open') throw new Error('Settings are locked until the date shown in Lock.');
  if (await request({ kind: 'challenge', action }) !== true) return false;
  const current = await readLockRecord();
  if (stateOf(current, Date.now()).kind !== 'open') {
    throw new Error('Settings became locked. The change was not saved.');
  }
  if (commit) await commitWithLock(current, commit);
  return true;
}
