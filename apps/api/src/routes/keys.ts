import {
  buildKeyRegistrationMessage,
  RegisterKeyRequestSchema,
  RevokeKeyRequestSchema,
} from "@signown/shared";
import { Hono } from "hono";
import { apiError } from "../lib/errors.ts";
import { generateChallengeId, generateNonce, generateUuid } from "../lib/ids.ts";
import { computeKeyFingerprint, verifyEcdsaP256Signature } from "../lib/webcrypto.ts";
import { requireAuth, requireFreshAuth } from "../middleware/auth.ts";
import type { AppVariables, Env } from "../types.ts";

const REG_CHALLENGE_TTL_MS = 5 * 60_000;

export const keyRoutes = new Hono<{ Bindings: Env; Variables: AppVariables }>();

interface KeyRow {
  id: string;
  device_label: string;
  algorithm: string;
  key_fingerprint: string;
  hardware_backed: string;
  status: string;
  created_at: number;
  revoked_at: number | null;
  revoked_reason: string | null;
}

keyRoutes.post("/keys/challenge", requireAuth, async (c) => {
  const { userId } = c.get("auth");
  const challengeId = generateChallengeId("reg");
  const nonce = generateNonce(32);
  const nowMs = Date.now();
  const expiresAtMs = nowMs + REG_CHALLENGE_TTL_MS;

  await c.env.DB.prepare(
    `INSERT INTO challenges (id, purpose, user_id, key_id, nonce, expires_at, created_at)
     VALUES (?1, 'REGISTER_KEY', ?2, NULL, ?3, ?4, ?5)`,
  )
    .bind(challengeId, userId, nonce, expiresAtMs, nowMs)
    .run();

  return c.json({
    challenge_id: challengeId,
    nonce,
    expires_at: expiresAtMs,
  });
});

keyRoutes.post("/keys", requireAuth, async (c) => {
  const { userId } = c.get("auth");
  const parsed = RegisterKeyRequestSchema.safeParse(await c.req.json().catch(() => null));
  if (!parsed.success) {
    return apiError(c, 400, "INVALID_REQUEST", parsed.error.issues[0]?.message ?? "Invalid body.");
  }

  const nowMs = Date.now();
  const challenge = await c.env.DB.prepare(
    `SELECT id, nonce, expires_at, used_at FROM challenges
     WHERE id = ?1 AND user_id = ?2 AND purpose = 'REGISTER_KEY'`,
  )
    .bind(parsed.data.challenge_id, userId)
    .first<{ id: string; nonce: string; expires_at: number; used_at: number | null }>();

  if (!challenge) {
    return apiError(c, 404, "CHALLENGE_NOT_FOUND", "Registration challenge not found.");
  }
  if (challenge.used_at !== null) {
    return apiError(c, 409, "CHALLENGE_USED", "Registration challenge was already used.");
  }
  if (challenge.expires_at <= nowMs) {
    return apiError(c, 410, "CHALLENGE_EXPIRED", "Registration challenge expired. Please retry.");
  }

  const keyFingerprint = await computeKeyFingerprint(parsed.data.public_key_spki);
  const message = buildKeyRegistrationMessage({
    challengeId: challenge.id,
    nonce: challenge.nonce,
    userId,
    keyFingerprintHex: keyFingerprint,
  });

  const validSig = await verifyEcdsaP256Signature(
    parsed.data.public_key_spki,
    parsed.data.pop_signature,
    message,
  );
  if (!validSig) {
    return apiError(c, 400, "INVALID_POP_SIGNATURE", "Proof-of-possession signature failed.");
  }

  const existingFp = await c.env.DB.prepare("SELECT id FROM device_keys WHERE key_fingerprint = ?1")
    .bind(keyFingerprint)
    .first<{ id: string }>();
  if (existingFp) {
    return apiError(c, 409, "KEY_EXISTS", "This public key is already registered.");
  }

  const keyId = generateUuid();
  const country = (c.req.raw.cf as { country?: string } | undefined)?.country ?? null;

  await c.env.DB.batch([
    c.env.DB.prepare("UPDATE challenges SET used_at = ?1 WHERE id = ?2 AND used_at IS NULL").bind(
      nowMs,
      challenge.id,
    ),
    c.env.DB.prepare(
      `INSERT INTO device_keys
       (id, user_id, device_label, algorithm, public_key_spki, key_fingerprint, hardware_backed, status, created_at)
       VALUES (?1, ?2, ?3, 'ECDSA_P256_SHA256', ?4, ?5, ?6, 'ACTIVE', ?7)`,
    ).bind(
      keyId,
      userId,
      parsed.data.device_label,
      parsed.data.public_key_spki,
      keyFingerprint,
      parsed.data.hardware_backed,
      nowMs,
    ),
    c.env.DB.prepare(
      `INSERT INTO audit_log (user_id, actor_key_id, event_type, target_id, metadata_json, ip_country, created_at)
       VALUES (?1, ?2, 'KEY_REGISTERED', ?2, ?3, ?4, ?5)`,
    ).bind(
      userId,
      keyId,
      JSON.stringify({ hardware_backed: parsed.data.hardware_backed }),
      country,
      nowMs,
    ),
  ]);

  return c.json(
    {
      key_id: keyId,
      key_fingerprint: keyFingerprint,
      device_label: parsed.data.device_label,
      hardware_backed: parsed.data.hardware_backed,
      status: "ACTIVE",
      created_at: nowMs,
    },
    201,
  );
});

