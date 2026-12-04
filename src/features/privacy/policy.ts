import * as Linking from 'expo-linking';

export const PRIVACY_POLICY_URL =
  'https://lab4code.com/projects/zen-mode/privacy/';

export async function openPrivacyPolicy(): Promise<void> {
  await Linking.openURL(PRIVACY_POLICY_URL);
}
