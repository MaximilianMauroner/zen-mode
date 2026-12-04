import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import test from 'node:test';

const source = new URL('../modules/zen-guard/android/src/main/java/com/maxmauroner/zenguard/', import.meta.url);

test('policy state machines stay plain Kotlin, apart from Android events, nodes, and overlays', () => {
  const machines = readdirSync(source).filter((name) => name.endsWith('StateMachine.kt'));
  assert.ok(machines.length >= 3, 'Expected the Enforcement, Instagram, and X state machines.');
  for (const name of machines) {
    const kotlin = readFileSync(new URL(name, source), 'utf8');
    assert.doesNotMatch(
      kotlin,
      /^import android\.|AccessibilityNodeInfo|AccessibilityEvent|WindowManager|Overlay/m,
      `${name} must decide from plain inputs. Parse accessibility events in a detector and draw in an overlay class, then pass the result in.`,
    );
  }
});
