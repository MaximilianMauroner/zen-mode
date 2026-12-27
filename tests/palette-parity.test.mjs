import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const palette = JSON.parse(readFileSync(new URL('../src/theme/palette.json', import.meta.url), 'utf8'));
const colorsXml = readFileSync(
  new URL('../modules/zen-guard/android/src/main/res/values/zen_guard_colors.xml', import.meta.url),
  'utf8',
);

const nativeName = (token) => `zen_${token.replace(/[A-Z]/g, (letter) => `_${letter.toLowerCase()}`)}`;

test('native overlay colors mirror src/theme/palette.json', () => {
  const native = Object.fromEntries(
    [...colorsXml.matchAll(/<color name="([^"]+)">([^<]+)<\/color>/g)].map(([, name, value]) => [name, value.toUpperCase()]),
  );
  const expected = Object.fromEntries(Object.entries(palette).map(([token, value]) => [nativeName(token), value.toUpperCase()]));
  assert.deepEqual(
    native,
    expected,
    'Change src/theme/palette.json and zen_guard_colors.xml together so the overlays match the app.',
  );
});

test('control borders have at least 3:1 contrast on panels', () => {
  function luminance(hex) {
    const [r, g, b] = hex.slice(1).match(/../g).map((pair) => {
      const c = parseInt(pair, 16) / 255;
      return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
    });
    return 0.2126 * r + 0.7152 * g + 0.0722 * b;
  }
  const ratio = (luminance(palette.line2) + 0.05) / (luminance(palette.panel) + 0.05);
  assert.ok(ratio >= 3, `Border contrast was ${ratio}:1`);
});
