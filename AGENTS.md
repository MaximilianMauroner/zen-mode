# Zen Mode

Zen Mode is an Expo Router app with an Android accessibility-service module in
`modules/zen-guard/`. The app manages focus rules. The native service enforces
them, on Android only. Web is an interface preview.

Run `pnpm run verify` before you finish. The native half needs `ANDROID_HOME`
and generates `android/` when it is missing. Say which checks you could not run.
Lint and test failures name the fix for layer, native-module, network, palette,
and Android manifest rules.

## Judgment the checks cannot make

- Read the Expo docs for the installed SDK
  (https://docs.expo.dev/versions/v57.0.0/) before you use an Expo API.
- Feed detection is conservative. When a supported app surface is unknown or
  ambiguous, do not enforce. Keep the setup and observation checks that stop
  enforcement until a signal is observed.
- A locked setting may only become stricter. Send every change that loosens
  protection through the weakening gate.
- Make the smallest complete change. Do not add fallbacks or compatibility
  layers.
- For a device audit, and only when asked, follow
  `.agents/skills/verify-zen-mode/SKILL.md`.
