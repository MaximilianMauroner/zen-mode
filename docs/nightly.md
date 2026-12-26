# GitHub-hosted Android nightlies

`.github/workflows/nightly.yml` builds Zen Mode on an `ubuntu-24.04` GitHub-hosted
runner on Monday, Wednesday, and Friday at midnight Europe/Vienna. The schedule
uses GitHub's IANA timezone field,
so daylight saving time does not change the local start time. Scheduled runs can
be delayed by GitHub. Manual `workflow_dispatch` uses the same gates. Only `main`
can run. Each phase has a bounded timeout and one workflow concurrency group
with `cancel-in-progress: false`.

The phase timeouts are planning budgets, not measured hosted build times.
Each release builds only the AAB that Google Play receives. Hosted releases that
also built an APK spent about 33–48 minutes in the build step.

## Credentials and activation

Configure exactly two user repository secrets:

- `EXPO_TOKEN`: Expo access to the existing project and remote signing credentials.
- `PLAY_SERVICE_ACCOUNT_JSON`: the full Google Play service-account JSON key,
  authorized to publish this app to Internal testing.

GitHub's normal `GITHUB_TOKEN` writes state through `contents: write`. No user
GitHub token secret is needed. The job uses that permission only for persistent
state. Checkout does not persist its token. No production promotion or new signing
key is part of this workflow. Existing `credentialsSource: remote`, approved
certificates, and EAS `--freeze-credentials` remain required.

The Play key is written with mode 0600 to an ephemeral runner file. It is removed
in an `always()` cleanup step. Runner disposal is the final cleanup on hard
cancellation. The raw JSON is not passed to the build step. Raw EAS logs stay in
private files and are never uploaded as artifacts. Do not print tokens, key JSON,
or EAS logs when diagnosing a run.

Before the first dispatch, the parent/operator must copy the exact current coding
ledger history to an orphan `release-state` branch in this repository, in
`ledger.json`. Do not seed from app metadata, create an empty ledger, or reset
failed attempts. The runtime refuses missing/uninitialized state. The parent owns
this one-time cutover, live secret verification, removal of the old live Mac
schedule, and the first hosted dispatch. This code change does not perform them.
The workflow becomes schedulable on merge. Missing secrets or state stop it before
reservation. Keep the old live scheduler disabled before activating hosted runs.

## Durable state and source checks

The only state authority is `MaximilianMauroner/zen-mode`, branch `release-state`,
file `ledger.json`. Both hosted and local commands read the same authority.
The existing Python transition rules remain unchanged:

- At most one attempt per Vienna calendar day.
- No second attempt for a source SHA, including after failure.
- Failed attempts consume their patch version and versionCode.
- An active reservation blocks another source until explicit reconciliation.

The adapter GETs the file from the fixed `api.github.com` endpoint. It PUTs changed
state with the previous blob SHA as a compare-and-swap condition. Status, duplicate
gates, and idempotent completion do not write unchanged state. Conflicts, HTTP
errors, and uncertain writes are not retried. A reservation result is returned
only after GitHub confirms persistence. No filesystem, cache, or artifact is an
authoritative ledger. There is no SSH persistence or legacy fallback.

Hosted releases use six fresh GitHub-hosted runners:

- `changes` has read-only repository access and only the GitHub token. It asks
  the ledger whether this SHA was already attempted. Every other job runs only
  when it was not.
- `checks` has read-only repository access, no user secrets, and no Play key file.
  It installs dependencies and runs app tests, release tests, lint, typecheck, and
  web export at the exact source SHA. It verifies the selected stable EAS version
  against that source's minimum and checks actual resources before and after checks.
- `reserve` has write access only for the ledger. A short trusted step validates
  both required user secrets without writing a Play key file. It runs no app
  dependency installs or tests. It checks the verified CLI version against the
  checked source configuration, checks actual resources, fetches `origin/main`,
  and refuses reservation if main differs from the checked SHA. It returns an
  identity only after the ledger confirms persistence.
