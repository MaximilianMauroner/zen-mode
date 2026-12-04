import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, normalize } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('..', import.meta.url));
const docs = execFileSync('git', ['ls-files', '*.md'], { cwd: root, encoding: 'utf8' }).split('\n').filter(Boolean);
const REPO_PATH = /`((?:src|tests|scripts|modules|docs|plugins|patches|assets|targets|\.github|\.agents)\/[^`\s*<>{}]+)`/g;
const LINK = /\]\(([^)\s]+)\)/g;

test('markdown links and backticked repo paths point at files that exist', () => {
  const missing = [];
  for (const doc of docs) {
    const text = readFileSync(join(root, doc), 'utf8');
    for (const [, target] of text.matchAll(LINK)) {
      if (/^[a-z]+:|^#/i.test(target)) continue;
      const path = normalize(join(dirname(doc), decodeURIComponent(target.split('#')[0])));
      if (!existsSync(join(root, path))) missing.push(`${doc}: link ${target}`);
    }
    for (const [, path] of text.matchAll(REPO_PATH)) {
      const clean = path.replace(/[:#].*$/, '').replace(/[.,)]+$/, '');
      if (clean.startsWith('.agents/artifacts/')) continue;
      if (!existsSync(join(root, clean))) missing.push(`${doc}: path ${path}`);
    }
  }
  assert.deepEqual(missing, [], 'Fix or delete each stale reference. Prose that points at a missing file is wrong.');
});

test('versioned Expo docs links match the installed Expo SDK', () => {
  const sdk = JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).dependencies.expo.match(/\d+/)[0];
  const stale = docs.flatMap((doc) =>
    [...readFileSync(join(root, doc), 'utf8').matchAll(/docs\.expo\.dev\/versions\/v(\d+)\.0\.0/g)]
      .filter(([, version]) => version !== sdk)
      .map(([link]) => `${doc}: ${link}`),
  );
  assert.deepEqual(stale, [], `Point Expo docs links at v${sdk}.0.0, the SDK in package.json.`);
});
