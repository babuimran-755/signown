# SignOwn

Turn a photo of your paper signature into a clean, encrypted e-signature that **only your device can apply**, and expose any later modification to a signed PDF.

> A signature image alone proves nothing because anyone can copy it. SignOwn keeps the **private key**, **signature image**, and **PDF bytes** strictly on your device. Cloudflare Workers + D1 store only account identity, device public keys, SHA-256 document hashes, and revocation history.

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

## Android Setup

Open `apps/android/` in Android Studio. The scaffold provides the security-critical core modules (`core-crypto`, `core-cv`, `core-pdf`) ready to wire into Jetpack Compose screens, CameraX capture, Google Credential Manager, and `PdfBox-Android` (Apache 2.0).

## Honest Trust Notice

A SignOwn **match** confirms that a PDF is byte-identical to the file recorded by a Google-authenticated SignOwn account's hardware-backed device key. It is **not** an accredited Certificate Authority (CA), Adobe AATL, or Qualified Electronic Signature (eIDAS QES).