- `build` checks out that same SHA on a fresh read-only runner. Tool setup has no
  user secrets. The EAS build step receives only Expo access, stamps the confirmed
  identity, and builds with frozen remote signing. A separate step first runs
  `pnpm install --frozen-lockfile` without release credentials so EAS can resolve app config plugins
  before its local builder starts. An install failure reaches the guarded build
  phase, which records a confirmed failure without starting EAS. EAS also installs
  dependencies inside its build workspace and runs build hooks with Expo access.
  No Play key or GitHub write token is present on this runner.
- `upload` starts on a fresh read-only runner. It downloads the immutable artifact
  ID from the build job and verifies the AAB, its reserved identity, and
  its approved signature without secrets. Only the following upload step receives
  Play access. It creates the key with mode 0600, uploads only Internal, and removes
  the key. This runner receives no Expo credentials or GitHub write token and
  never installs app dependencies or executes app code.
- `finish` has ledger write access but no user secrets. It closes only a confirmed
  terminal result. Cancellation, timeout, lost reservation responses, incomplete
  artifacts, uncertain upload results, and lost finish writes require reconciliation.

Artifacts and job outputs transfer results between these jobs. They do not replace
or initialize the durable ledger. Job dependencies gate phase entry; hosted phase
commands reject local execution and cannot bypass failed checks with a skip flag.

After confirmed persistence, reservation writes an allowlisted nonsecret
`reservation.json` receipt. A separate immutable artifact transfers it to build,
upload verification, and finish. Its name and receipt are bound to the workflow
run ID and attempt; each consumer also requires the exact checked SHA and valid
identity. Reservation JSON never crosses job outputs: multiline Play secrets can
cause GitHub to mask JSON braces and withhold those outputs. No secret is encoded
or included in the receipt. The scalar build gate remains.

Receipt initialization failures stop before EAS or Play and retain sanitized
failure evidence. Finish can close a confirmed failure only after independently
reading the valid receipt. Missing or corrupt finish receipts, lost artifact
uploads, cancellation, and uncertain outcomes leave state active for reconciliation.

Node 24, EAS CLI 20.5.1, Java 17, SDK platform/build-tools 36, and checksum-verified
bundletool 1.18.3 are configured. Action versions are pinned by full commit SHA;
checkout/setup-node/setup-java v5 and upload-artifact v6 use Node 24. The runner
checks actual free disk space and total memory. If needed it removes only unused
preinstalled .NET/Haskell/CodeQL toolchains before checking the 15 GiB disk and
8 GiB RAM minimums. Resource preflight repeats after source checks and before the EAS build so
dependency install and export cannot consume the required build space unnoticed.

Download caches use exact keys scoped to Ubuntu 24.04, runner architecture, and
the relevant tool script or dependency lock/configuration files. There are no
prefix restore keys. GitHub's branch scope prevents PR caches from being restored
on `main`; this workflow also refuses any ref other than `main`. Cache misses
run the same setup, checks, and builds. No check is skipped on a cache hit.

The credential-free `checks` job saves only SDK platform 36, build-tools 36.0.0,
the pnpm store, and npm's `_cacache` for the global EAS CLI. `build` restores those paths; `upload`
restores only the SDK paths. The build job separately caches only Gradle's
downloaded dependency files and wrapper distributions. It excludes Gradle build
and configuration caches, properties, daemon logs, EAS workspaces, release
artifacts, credentials, and signing files. Bundletool is downloaded and checksum
verified on each runner. Caches hold no ledger state or release identity.
GitHub evicts caches after seven days without access and can evict them sooner
under repository storage pressure. Verified release artifacts retain their
separate 30-day retention.

## Entry points and recovery

Hosted runs use the workflow. Existing local manual builds, status, and finish
commands remain available:

```sh
node scripts/nightly-release.mjs status
node scripts/nightly-release.mjs run
pnpm run release:status
pnpm run release:internal
```

