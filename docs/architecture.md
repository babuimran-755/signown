# SignOwn — Comprehensive Architecture & Implementation Plan

> [!NOTE]
> **Verdict on your proposed design:** **Yes — the hash-only, phone-side signing architecture on Cloudflare Workers + D1 is the right design.** It minimizes privacy liability, keeps cryptographic keys exclusively on the user's hardware, fits comfortably inside Cloudflare's 2026 free tier, and delivers real tamper detection without storing PDFs or signature images on your servers.
>
> Below is the production-ready blueprint refining a few subtle cryptographic, D1-quota, and Android edge cases (such as the **DER-to-P1363 ECDSA mismatch**, **canonical signed payloads**, **QR chicken-and-egg**, **revocation-timing semantics**, and **public read write-amplification**).

---

## 0. Current Implementation (read first)

The rest of this document is the original plan, updated for Clerk. Where it differs from this section, this section describes the code.

| Area | What is built |
|---|---|
| **Profiles** | *Phone only* (a typed name, no network) or *Clerk account*. Keys and vault files are separate per profile. A phone-only profile is found again by typing the same name, so it separates people but does not protect them from each other. |
| **Server** | Optional. Used only by Clerk profiles when `SIGNOWN_API_BASE_URL` is set. Without it a PDF has no QR record and is always sealed with the embedded CMS signature. |
| **Clerk** | The Worker verifies the RS256 session token against the issuer's JWKS, reads name and email from Clerk's API, then issues its own 1-hour token. The token's factor age (`fva`) feeds the 15-minute freshness rule for revoking and withdrawing. |
| **Capture** | ML Kit document scanner, with the camera app as fallback, a chosen picture, or drawing; then crop, ink colour and strength. The one-time code in 7.5 is not used: nothing checked it. |
| **Vault** | Each item is encrypted with its own random AES-256-GCM key, wrapped by a non-exportable StrongBox or TEE key. Profile and item name are authenticated, so files cannot be swapped. Reading does not ask for a fingerprint; signing does. There is no backup. |
| **Stamps** | Designed (stored as text, drawn with today's date) or scanned. They are self-declared. |
| **Authorization** | The signing key accepts *fingerprint only* or, on Android 11+, *fingerprint or screen lock*. This is fixed when the key is created. Screen lock is weaker: anyone who knows the PIN can sign. The approval wording is drawn on the page and stored as the CMS signing reason. |
| **Placement** | Labels in the PDF's own text are ranked, then free areas are tried. Scanned PDFs have no text, so they get a free area or manual placement. Everything can be dragged and resized. |
| **Prompts** | One per signature: one for the embedded signature and one for the QR record when both are used. |

Adding marks to an already signed PDF breaks the earlier signature; the app warns first.

---

## 1. Product Promise & Honest Trust Model

A photo of a signature proves nothing on its own because anyone can copy the image. SignOwn separates **appearance** from **proof**:

| Layer | What it does | What it proves | What it does NOT prove |
|---|---|---|---|
| **Paper signature + one-time code photo** | Visual capture UX | Local freshness friction against reusing an old screenshot (optional on-device OCR check) | Legal identity, liveness against a camera pointed at a screen, or server-side proof (server never sees the photo) |
| **Encrypted transparent PNG** | Visible stamp placed on the PDF | Stored encrypted on-device so other apps cannot read the image | Integrity of the PDF once placed |
| **Hardware-backed ECDSA P-256 signature** | Signs the PDF / ledger challenge after biometric confirmation | Possession of the registered device private key + exact byte integrity | That the signer is legally who their profile name claims |
| **Cloudflare D1 Ledger + QR Verification** | Records `final_sha256`, `key_id`, `user_id`, timestamps & revocation | That the exact file bytes were registered by that SignOwn account at a given time, and whether that key has since been revoked | Accreditation as a Qualified Electronic Signature (eIDAS QES), AATL trust in Acrobat, or legally notarized identity |

> [!IMPORTANT]
> Make this trust boundary explicit in both the app onboarding and the web verification page: **"Verified match"** means *this exact file matches the record submitted by this SignOwn account's registered device key* — not a government-certified identity check.

---

## 2. System Architecture

All sensitive assets (**private key**, **signature PNG**, and **PDF bytes**) stay strictly on the client device. Cloudflare only ever receives authentication tokens, public keys, nonces, signatures, and **SHA-256 hashes**.

```mermaid
flowchart TD
    subgraph Phone["Android Device (Zero-Upload Client)"]
        UI["Jetpack Compose UI"]
        CV["On-Device CV Cleanup (Illumination + Alpha Matting)"]
        KS["Android Keystore / StrongBox (EC P-256 + AES-256-GCM)"]
        VAULT["Encrypted Local Vault (Signature PNG)"]
        PDF["PdfSigner (QR Embed + Optional PAdES/CMS)"]
        BIO["BiometricPrompt (CryptoObject Gate)"]
        UI --> CV --> VAULT
        UI --> PDF --> BIO --> KS
    end

    subgraph Edge["Cloudflare Edge (Workers Free/Paid)"]
        API["Hono API Worker (TypeScript)"]
        STATIC["Workers Static Assets (Web Verify SPA)"]
        RL["Workers Rate Limiting + WAF Rule"]
        TS["Cloudflare Turnstile"]
        D1[("D1 SQLite Database")]
        CRON["Cron Trigger (Cleanup Expired Nonces)"]
        RL --> API
        TS --> API
        API --> D1
        CRON --> D1
    end

    subgraph Browser["Recipient Browser (Zero-Upload Verifier)"]
        SCAN["QR Link Scanner"]
        WEB["Verify Web App"]
        HASH["WebCrypto SHA-256 (Local File Hashing)"]
        SCAN --> WEB --> HASH
    end

    CLERK["Clerk (session token / JWKS / user API)"]

    Phone -- "HTTPS: Sign-In, Keys, Challenge, Hash + Sig" --> API
    API -- "Cached JWKS verify, name + email" --> CLERK
    Browser -- "Fetch static SPA (unmetered)" --> STATIC
    Browser -- "GET /v1/verify/:recordId + Turnstile token" --> API
```

### Verified Cloudflare Limits (2026) & Design Impact

| Resource | Free Tier (2026) | Workers Paid (\$5/mo base) | Architectural Impact |
|---|---|---|---|
| **Workers Requests** | 100,000 / day | 10M / mo included (+\$0.30/M) | Never route static assets through Worker code; serve SPA via Workers Static Assets. |
| **Workers CPU Time** | **10 ms / invocation** (Error `1102`) | 30M CPU-ms / mo (default 30s/req) | No PDFs, no images, no password hashing, no pure-JS crypto. Use native `crypto.subtle` only. |
| **WebCrypto ECDSA P-256** | ~90–145 µs per verify | Same | Vast headroom inside the 10 ms budget. |
| **Static Assets** | **Free & unlimited requests** (20k files, 25 MiB/file) | Same | Host the entire verification web app free with zero Worker request burn. |
| **D1 Reads / Writes** | **5M rows read / day, 100k rows written / day** *(hard-enforced)* | 25B reads / mo, 50M writes / mo | **Critical:** index every lookup column, avoid writing audit rows on public `GET /v1/verify/*`, and use `env.DB.batch()` (no `BEGIN`/`COMMIT`). |
| **D1 Storage / Time Travel** | 5 GB total (10 DBs, 500 MB each), 7-day backup | 10 GB/DB, 30-day backup | Hash-only rows are ~300–500 bytes each → **>1,000,000 signing records in 500 MB**. |
| **Rate Limiting** | 1 free WAF IP rule + Workers GA `ratelimit` binding (per-PoP, 10s/60s) | Pro+ adds more WAF rules | Combine 1 WAF rule on `/v1/verify/*` with Workers `ratelimit` bindings per route/key. |
| **Turnstile** | Free (up to 20 widgets) | Same | Protect public verification lookups from automated scraping. |

> [!TIP]
> **Avoid `audit_log` writes on public verification reads.** A single bot hitting `GET /v1/verify/:id` would exhaust the 100,000 daily D1 write limit. Only write to `audit_log` on state-mutating events (login/register, key add/revoke, record commit, record withdraw).

---

## 3. Crucial Refinements to the Original Draft Flow

Before locking the design, these **six subtle traps** are resolved in this plan:

1. **QR Code Chicken-and-Egg:** The QR code embedded *inside* the PDF cannot contain the final PDF's own SHA-256 hash. It encodes only the short verification URL:
   `https://verify.signown.app/r/<record_id>`
   Short URLs keep the QR code low-density (Version 2–3), crisp when printed small (~18–22 mm), and scannable on budget phone cameras.
2. **Final-Byte Hashing & Optional Embedded PAdES:** Always hash the **final saved PDF bytes** *after* embedding the visual signature, QR code, and (recommended) CMS/PAdES cryptographic signature dictionary. Computing the hash before filling the signature placeholder will cause 100% verification mismatches.
3. **DER vs. P1363 ECDSA Signature Format Mismatch:** Android Keystore emits **ASN.1 DER-encoded** ECDSA signatures, while Cloudflare Workers WebCrypto (`crypto.subtle.verify`) expects raw **IEEE P1363 (`r || s`, fixed 64 bytes for P-256)**. Converting DER → P1363 on Android (or using a tiny, well-tested helper in the Worker) must be part of the spec from Day 1.
4. **Canonical Signed Payload (No Hash-Swapping):** The app must not sign *only* the random nonce. It must sign a domain-separated canonical string binding every security-relevant field:
   ```text
   SignOwn:v1|<record_id>|<nonce>|<final_sha256_hex>|<key_id>|<expires_at_ms>
   ```
   The Worker reconstructs this exact string from D1 (`signing_challenges`) + request body (`final_sha256_hex`) before verifying. This prevents an attacker from transplanting a valid signature onto a different PDF hash.
5. **Revocation Timing Semantics:** When a phone is lost and its key is revoked today, documents legitimately signed *last month* must **not** falsely read "forged." Compare `signing_records.signed_at` against `device_keys.revoked_at`:
   - Signed **before** revocation → **Amber warning**: *"Hash matches. Note: signing key was revoked later on `<date>`."*
   - Attempting to submit a **new** record with a revoked key → **HTTP 403 `KEY_REVOKED`** (blocked at commit time).
6. **Stateless Session Token Exchange (Fast Edge Auth):** Instead of parsing and verifying Clerk RS256 session tokens on every API call, exchange the Clerk token *once* at `POST /v1/auth/clerk` for a short-lived SignOwn JWT (`HS256`, 1-hour expiry, verified in <0.1 ms with native WebCrypto and a Worker secret). Include `session_version` in `users` to invalidate all sessions instantly if a SignOwn account is compromised.

---

## 4. End-to-End Signing & Verification Flow

```mermaid
sequenceDiagram
    actor U as User
    participant A as Android App
    participant KS as Keystore / StrongBox
    participant W as Cloudflare Worker
    participant DB as D1 Database
    participant B as Recipient Browser

    Note over U,DB: One-Time Enrollment (Fresh Device Key)
    U->>A: Sign in on Clerk's hosted page
    A->>W: POST /v1/auth/clerk {session_token}
    W->>W: Verify Clerk session token (cached JWKS)
    W->>DB: Upsert user (by Clerk user ID)
    W-->>A: {access_token (1h HS256 JWT), user}
    A->>W: POST /v1/keys/challenge
    W-->>A: {reg_nonce, expires_at}
    U->>A: Fingerprint (BiometricPrompt)
    A->>KS: Generate EC P-256 key (non-exportable, biometric-gated)
    KS-->>A: Public key (SPKI) + PoP signature over reg_nonce
    A->>W: POST /v1/keys {public_key_spki, pop_sig, reg_nonce, device_label}
    W->>DB: Insert device_keys + audit_log (batch)
    W-->>A: {key_id, key_fingerprint}

    Note over U,DB: Signing a PDF
    U->>A: Pick PDF, place transparent signature image + QR box
    A->>W: POST /v1/challenges {key_id}
    W->>DB: Check key active, insert signing_challenges (5m TTL)
    W-->>A: {record_id, nonce, verify_url, expires_at}
    A->>A: Render visual signature + QR(verify_url) into PDF
    U->>A: Confirm with Fingerprint (BiometricPrompt + CryptoObject)
    A->>KS: Sign PDF ByteRange (CMS/PAdES) + canonical ledger payload
    A->>A: Compute SHA-256 of FINAL saved PDF bytes
    A->>W: POST /v1/records {record_id, key_id, final_sha256, signature_p1363, idempotency_key}
    W->>DB: Read challenge + key (1 query)
    W->>W: Verify ECDSA P-256 over canonical payload (WebCrypto ~0.1ms)
    W->>DB: Atomic batch: mark challenge used, insert signing_records, insert audit_log
    W-->>A: {record_id, signed_at, verify_url}

    Note over B,DB: Verification (Zero Upload)
    B->>B: Scan QR -> open verify.signown.app/r/:record_id
    B->>W: GET /v1/verify/:record_id (X-Turnstile-Token)
    W->>DB: Lookup record joined with key & user display info (1 query)
    W-->>B: {final_sha256, status, signed_at, revoked_at, signer_label, key_fingerprint}
    U->>B: Select PDF file locally
    B->>B: WebCrypto SHA-256(file bytes) entirely in browser
    B-->>U: Verdict: MATCH / MATCH (KEY REVOKED LATER) / MISMATCH / WITHDRAWN
```

---

## 5. D1 Database Schema (SQLite)

Design rules:
- All IDs are opaque random strings (ULID or UUIDv4 / Crockford Base32 short ID for `record_id`, e.g., 12-char base32 = ~60 bits or 16-char = 80 bits entropy to prevent sequential enumeration!). Let's use **16-char CSPRNG Base32** (80 bits) or **22-char base64url** (128 bits) for `record_id` — 16-char Base32 is very QR-friendly *and* unguessable.
- All timestamps are UTC Unix epoch milliseconds (`INTEGER`).
- Use `env.DB.batch([...])` for every multi-statement write; **never** use `BEGIN TRANSACTION` / `COMMIT`.
- Explicit covering indexes minimize D1 `rows_read`.

```sql
-- 0001_init.sql with 0002_clerk_identity.sql applied
PRAGMA foreign_keys = ON;

CREATE TABLE users (
  id                TEXT PRIMARY KEY,              -- internal UUIDv4
  clerk_user_id     TEXT NOT NULL UNIQUE,          -- immutable Clerk user ID (never key by email)
  email             TEXT NOT NULL,
  email_verified    INTEGER NOT NULL CHECK (email_verified IN (0, 1)),
  display_name      TEXT NOT NULL,                 -- shown on verification page
  public_label      TEXT,                          -- optional privacy-safe label (e.g. "M. Imran · Science Dept")
  show_masked_email INTEGER NOT NULL DEFAULT 1 CHECK (show_masked_email IN (0, 1)),
  session_version   INTEGER NOT NULL DEFAULT 1,    -- increment to revoke all JWTs globally
  created_at        INTEGER NOT NULL,
  updated_at        INTEGER NOT NULL
);

CREATE TABLE device_keys (
  id                TEXT PRIMARY KEY,              -- key_id (UUIDv4)
  user_id           TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  device_label      TEXT NOT NULL,                 -- e.g. "Pixel 8 Pro"
  algorithm         TEXT NOT NULL CHECK (algorithm = 'ECDSA_P256_SHA256'),
  public_key_spki   TEXT NOT NULL,                 -- base64url SPKI DER
  key_fingerprint   TEXT NOT NULL UNIQUE,          -- SHA-256 hex (first 16–64 chars) of SPKI
  hardware_backed   TEXT NOT NULL CHECK (hardware_backed IN ('STRONGBOX', 'TEE', 'SOFTWARE', 'UNKNOWN')),
  attestation_json  TEXT,                          -- optional Phase 2 Android Key Attestation summary
  status            TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'REVOKED')),
  created_at        INTEGER NOT NULL,
  revoked_at        INTEGER,
  revoked_reason    TEXT CHECK (revoked_reason IN ('LOST_DEVICE', 'STOLEN_DEVICE', 'ROTATED', 'SUSPECTED_COMPROMISE', 'OTHER')),
  CHECK ((status = 'ACTIVE' AND revoked_at IS NULL) OR (status = 'REVOKED' AND revoked_at IS NOT NULL))
);

CREATE INDEX idx_device_keys_user_status ON device_keys(user_id, status);

-- Unified short-lived challenges (key registration + PDF signing)
CREATE TABLE challenges (
  id                TEXT PRIMARY KEY,              -- record_id for SIGN challenges, reg_id for REGISTER_KEY
  purpose           TEXT NOT NULL CHECK (purpose IN ('REGISTER_KEY', 'SIGN_RECORD')),
  user_id           TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  key_id            TEXT REFERENCES device_keys(id) ON DELETE CASCADE, -- NULL for REGISTER_KEY
  nonce             TEXT NOT NULL,                 -- 32-byte CSPRNG, base64url
  expires_at        INTEGER NOT NULL,              -- created_at + 5 min (or 15 min for signing UX)
  used_at           INTEGER,
  created_at        INTEGER NOT NULL
);

CREATE INDEX idx_challenges_expiry ON challenges(expires_at);
CREATE INDEX idx_challenges_user ON challenges(user_id, purpose, created_at DESC);

CREATE TABLE signing_records (
  record_id         TEXT PRIMARY KEY,              -- 16-char CSPRNG Base32 (80 bits) or 22-char base64url (128 bits)
  user_id           TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  key_id            TEXT NOT NULL REFERENCES device_keys(id) ON DELETE RESTRICT,
  final_sha256      TEXT NOT NULL CHECK (length(final_sha256) = 64), -- lowercase hex
  challenge_sig     TEXT NOT NULL,                 -- base64url P1363 signature (audit evidence)
  doc_label         TEXT,                          -- optional short local label (default NULL for privacy!)
  file_size_bytes   INTEGER,                       -- optional metadata sanity check on verify page
  page_count        INTEGER,
  pdf_sig_embedded  INTEGER NOT NULL DEFAULT 0 CHECK (pdf_sig_embedded IN (0, 1)),
  idempotency_key   TEXT NOT NULL,
  status            TEXT NOT NULL DEFAULT 'VALID' CHECK (status IN ('VALID', 'WITHDRAWN')),
  signed_at         INTEGER NOT NULL,
  withdrawn_at      INTEGER,
  withdrawn_reason  TEXT,
  UNIQUE (user_id, idempotency_key)
);

CREATE INDEX idx_signing_records_user_time ON signing_records(user_id, signed_at DESC);
CREATE INDEX idx_signing_records_sha256 ON signing_records(final_sha256);

-- Append-only ledger of state-mutating security events (NOT public reads!)
CREATE TABLE audit_log (
  id                INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id           TEXT REFERENCES users(id) ON DELETE SET NULL,
  actor_key_id      TEXT REFERENCES device_keys(id) ON DELETE SET NULL,
  event_type        TEXT NOT NULL,                 -- USER_CREATED, KEY_REGISTERED, KEY_REVOKED, RECORD_COMMITTED, RECORD_WITHDRAWN, SESSION_INVALIDATED
  target_id         TEXT,
  metadata_json     TEXT,                          -- minimal non-sensitive JSON (no PDF bytes, no emails)
  ip_country        TEXT,                          -- req.cf.country (avoid raw IP retention for privacy)
  created_at        INTEGER NOT NULL
);

CREATE INDEX idx_audit_log_user_time ON audit_log(user_id, created_at DESC);
```

> [!TIP]
> **Challenge TTL Tuning:** Give `SIGN_RECORD` challenges a **15-minute TTL** (not 60 seconds). Users often pause to review a PDF, resize their signature, or retry fingerprint authentication — expiring too quickly causes frustrating failed commits after the PDF is already stamped.

> [!NOTE]
> **Scheduled Cleanup:** Add a daily Cloudflare Cron Trigger (`0 3 * * *`) running:
> `DELETE FROM challenges WHERE expires_at < ?1 LIMIT 5000;`
> This keeps D1 storage lean without adding write overhead to hot API paths.

---

## 6. REST API Specification (Hono + TypeScript)

Base URL: `https://api.signown.app/v1` (or same-origin `/v1/*` on `verify.signown.app` to avoid CORS preflights for the web app!).

**Standard Error Format:**
```json
{
  "error": {
    "code": "KEY_REVOKED",
    "message": "This device key has been revoked and cannot sign new documents.",
    "request_id": "cf-ray-or-uuid"
  }
}
```

### Endpoint Inventory

| Method | Path | Auth | Rate Limit | Purpose |
|---|---|---|---|---|
| `GET` | `/v1/health` | Public | None | Liveness probe (`{ ok: true, time }`) |
| `POST` | `/v1/auth/clerk` | Clerk session token | 10 / 60s / IP | Verify Clerk token, upsert user, issue 1h SignOwn HS256 JWT |
| `POST` | `/v1/auth/logout-all` | Bearer JWT | 5 / 60s / user | Increment `session_version` to invalidate all sessions |
| `GET` | `/v1/me` | Bearer JWT | 30 / 60s / user | Current profile, privacy settings (`show_masked_email`, `public_label`) |
| `PATCH` | `/v1/me` | Bearer JWT | 10 / 60s / user | Update `public_label` / `show_masked_email` |
| `POST` | `/v1/keys/challenge` | Bearer JWT | 10 / 60s / user | Issue `REGISTER_KEY` nonce (5m TTL) |
| `POST` | `/v1/keys` | Bearer JWT | 5 / 60s / user | Register EC P-256 public key with proof-of-possession signature |
| `GET` | `/v1/keys` | Bearer JWT | 30 / 60s / user | List user's active & revoked keys |
| `POST` | `/v1/keys/:keyId/revoke` | Bearer JWT (fresh auth ≤15m) | 10 / 60s / user | Revoke a lost/stolen key; atomic `UPDATE` + `audit_log` |
| `POST` | `/v1/challenges` | Bearer JWT | 20 / 60s / user | Request `record_id`, `nonce`, `verify_url` for an active `key_id` |
| `POST` | `/v1/records` | Bearer JWT | 20 / 60s / user | Verify canonical ECDSA sig & commit `final_sha256` atomically |
| `GET` | `/v1/records` | Bearer JWT | 30 / 60s / user | Paginated signing history (`?cursor=&limit=20`) |
| `POST` | `/v1/records/:recordId/withdraw` | Bearer JWT (fresh auth ≤15m) | 10 / 60s / user | Mark a record `WITHDRAWN` with reason (never deletes history!) |
| `GET` | `/v1/verify/:recordId` | Public + Turnstile* | 30 / 60s / IP | Public verification payload for browser local hashing |

*\*On the web verifier, require `X-Turnstile-Token` (verified via Cloudflare's `siteverify` endpoint) and optionally issue a short-lived signed verify cookie for repeat checks within 5 minutes so users checking 2–3 PDFs don't re-trigger Turnstile every click.*

### Key Payload Contracts

#### `POST /v1/keys`
```json
// Request
{
  "challenge_id": "reg_...",
  "public_key_spki": "<base64url DER SPKI>",
  "pop_signature": "<base64url 64-byte P1363>",
  "device_label": "Pixel 8 Pro",
  "hardware_backed": "STRONGBOX"
}
// Canonical PoP message signed by the NEW device key:
// "SignOwn:reg:v1|<challenge_id>|<nonce>|<user_id>|<key_fingerprint_hex>"
```

#### `POST /v1/records`
```json
// Request
{
  "record_id": "K7P2M9X4Q8R5T3W6",
  "key_id": "uuid",
  "final_sha256": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
  "signature": "<base64url 64-byte P1363>",
  "idempotency_key": "client-uuidv4",
  "file_size_bytes": 248192,
  "page_count": 3,
  "pdf_sig_embedded": true,
  "doc_label": null
}
// Canonical signing message verified by Worker:
// "SignOwn:v1|<record_id>|<nonce>|<final_sha256>|<key_id>|<expires_at_ms>"

// Response 201 Created
{
  "record_id": "K7P2M9X4Q8R5T3W6",
  "verify_url": "https://verify.signown.app/r/K7P2M9X4Q8R5T3W6",
  "signed_at": 1798106630000,
  "key_fingerprint": "9f86d081884c7d65...",
  "status": "VALID"
}
```
*Idempotency rule:* If `(user_id, idempotency_key)` already exists in `signing_records`, return the existing record with `200 OK` (handles mobile retry after dropped response).

#### `GET /v1/verify/:recordId`
```json
// Response 200 OK (NO raw email exposed by default!)
{
  "record_id": "K7P2M9X4Q8R5T3W6",
  "final_sha256": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
  "status": "VALID",
  "signed_at": 1798106630000,
  "withdrawn_at": null,
  "withdrawn_reason": null,
  "file_size_bytes": 248192,
  "page_count": 3,
  "pdf_sig_embedded": true,
  "signer": {
    "display_name": "Muhammad Imran",
    "masked_email": "m***@gmail.com",
    "public_label": null
  },
  "key": {
    "fingerprint": "9f86d081884c7d65",
    "device_label": "Pixel 8 Pro",
    "hardware_backed": "STRONGBOX",
    "status": "ACTIVE",
    "revoked_at": null,
    "revoked_before_signing": false
  },
  "trust_notice": "Matches record registered by this SignOwn account's device key. Not an accredited CA or government identity certificate."
}
```
*Caching:* Set `Cache-Control: public, max-age=30, stale-while-revalidate=30` so bursts of verification scans stay fast while key revocations propagate within 30 seconds.

---

## 7. Cryptographic Design & Android Details

### 7.1 Keystore Configuration (Signing Key)
- Algorithm: `EC` / `secp256r1` (NIST P-256), `SHA256withECDSA`.
- Try **StrongBox** first (`setIsStrongBoxBacked(true)` on API 28+); gracefully fall back to hardware **TEE** on devices without StrongBox (`StrongBoxUnavailableException`).
- `setUserAuthenticationRequired(true)`
- `setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)` (per-use auth on API 30+, so **every** signing operation requires a fresh biometric verification via `BiometricPrompt.CryptoObject`).
- `setInvalidatedByBiometricEnrollment(true)` — if someone registers a new fingerprint on the phone, the key becomes permanently unusable and forces fresh device enrollment!
- Separate key alias for **local signature image vault**: AES-256-GCM key (`signown_vault_key_v1`) encrypting the transparent PNG (`iv || ciphertext || tag`).

### 7.2 DER ↔ P1363 Conversion Requirement
- Android `java.security.Signature` outputs **ASN.1 DER**: `0x30 len 0x02 rLen r 0x02 sLen s`.
- WebCrypto `crypto.subtle.verify({ name: 'ECDSA', hash: 'SHA-256' }, ...)` requires raw **IEEE P1363**: fixed 32-byte big-endian `r` + fixed 32-byte big-endian `s` (**64 bytes total**).
- Strip leading `0x00` padding byte if present; left-pad with `0x00` if shorter than 32 bytes. Write unit tests with known DER vectors containing 31-byte and 33-byte integers!

### 7.3 Dual-Layer PDF Protection (Recommended)
1. **Layer 1 — SignOwn Hash Ledger (Universal, Fast):**
   Embeds the transparent signature image + small QR code (`https://verify.signown.app/r/<record_id>`) into the PDF, saves the final PDF, computes SHA-256 of the *entire* file, and commits it to D1.
2. **Layer 2 — Embedded PDF Signature (PAdES / CMS ByteRange):**
   Generate a self-signed X.509 certificate wrapping the device's Keystore EC P-256 public key (subject CN = display name + key fingerprint). Embed a standard PDF `/Type /Sig` dictionary (`adbe.pkcs7.detached` or `ETSI.CAdES.detached`) using `PdfBox-Android` + lightweight `BouncyCastle` behind a `PdfSigner` interface.
   - *Order matters:* Build the PDF with signature appearance + QR + reserved `/Contents` placeholder → compute `ByteRange` digest → **single biometric prompt** (or session-bound multi-step) signs both the CMS attribute digest *and* the canonical SignOwn ledger string → write CMS bytes into `/Contents` → compute `final_sha256` over the **entire final file** → submit to `POST /v1/records`.
   - *Note on `PdfBox-Android` maintenance:* `TomRoush/PdfBox-Android` (Apache 2.0) last released `2.0.26.0` in early 2023. Isolate it behind a clean `PdfSigner` interface so you avoid AGPL/commercial lock-in (iText AGPL, Apryse/Nutrient paid) and can swap libraries cleanly later. **Start with Layer 1 working first, then add Layer 2 in Phase 3b** if CMS signing risks slowing the MVP.

### 7.4 Biometric Prompt UX Tip
Because `AUTH_BIOMETRIC_STRONG` with `timeout = 0` allows only **one** `Signature.sign()` call per fingerprint tap, you have two clean options:
- **Option A (Simplest, MVP):** Sign *one* thing per tap — e.g., when using Layer 1 (QR + hash ledger), the single fingerprint tap signs the canonical ledger payload directly!
- **Option B (Dual-Layer Single Tap):** Use a 10-second `setUserAuthenticationParameters(10, AUTH_BIOMETRIC_STRONG)` *only if* you sign both CMS digest and ledger payload in sequence immediately after one prompt — OR sign a single combined `ByteRange` digest and have the Worker verify the CMS `signedAttrs` (more Worker CPU/ASN.1 code, less recommended on free tier). Option A for Phase 3a, Option B (with 10s window checked strictly) for Phase 3b.

### 7.5 On-Device Paper Signature Cleanup Pipeline
No server upload and no giant ML model needed — classical computer vision handles white/lined paper cleanly in <300 ms on any modern Android phone:
1. Display a fresh **6-character alphanumeric one-time code** (CSPRNG, avoids ambiguous `0/O/1/I`).
2. User writes signature next to the code and photographs both (CameraX with framing guides).
3. Optional on-device **ML Kit Text Recognition (bundled)** verifies the code appears in the photo as a freshness UX check *(never sent to server)*.
4. User crops to the signature box (manual draggable 4-corner handles for perspective warp — way more reliable than flaky auto-crop).
5. Convert to grayscale → **illumination normalization** (divide image by a wide Gaussian blur or morphological closing to remove shadows and yellowish paper tint!).
6. Compute soft alpha ramp between dark ink threshold and light paper threshold (preserves smooth anti-aliased pen strokes instead of jagged 1-bit cutouts).
7. Optional ink tint selector (original / fountain blue / deep black) + trim transparent margins + export PNG → encrypt with `signown_vault_key_v1` → save to `context.filesDir/vault/`.
8. Add `android:allowBackup="false"` and explicit `data_extraction_rules.xml` exclusions so Android Auto Backup never uploads the vault.

### 7.6 PDF Coordinate Mapping Checklist
The #1 Android PDF placement bug is offset/flipped stamps. Always convert Compose overlay coordinates using the PDF page's effective rectangle:
- Compose origin: **top-left**, pixels (`dp * density`).
- PDF origin: **bottom-left**, points (1/72 inch).
- Account for `CropBox` (fallback to `MediaBox`), zoom/pan offset, aspect-fit letterbox padding, and `/Rotate` (`0°`, `90°`, `180°`, `270°`).
- **Write an automated test PDF set** containing rotated, cropped, A4, US Letter, and landscape pages.

---

## 8. Web Verification Page (Workers Static Assets)

Hosted as a lightweight static SPA (Vite + TypeScript + Preact/Vanilla — tiny bundle, instant load on mobile data after scanning a QR code).

- **Route:** `/r/:recordId` (SPA fallback configured in `wrangler.jsonc` `assets.not_found_handling: "single-page-application"`).
- **Privacy Guarantee:** Banner reads *"Your PDF never leaves this browser — verification runs locally using SHA-256."*
- **Local Hashing:** `crypto.subtle.digest('SHA-256', await file.arrayBuffer())` for files up to ~100 MB (fast, hardware-accelerated in modern browsers). Show clear error if >250 MB mobile RAM limit and offer streaming SHA-256 (Phase 2).
- **Verification Verdict Matrix (5 Explicit States):**

| State | Color | Displayed Message |
|---|---|---|
| `MATCH_VALID` | Green | **Verified match.** Exact file recorded by `<signer>` on `<date>`. Key is active. |
| `MATCH_KEY_REVOKED_AFTER_SIGN` | Amber | **Match — key later revoked.** File matches the record signed on `<signed_at>`, before the signer revoked this device key on `<revoked_at>`. Confirm with the sender if unexpected. |
| `MATCH_RECORD_WITHDRAWN` | Amber/Red | **Record withdrawn.** File matches a record that the signer later withdrew on `<date>` (`<reason>`). |
| `MISMATCH_TAMPERED` | Red | **File modified — mismatch.** This PDF is NOT byte-identical to the recorded document. Even a 1-byte edit, re-save, or print-to-PDF breaks the match. |
| `NOT_FOUND` | Gray | **Record not found.** Invalid QR code or unknown record ID. |

---

## 9. Threat Model & Mitigations

| Threat | Mitigation | Residual Risk / Honest Note |
|---|---|---|
| **Copied signature image pasted on fake PDF** | Image alone has no D1 record or valid ECDSA signature; verifier checks `final_sha256` against ledger | Recipient must actually scan the QR and select the PDF to detect forgery |
| **1-byte edit / re-save / annotation added after signing** | SHA-256 avalanche invalidates hash immediately → Red `MISMATCH_TAMPERED` | Even benign viewers that "re-save/optimize" PDFs break the hash — educate users to share the original file |
| **Stolen unlocked phone** | Signing requires `AUTH_BIOMETRIC_STRONG` per use (`CryptoObject`); adding a new fingerprint invalidates the key | Attacker could still trigger revocation? No — revocation requires fresh re-authentication |
| **Lost / stolen phone (post-loss)** | User signs into SignOwn from another device/web & calls `POST /v1/keys/:keyId/revoke` → blocks all future signing; older docs show amber `revoked_after_signing` | Cannot retroactively stop someone who somehow signed *before* revocation |
| **Replayed signing challenge** | CSPRNG nonce marked `used_at` atomically in D1 `batch()` + `UNIQUE` constraint on `(user_id, idempotency_key)` | None (single-use) |
| **Swapped PDF hash on a signed challenge** | Signature covers canonical domain-separated string binding `record_id`, `nonce`, `final_sha256`, `key_id`, `expires_at` | None |
| **Compromised SignOwn account** | User can revoke keys and `logout-all` (`session_version` bump); fresh auth (`auth_time ≤ 15m`) required for revocation | Full SignOwn account takeover allows attacker to register a *new* device key — mitigate by showing `key_fingerprint` & `created_at` on verify page |
| **Bot scraping `/v1/verify/:id` to burn D1 quota** | 80-bit random `record_id`, Turnstile token, edge `Cache-Control`, WAF + Worker rate limiting, **no D1 writes on GET** | Distributed DoS could still burn Worker requests (100k/day free cap) — Workers Paid (\$5/mo) removes hard daily cap |
| **QR code swap (attacker puts fake QR on PDF)** | Changing QR changes PDF bytes (breaks original record hash if someone checks original ID). Attacker could register *their own* record under *their own* SignOwn account — verify page prominently displays **signer identity & masked email** | Verifiers must check **who** signed, not just "green badge" |

---

## 10. Recommended Repo Structure

Keep everything in one clean monorepo so shared cryptographic vector specs and API types stay in sync:

```text
signown/
├── apps/
│   ├── api/                 # Cloudflare Worker (Hono + TS + D1 + Cron)
│   │   ├── migrations/      # 0001_init.sql, 0002_clerk_identity.sql
│   │   ├── src/
│   │   │   ├── routes/      # auth.ts, keys.ts, challenges.ts, records.ts, verify.ts
│   │   │   ├── lib/         # clerk.ts, jwt.ts, webcrypto.ts, turnstile.ts, ids.ts
│   │   │   └── index.ts
│   │   ├── test/            # Vitest + Miniflare (includes DER/P1363 & tamper tests)
│   │   └── wrangler.jsonc
│   ├── verify-web/          # Static Vite + TS SPA served via Workers Static Assets
│   │   └── src/             # Local SHA-256 hasher, Turnstile widget, 5-state verdict UI
│   └── android/             # Kotlin + Jetpack Compose + Material 3
│       ├── app/
│       ├── core-crypto/     # Keystore, BiometricPrompt, DER->P1363, AES-GCM vault
│       ├── core-cv/         # Paper cleanup, illumination norm, soft alpha matting
│       └── core-pdf/        # PdfSigner interface, QR embed, coord transform, optional PAdES
├── packages/
│   └── shared/              # Canonical message format spec, Zod/JSON schemas, test vectors
└── docs/
    └── threat-model.md
```

---

## 11. Phased MVP Roadmap

Aligned strictly with your MVP order — **skip admin panels, microservices, and cloud PDF storage**.

| Phase | Deliverables | Exit Criteria / Done When |
|---|---|---|
| **0. Repo & Spec** | Monorepo skeleton, `wrangler.jsonc`, `0001_init.sql`, shared canonical signing spec & cross-platform ECDSA test vectors (Android DER ↔ WebCrypto P1363) | Worker test passes verifying an Android-generated P-256 signature via `crypto.subtle` |
| **1. Auth & Key Registration** | Clerk sign-in → `POST /v1/auth/clerk` → HS256 JWT; Keystore EC P-256 gen + `POST /v1/keys` with PoP signature; `GET /v1/keys` | User logs in, registers StrongBox/TEE key with fingerprint, sees device key active in D1 |
| **2. Signature Capture & Vault** | One-time code display, CameraX capture, optional ML Kit OCR check, 4-corner crop, illumination cleanup + soft alpha PNG, AES-256-GCM encrypted local vault | Paper photo turns into crisp transparent PNG saved encrypted; survives restart; excluded from cloud backup |
| **3. PDF Signing & Ledger Commit** | PDF picker, zoomable placement canvas (signature + QR), coordinate mapper, `POST /v1/challenges`, embed visual sig + QR, biometric confirm, final SHA-256, `POST /v1/records`, idempotent retry + history screen | Signed PDF opens cleanly on desktop/mobile; D1 stores exact `final_sha256` & `signature`; editing 1 byte breaks match |
| **4. Web Verify Page** | Static SPA on Workers Static Assets, Turnstile, `GET /v1/verify/:id`, local browser SHA-256 hashing, 5-state verdict UI | Scanning QR on a separate phone & picking the PDF shows green **MATCH**; edited PDF shows red **MISMATCH** |
| **5. Key Revocation & Recovery** | `POST /v1/keys/:keyId/revoke`, `POST /v1/records/:id/withdraw`, fresh-auth enforcement, new-device onboarding banner, daily nonce cleanup cron | Revoked key cannot sign new docs (`403`); pre-revocation doc shows amber warning; new phone registers smoothly |
| **6. Post-MVP (Optional)** | Embedded CMS/PAdES Layer 2 (if not done in Phase 3), Android Key Attestation verification, RFC 3161 TSA trusted timestamping, opt-in E2EE R2 backup of signature PNG, web-based revocation portal, iOS client | Only after Phases 1–5 are battle-tested |

---

## 12. Cost & Scale Projection

| Scale | Daily API Calls | D1 Writes / Day | Storage / Year | Monthly Cost |
|---|---|---|---|---|
| **MVP / Early Beta** (500 signs/day, 2,000 verifies/day) | ~4,000 | ~2,500 | ~25 MB | **\$0 / mo** (Workers Free) |
| **Growth** (10,000 signs/day, 30,000 verifies/day) | ~60,000 | ~40,000 | ~500 MB | **\$0 / mo** (nearing free cap → upgrade soon) |
| **Production** (100,000 signs/day, 300,000 verifies/day) | ~600,000 | ~400,000 | ~5 GB | **~\$5–15 / mo** (Workers Paid base + small D1 storage/write overage) |

---

## 13. Decisions to Confirm Before Building

1. **Public signer privacy default:** On `GET /v1/verify/:recordId`, should the page show `display_name` + masked email (`m***@gmail.com`) by default (recommended), or full email?
2. **Embedded PDF signature in v1:** Ship **Phase 3a (QR + hash ledger only)** first for speed, or include **Layer 2 embedded PAdES/CMS** inside the PDF from the start?
3. **Domain & Workspace:** Do you want to scaffold the `signown/` monorepo in a new GitHub repo or inside an existing folder, and do you already have a domain (e.g., `signown.app`) on Cloudflare?
4. **Optional Web Revocation Page:** Should a lost-phone user be able to revoke their device key from a tiny `/account` tab on the web app (via Clerk) in addition to signing in on a replacement Android phone? *(Strongly recommended — a user who lost their only phone needs a browser path to revoke it!)*