keyRoutes.get("/keys", requireAuth, async (c) => {
  const { userId } = c.get("auth");
  const { results } = await c.env.DB.prepare(
    `SELECT id, device_label, algorithm, key_fingerprint, hardware_backed, status, created_at, revoked_at, revoked_reason
     FROM device_keys WHERE user_id = ?1 ORDER BY created_at DESC`,
  )
    .bind(userId)
    .all<KeyRow>();

  return c.json({ keys: results });
});

keyRoutes.post("/keys/:keyId/revoke", requireAuth, requireFreshAuth, async (c) => {
  const { userId } = c.get("auth");
  const keyId = c.req.param("keyId");
  const parsed = RevokeKeyRequestSchema.safeParse(await c.req.json().catch(() => ({})));
  if (!parsed.success) {
    return apiError(c, 400, "INVALID_REQUEST", "Invalid revocation reason.");
  }

  const keyRow = await c.env.DB.prepare(
    "SELECT id, status, revoked_at FROM device_keys WHERE id = ?1 AND user_id = ?2",
  )
    .bind(keyId, userId)
    .first<{ id: string; status: string; revoked_at: number | null }>();

  if (!keyRow) {
    return apiError(c, 404, "KEY_NOT_FOUND", "Device key not found.");
  }
  if (keyRow.status === "REVOKED") {
    return c.json({ key_id: keyId, status: "REVOKED", revoked_at: keyRow.revoked_at });
  }

  const nowMs = Date.now();
  const country = (c.req.raw.cf as { country?: string } | undefined)?.country ?? null;

  await c.env.DB.batch([
    c.env.DB.prepare(
      `UPDATE device_keys SET status = 'REVOKED', revoked_at = ?1, revoked_reason = ?2
       WHERE id = ?3 AND user_id = ?4 AND status = 'ACTIVE'`,
    ).bind(nowMs, parsed.data.reason, keyId, userId),
    c.env.DB.prepare(
      `INSERT INTO audit_log (user_id, actor_key_id, event_type, target_id, metadata_json, ip_country, created_at)
       VALUES (?1, ?2, 'KEY_REVOKED', ?2, ?3, ?4, ?5)`,
    ).bind(userId, keyId, JSON.stringify({ reason: parsed.data.reason }), country, nowMs),
  ]);

  return c.json({
    key_id: keyId,
    status: "REVOKED",
    revoked_at: nowMs,
    revoked_reason: parsed.data.reason,
  });
});
