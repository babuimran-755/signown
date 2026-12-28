# SignOwn

Created and published by **Abdullah Imran**.

![SignOwn brand](branding/signown-feature-1024x500.png)

Scan, draw or type a signature, design a stamp and apply it to a document. The Android and iPhone clients share a bundled offline editor. Use the phone to approve an embedded PDF signature. A Clerk account is optional.

See [Mobile setup and release checks](docs/mobile.md) for builds, file support, security boundaries and remaining device tests.

## Privacy Default

Public verification pages (`/r/<record_id>`) display:
- An abbreviated signer name (e.g. `Muhammad I.`)
- A masked email address (e.g. `m***@gmail.com`)
- Key status (`ACTIVE` or `REVOKED`), key fingerprint, and signing timestamp
- SignOwn sends the document hash and public key when publishing. Account services receive account details including email. PDF bytes and signature images stay local.

Users can customize `public_label` or disable `show_masked_email` via `PATCH /v1/me`.

## Repository Layout

```text
signown/
├── packages/shared/       # Canonical payload builders, privacy masking, Zod schemas, verdict logic
├── apps/api/              # Cloudflare Worker (Hono + TypeScript + D1 + daily cleanup cron)
├── apps/verify-web/       # Zero-upload Vite + TS SPA served via Workers Static Assets
├── apps/mobile/           # Shared offline editor, document conversion and CMS verification
├── apps/ios/              # iOS 17+, SwiftUI, Secure Enclave and Keychain
├── apps/android/          # Kotlin multi-module core (Keystore EC P-256, AES-GCM vault, CV cleanup, PdfSigner)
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
4. Configure `VERIFY_BASE_URL`, `GOOGLE_CLIENT_IDS`, and `ALLOWED_ORIGINS` in `apps/api/wrangler.jsonc`.
5. Build web assets & deploy:
   ```bash
   npm run build && npm --workspace @signown/api run deploy
   ```

## Mobile builds

Install dependencies with `npm ci` at the repository root. In `apps/android`, run `bash gradlew test :app:assembleDebug`. Gradle builds the mobile assets. For iOS run `npm run build -w @signown/mobile` at the root, then `xcodegen generate` in `apps/ios` on macOS. Open the generated project in Xcode and select your signing team.

## Trust and privacy

A valid embedded signature demonstrates integrity under the displayed public key. Device certificates are self-issued. Anyone who can view a document may copy its visible marks. Phone approval does not establish the legal identity of the signer. A public hash match confirms that the bytes match the published record. Neither check provides accredited CA, Adobe AATL or qualified signature status.
