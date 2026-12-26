# SignOwn

Turn a photo of your paper signature into a clean, encrypted e-signature that **only your device can apply**, and expose any later modification to a signed PDF.

> A signature image alone proves nothing because anyone can copy it. SignOwn keeps the **private key**, **signature image**, and **PDF bytes** strictly on your device. The optional server (Cloudflare Workers + D1) stores only account identity, device public keys, SHA-256 document hashes, and revocation history.

## What the Android App Does

- **Two ways in.** *On this phone only*: type your name, no account and no server. Or *sign in with Clerk*, using any method you enable in Clerk.
- **Add a signature** by scanning paper (ML Kit document scanner, or the camera app where that is unavailable), choosing a picture, or drawing. Paper and shadows are removed on the phone.
- **Make an official stamp**: design a round or rectangular one (institution, name, role, ID number, date) or scan a real rubber stamp.
- **Authorize**: choose wording such as Approved, Verified, Checked or Certified true copy, then confirm with a fingerprint, or fingerprint or screen lock (Android 11+).
- **Place** automatically, next to text such as "Signature" or "Principal" or in a free area, or drag and resize by hand.
- **Seal**: a CMS signature inside the PDF exposes later changes. Accounts with a server can add a public QR record.

## Privacy Default

Public verification pages (`/r/<record_id>`) display:
- An abbreviated signer name (e.g. `Muhammad I.`)
- A masked email address (e.g. `m***@gmail.com`)
- Key status (`ACTIVE` or `REVOKED`), key fingerprint, and signing timestamp
- **No raw email, no signature image, and no PDF file ever touch the server.**

Users can customize `public_label` or disable `show_masked_email` via `PATCH /v1/me`.

## Repository Layout

```text
signown/
├── packages/shared/       # Canonical payload builders, privacy masking, Zod schemas, verdict logic
├── apps/api/              # Cloudflare Worker (Hono + TypeScript + D1 + daily cleanup cron)
├── apps/verify-web/       # Zero-upload Vite + TS SPA served via Workers Static Assets
├── apps/android/          # Compose app and Kotlin modules (Keystore EC P-256, encrypted vault, clean-up and stamps, PDF placement and signing)
└── docs/architecture.md   # Full architecture, threat model, API contract & MVP roadmap
```

## Quick Start (Backend + Verify Web)

```bash
# 1. Install workspace dependencies
npm install

# 2. Typecheck, run tests, and build verify-web
npm run typecheck
npm test
npm run build

# 3. Local Cloudflare D1 migration & dev server
cp apps/api/.dev.vars.example apps/api/.dev.vars
npm --workspace @signown/api run db:migrate:local
npm run dev:api
```

In a second terminal:
```bash
npm run dev:web
```

## Deploying to Cloudflare

1. Create a D1 database: `wrangler d1 create signown-db` and update `database_id` in `apps/api/wrangler.jsonc`.
2. Apply remote migration: `npm --workspace @signown/api run db:migrate:remote`.
3. Set secrets:
   - `wrangler secret put JWT_SECRET`
   - `wrangler secret put TURNSTILE_SECRET_KEY`
   - `wrangler secret put CLERK_SECRET_KEY`
4. Configure `VERIFY_BASE_URL`, `CLERK_PUBLISHABLE_KEY`, and `ALLOWED_ORIGINS` in `apps/api/wrangler.jsonc`.
5. Set `VITE_CLERK_PUBLISHABLE_KEY` in `apps/verify-web/.env`, then build and deploy:
   ```bash
   npm run build && npm --workspace @signown/api run deploy
   ```

**Upgrading:** migration `0002` renames `users.google_sub` to `clerk_user_id` but cannot translate its values. Accounts created with the old Google sign-in will not match a Clerk user; people sign in again and get a new account.

## Android Setup

Open `apps/android/` in Android Studio, or run `./gradlew :app:assembleDebug`. With no settings the app builds in phone-only mode. Both settings below are optional and go in `gradle.properties` or environment variables (repository variables for the release workflow):

| Setting | Effect |
|---|---|
| `SIGNOWN_CLERK_PUBLISHABLE_KEY` | Shows account sign-in. Never put the Clerk *secret* key in the app. |
| `SIGNOWN_API_BASE_URL` | Offers public QR records to signed-in accounts. |

You need JDK 17 or newer and the Android SDK (platform 36). Android Studio provides both; on the command line set `ANDROID_HOME`, or `sdk.dir` in `apps/android/local.properties`.

**Releases:** pushing a tag such as `v0.2.0` builds an APK and publishes it on GitHub. For a properly signed one, add the repository secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD`. Without them the workflow publishes a debug APK signed with a new key each time, which cannot update an earlier install: people must uninstall first, and that erases their saved signature and stamp. Keep a safe copy of the keystore, because updates are impossible without it.

In the Clerk dashboard, enable the **Native API**, add the Android app (`app.signown`) and allow the redirect URL `clerk://app.signown.callback`. Use the same Clerk application for the app, the web page and the Worker.

## Honest Trust Notice

A SignOwn **match** confirms that a PDF is byte-identical to the file recorded by a signed-in SignOwn account using its registered device key. It is **not** an accredited Certificate Authority (CA), Adobe AATL, or Qualified Electronic Signature (eIDAS QES).

Names, roles and stamps are typed in by the user and **not checked by anyone**: a stamp does not prove that its owner holds the position it shows. The signing certificate is self-signed, so PDF readers report the signer as unknown or untrusted even when the document is unchanged. Phone-only signatures also have no trusted time, no revocation and no public record.
