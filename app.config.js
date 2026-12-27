const { execFileSync } = require('node:child_process');

function commit() {
  try {
    const sha = process.env.CHECKED_SHA || execFileSync('git', ['rev-parse', 'HEAD'], { cwd: __dirname, stdio: ['ignore', 'pipe', 'ignore'] }).toString();
    return sha.trim().slice(0, 7);
  } catch {
    return undefined;
  }
}

// Test builds offer diagnostic recordings. Store builds do not.
module.exports = ({ config }) => ({
  ...config,
  extra: { ...config.extra, testBuild: process.env.ZEN_MODE_TEST_BUILD === '1', commit: commit() },
});
