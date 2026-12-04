// https://docs.expo.dev/guides/using-eslint/
const { defineConfig } = require('eslint/config');
const expoConfig = require("eslint-config-expo/flat");

const ORDERING_TIMERS = '/^(setTimeout|requestAnimationFrame|requestIdleCallback|queueMicrotask)$/';
const ORDERING_TIMER_MESSAGE =
  'Do not use a timer, frame, or microtask to order work. Wait for the mounted node, the committed state, or the result of the operation.';

const NATIVE_BOUNDARY_MESSAGE =
  'Call the Android module only through src/features/protection/native.ts. Type-only imports from modules/zen-guard are fine.';
const LAYER_MESSAGE =
  'Routes live in src/app, reusable UI in src/components, and app logic in src/features. Logic must not import UI, and UI must not import routes.';
const SEND_MESSAGE =
  'Only the global fetch in src/features/feedback/reports.ts may send data. PRIVACY.md and the Play Data safety answers depend on that.';
const ROUTES = ['@/app', '@/app/*', '**/app', '**/app/**'];
const UI = ['@/components', '@/components/*', '**/components', '**/components/**'];
const restrictImports = (layers) => ['error', {
  paths: [{ name: 'expo/fetch', message: SEND_MESSAGE }],
  patterns: layers.length ? [{ group: layers, message: LAYER_MESSAGE }] : [],
}];

module.exports = defineConfig([
  expoConfig,
  {
    ignores: ["dist/*"],
  },
  {
    files: ['**/*.{ts,tsx}'],
    // The diagnostic poll waits for wall-clock time.
    ignores: ['src/app/report.tsx'],
    rules: {
      'no-restricted-syntax': ['error',
        { selector: `CallExpression[callee.name=${ORDERING_TIMERS}]`, message: ORDERING_TIMER_MESSAGE },
        { selector: `CallExpression[callee.computed=false][callee.property.name=${ORDERING_TIMERS}]`, message: ORDERING_TIMER_MESSAGE },
        { selector: `CallExpression[callee.computed=true][callee.property.value=${ORDERING_TIMERS}]`, message: ORDERING_TIMER_MESSAGE },
      ],
    },
  },
  {
    files: ['src/**/*.{ts,tsx}'],
    ignores: ['src/features/protection/native.ts'],
    rules: {
      '@typescript-eslint/no-restricted-imports': ['error', {
        patterns: [{ group: ['**/modules/zen-guard/**'], allowTypeImports: true, message: NATIVE_BOUNDARY_MESSAGE }],
        paths: [
          { name: 'expo', importNames: ['requireNativeModule', 'requireOptionalNativeModule'], message: NATIVE_BOUNDARY_MESSAGE },
          { name: 'react-native', importNames: ['NativeModules', 'TurboModuleRegistry'], message: NATIVE_BOUNDARY_MESSAGE },
        ],
      }],
    },
  },
  {
    files: ['src/**/*.{ts,tsx}'],
    ignores: ['src/features/feedback/reports.ts'],
    rules: {
      'no-restricted-globals': ['error', { globals: [{ name: 'fetch', message: SEND_MESSAGE }], checkGlobalObject: true }],
    },
  },
  {
    files: ['src/**/*.{ts,tsx}'],
    rules: { 'no-restricted-imports': restrictImports([]) },
  },
  {
    files: ['src/components/**/*.{ts,tsx}'],
    rules: { 'no-restricted-imports': restrictImports(ROUTES) },
  },
  {
    files: ['src/features/**/*.{ts,tsx}'],
    rules: { 'no-restricted-imports': restrictImports([...ROUTES, ...UI]) },
  },
]);
