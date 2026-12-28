# USE ME — Android Business Operations App

USE ME is an internal, login-first business operations platform. It is **not a customer shopping app**.

## Planned role portals

- Owner — full access to all business operations and role workflows.
- Shop Owner — shop, products, stock, orders and settlements.
- Reseller — catalogue, sharing, order entry and commission.
- Staff — order processing, packing, tasks and attendance.
- Delivery Rider — delivery assignments, proof of delivery and COD records.

The Owner remains the real actor when operating another role's workflow. These actions must be separately recorded in the audit trail.

## Android implementation

- Native Android application written in Kotlin with Jetpack Compose.
- Apache-2.0 project license.
- No Google Play Services, Firebase, proprietary analytics, advertising SDKs or embedded third-party API secrets.
- Supabase password sign-in is implemented through HTTPS Auth and the signed-in user's own `profiles` row is checked before a role portal can open. The app verifies the signed JWT `app_metadata.role` against the active profile role.
- No self-registration is exposed in the app. Accounts must be provisioned and approved by the Owner.
- The initial sign-in check does not persist access or refresh tokens. Protected data operations, token refresh, and a secure session lifecycle are not implemented yet; the current role screen is only a verified-access placeholder.
- The app must not contain service-role keys or Cloudflare secrets.
- Network traffic must use HTTPS. Cleartext traffic is disabled.
- No demo business records or fake dashboard metrics.

## Current status

This branch is an early native Android foundation with an initial Supabase sign-in flow and a role-gated placeholder screen. The five full business portals, session persistence, and production security migration are not complete. A publishable key must be supplied at build time to enable network sign-in.

## Build

Requires JDK 17 and Android SDK Platform 36.

```sh
gradle :app:assembleDebug
```

The project uses the Gradle version declared in the CI workflow. A Gradle wrapper will be added once the build is verified in a controlled build environment.

To enable Supabase sign-in locally, provide `USEME_SUPABASE_PUBLISHABLE_KEY` as an environment variable (or `-PsupabasePublishableKey=...`). Do not use a `service_role` or secret key. GitHub Actions reads the optional repository secret `USEME_SUPABASE_PUBLISHABLE_KEY`; without it, the app builds but sign-in stays disabled.

## F-Droid preparation

The source, build configuration and all dependencies must remain free/open-source. F-Droid's maintainers independently review source availability, licenses, buildability, dependencies, privacy and app functionality. Inclusion is not guaranteed.

Before submission:
1. Complete the five role portals and secure backend integration.
2. Audit every dependency and asset license.
3. Verify release builds and reproducibility.
4. Add F-Droid metadata and screenshots.
5. Ensure public development history and maintenance readiness.

See the [F-Droid Inclusion Policy](https://f-droid.org/docs/Inclusion_Policy/) and [Submitting to F-Droid guide](https://f-droid.org/en/docs/Submitting_to_F-Droid_Quick_Start_Guide/).

## Package ID

Current provisional ID: `lk.useme.superapp`. Confirm the developer-controlled domain/package namespace before the first public release.
