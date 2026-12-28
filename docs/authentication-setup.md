# USE ME Authentication Setup

This document covers the external dashboard configuration required by the native Android app. Never commit provider secrets, service-role keys, OAuth client secrets, or user passwords.

## Supabase password recovery

Project: `uejnjznuzkwlmmqqvkma`

1. Open Authentication -> URL Configuration.
2. Keep the production Site URL set to a real HTTPS page owned by the project. Do not use localhost.
3. Add this exact value to Additional Redirect URLs:
   `lk.useme.superapp://auth/reset`
4. Ensure the Auth email provider is enabled and its SMTP/email delivery is configured.
5. Save the configuration.
6. In the Android app, enter the account email and tap Forgot password. The email link should open the app, whose PasswordRecoveryActivity accepts only a recovery-type access token and updates the password over HTTPS.

The app's callback is a custom Android scheme. Android intent filters are not domain-verified; only allow the exact scheme/host/path above in Supabase. For production hardening, consider a verified HTTPS App Link on a domain controlled by USE ME.

## Google sign-in prerequisite

Google sign-in is not active yet. It requires a Google OAuth client configuration and enabling the Google provider in Supabase Auth. Create an OAuth client for the Android application using the final package ID and SHA-1 fingerprints for the release signing certificate (and debug certificate for testing). Configure the matching redirect URI shown by Supabase in Google Cloud's authorized redirect URIs. Store the Google client secret only in Supabase provider settings, never in the Android app or public repository.

Before enabling Google sign-in for this internal business app, decide whether Google sign-in should be restricted to approved account emails/domains. Google authentication must still resolve to an existing, active USE ME profile and must not grant or change a role. The app must validate the trusted app_metadata role against the profile role after OAuth completes.

## Release and testing checklist

- Verify reset request returns a generic success message without revealing whether an email exists.
- Verify expired, malformed, or non-recovery tokens are rejected.
- Verify valid recovery links open the native screen, update password, and allow normal sign-in.
- Verify the old password no longer works after successful reset.
- Verify no token/password is written to logs or persistent local storage.
- Verify Google OAuth cancellation, invalid state, unapproved user, inactive profile, and role mismatch are handled safely.
- Keep the stable release signing key private and back it up securely. Debug builds are not production update builds.