Local `status` and manual `finish` use `GH_TOKEN`, `GITHUB_TOKEN`, or a captured
`gh auth token --hostname github.com`. The token is never printed. Local builds
use an existing `eas login` session or an optional `EXPO_TOKEN`. Hosted EAS builds
require `EXPO_TOKEN`. Local builds also require Android SDK, Java,
`ANDROID_BUNDLETOOL_JAR`, and `PLAY_SERVICE_ACCOUNT_KEY_PATH`.
If both SDK aliases are set they must match.
The local host lock remains because these commands can still run on one host.
It is a build lock, not a state store. The obsolete Mac LaunchAgent generator and
pair scheduler were removed; there is no repository compatibility scheduler.
Removing their source files does not disable an installed LaunchAgent.

Local manual builds use `nightly-local-release.mjs` behind the existing host lock.
This path remains because local builds are supported. It checks a readable full
Play key before reserving. Check children receive no Expo, GitHub, or Play variables;
EAS children receive only optional Expo access; ledger children receive GitHub
access; the separate uploader receives only the Play key path. Local verification
children also receive no release credentials.

Environment filtering does not isolate hostile code running as the same user.
Existing login files, key files, and another process's environment can remain
accessible. Local builds require a trusted host and trusted source. Only the fresh
hosted runner boundaries isolate dependency checks and build hooks from Play and
ledger write credentials.

On cancellation, timeout, a lost reserve response, or a lost finish write, inspect
the GitHub ledger and Play Internal before any new run. The reservation remains
active when completion is uncertain or cancellation is observed. Confirm that no
build/upload is still running and determine whether the reserved identity reached
Internal. Then close it explicitly:

```sh
node scripts/nightly-release.mjs finish RESERVATION_ID failed
# Use succeeded only after confirming that identity reached Internal.
```

A PUT can succeed even if its response is lost. Read status before issuing another
command; never assume an HTTP/transport error means no state change occurred.
Closing an attempt does not reuse its number, retry its SHA, or reset the daily
gate. API errors report sanitized diagnostics without response bodies or tokens.
There is no runtime `seed` command. Ledger initialization belongs to the manual
cutover, with current history preserved.

## Output and upload

The AAB must match the reserved package, version, versionCode, and existing
approved upload certificate. Bundle validation and signature checks stay unchanged.
It contains native code for ARM only (`armeabi-v7a`, `arm64-v8a`); a missing ARM or
an extra architecture stops the upload. x86-only devices and emulators are not supported.
Only the verified AAB copy and sanitized `release.json` records are retained as
GitHub artifacts for 30 days. Unverified build files and raw EAS logs are excluded.
Local artifacts default to `~/Downloads/lab4code-releases/zen-mode`; set
`RELEASE_ARTIFACTS_DIR` to change the output path.
Source-check failures before reservation retain sanitized evidence in `checks-SHA/release.json`.
Hosted phases retain separate sanitized records for checks, preflight, build, and
upload. Artifact names include the workflow run ID, run attempt, and phase.
The record includes the app, source SHA, status, failure stage, and finish time.
Pre-reservation records have no reserved identity. A duplicate-source skip does
not create a failed record.

The AAB goes directly to the fixed Google Play `internal` track with one
`completed` release. Returned versionCode must match before track mutation.
`changesInReviewBehavior=ERROR_IF_IN_REVIEW` protects an existing review; there is
no retry, production promotion, or draft fallback. Install updates through Play
Internal testing. Releases keep no APK. To get one, build the `nightly-apk` EAS
profile by hand. That APK uses the upload certificate and may not update an app
installed through Play with its app-signing certificate.

## Checks

```sh
pnpm test
pnpm run test:nightly
pnpm exec tsc --noEmit
pnpm run lint
pnpm exec expo export --platform web
```

Pure/mocked tests cover transition rules, competing Contents API writers, missing
state, unchanged writes, uncertain persistence, cancellation, pre-reservation
source checks, EAS stable minimums, artifact identity, and Internal-only upload.
No test initializes a live ledger, dispatches a release, or uses real secrets.
