-- SignOwn D1 Schema (SQLite)
-- Migration 0001_init.sql
--
-- Notes:
-- - All timestamps are UTC Unix epoch milliseconds (INTEGER).
-- - Multi-statement atomic writes must use env.DB.batch([...]), never BEGIN/COMMIT.
-- - Do NOT log public GET /v1/verify/:id reads to audit_log to protect the 100k/day D1 free write cap.

PRAGMA foreign_keys = ON;

CREATE TABLE users (
  id                TEXT PRIMARY KEY,              -- internal UUIDv4
  google_sub        TEXT NOT NULL UNIQUE,          -- immutable Google subject ID
  email             TEXT NOT NULL,
  email_verified    INTEGER NOT NULL CHECK (email_verified IN (0, 1)),
  display_name      TEXT NOT NULL,
  public_label      TEXT,                          -- optional user-configured public label
  show_masked_email INTEGER NOT NULL DEFAULT 1 CHECK (show_masked_email IN (0, 1)),
  session_version   INTEGER NOT NULL DEFAULT 1,    -- increment to invalidate all active JWTs
  created_at        INTEGER NOT NULL,
  updated_at        INTEGER NOT NULL
);

CREATE TABLE device_keys (
  id                TEXT PRIMARY KEY,              -- key_id (UUIDv4)
  user_id           TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  device_label      TEXT NOT NULL,                 -- e.g. "Pixel 8 Pro"
  algorithm         TEXT NOT NULL CHECK (algorithm = 'ECDSA_P256_SHA256'),
  public_key_spki   TEXT NOT NULL,                 -- base64url SPKI DER
  key_fingerprint   TEXT NOT NULL UNIQUE,          -- SHA-256 hex of SPKI bytes
  hardware_backed   TEXT NOT NULL CHECK (hardware_backed IN ('STRONGBOX', 'TEE', 'SOFTWARE', 'UNKNOWN')),
  attestation_json  TEXT,                          -- optional Phase 2 Android Key Attestation summary
  status            TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'REVOKED')),
  created_at        INTEGER NOT NULL,
  revoked_at        INTEGER,
  revoked_reason    TEXT CHECK (revoked_reason IN ('LOST_DEVICE', 'STOLEN_DEVICE', 'ROTATED', 'SUSPECTED_COMPROMISE', 'OTHER')),
  CHECK ((status = 'ACTIVE' AND revoked_at IS NULL) OR (status = 'REVOKED' AND revoked_at IS NOT NULL))
);

CREATE INDEX idx_device_keys_user_status ON device_keys(user_id, status);

CREATE TABLE challenges (
  id                TEXT PRIMARY KEY,              -- record_id (SIGN_RECORD) or reg_id (REGISTER_KEY)
  purpose           TEXT NOT NULL CHECK (purpose IN ('REGISTER_KEY', 'SIGN_RECORD')),
  user_id           TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  key_id            TEXT REFERENCES device_keys(id) ON DELETE CASCADE,
  nonce             TEXT NOT NULL,                 -- 32-byte CSPRNG, base64url
  expires_at        INTEGER NOT NULL,
  used_at           INTEGER,
  created_at        INTEGER NOT NULL
);

CREATE INDEX idx_challenges_expiry ON challenges(expires_at);
CREATE INDEX idx_challenges_user ON challenges(user_id, purpose, created_at DESC);

CREATE TABLE signing_records (
  record_id         TEXT PRIMARY KEY,              -- 16-char CSPRNG Crockford Base32 (80 bits)
  user_id           TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  key_id            TEXT NOT NULL REFERENCES device_keys(id) ON DELETE RESTRICT,
  final_sha256      TEXT NOT NULL CHECK (length(final_sha256) = 64),
  challenge_sig     TEXT NOT NULL,                 -- base64url IEEE P1363 ECDSA signature
  doc_label         TEXT,                          -- optional short label (default NULL for privacy)
  file_size_bytes   INTEGER,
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

CREATE TABLE audit_log (
  id                INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id           TEXT REFERENCES users(id) ON DELETE SET NULL,
  actor_key_id      TEXT REFERENCES device_keys(id) ON DELETE SET NULL,
  event_type        TEXT NOT NULL,
  target_id         TEXT,
  metadata_json     TEXT,
  ip_country        TEXT,
  created_at        INTEGER NOT NULL
);

CREATE INDEX idx_audit_log_user_time ON audit_log(user_id, created_at DESC);
