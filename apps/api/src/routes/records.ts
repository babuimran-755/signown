import {
  buildSigningRecordMessage,
  CommitRecordRequestSchema,
  CreateChallengeRequestSchema,
  WithdrawRecordRequestSchema,
} from "@signown/shared";
import { Hono } from "hono";
import { apiError } from "../lib/errors.ts";
import { generateNonce, generateRecordId } from "../lib/ids.ts";
import { verifyEcdsaP256Signature } from "../lib/webcrypto.ts";
import { requireAuth, requireFreshAuth } from "../middleware/auth.ts";
import type { AppVariables, Env } from "../types.ts";

const SIGN_CHALLENGE_TTL_MS = 15 * 60_000; // 15 min so users aren't rushed while placing signatures

export const recordRoutes = new Hono<{ Bindings: Env; Variables: AppVariables }>();

recordRoutes.post("/challenges", requireAuth, async (c) => {
  const { userId } = c.get("auth");
  const parsed = CreateChallengeRequestSchema.safeParse(await c.req.json().catch(() => null));
  if (!parsed.success) {
    return apiError(c, 400, "INVALID_REQUEST", "Provide a valid key_id.");
  }

  const keyRow = await c.env.DB.prepare(
    "SELECT id, status FROM device_keys WHERE id = ?1 AND user_id = ?2",
  )
    .bind(parsed.data.key_id, userId)
    .first<{ id: string; status: string }>();

  if (!keyRow) return apiError(c, 404, "KEY_NOT_FOUND", "Device key not found.");
  if (keyRow.status !== "ACTIVE") {
    return apiError(c, 403, "KEY_REVOKED", "This device key has been revoked and cannot sign.");
  }

  const recordId = generateRecordId(16);
  const nonce = generateNonce(32);
  const nowMs = Date.now();
  const expiresAtMs = nowMs + SIGN_CHALLENGE_TTL_MS;

  await c.env.DB.prepare(
    `INSERT INTO challenges (id, purpose, user_id, key_id, nonce, expires_at, created_at)
     VALUES (?1, 'SIGN_RECORD', ?2, ?3, ?4, ?5, ?6)`,
  )
    .bind(recordId, userId, keyRow.id, nonce, expiresAtMs, nowMs)
    .run();

  const base = c.env.VERIFY_BASE_URL.replace(/\/+$/, "");
  return c.json(
    {
      record_id: recordId,
      nonce,
      expires_at: expiresAtMs,
      verify_url: `${base}/r/${recordId}`,
    },
    201,
  );
});

recordRoutes.post("/records", requireAuth, async (c) => {
  const { userId } = c.get("auth");
  const parsed = CommitRecordRequestSchema.safeParse(await c.req.json().catch(() => null));
  if (!parsed.success) {
    return apiError(c, 400, "INVALID_REQUEST", parsed.error.issues[0]?.message ?? "Invalid body.");
  }

  const base = c.env.VERIFY_BASE_URL.replace(/\/+$/, "");

  // Idempotent retry check for flaky mobile networks
  const existingByIdem = await c.env.DB.prepare(
    `SELECT r.record_id, r.signed_at, r.status, k.key_fingerprint
     FROM signing_records r
     JOIN device_keys k ON k.id = r.key_id
     WHERE r.user_id = ?1 AND r.idempotency_key = ?2`,
  )
    .bind(userId, parsed.data.idempotency_key)
    .first<{ record_id: string; signed_at: number; status: string; key_fingerprint: string }>();

  if (existingByIdem) {
    return c.json({
      record_id: existingByIdem.record_id,
      verify_url: `${base}/r/${existingByIdem.record_id}`,
      signed_at: existingByIdem.signed_at,
      key_fingerprint: existingByIdem.key_fingerprint,
      status: existingByIdem.status,
    });
  }

  const nowMs = Date.now();
  const row = await c.env.DB.prepare(
    `SELECT ch.id AS challenge_id, ch.nonce, ch.expires_at, ch.used_at, ch.key_id,
            k.public_key_spki, k.key_fingerprint, k.status AS key_status
     FROM challenges ch
     JOIN device_keys k ON k.id = ch.key_id
     WHERE ch.id = ?1 AND ch.user_id = ?2 AND ch.purpose = 'SIGN_RECORD'`,
  )
    .bind(parsed.data.record_id, userId)
    .first<{
      challenge_id: string;
      nonce: string;
      expires_at: number;
      used_at: number | null;
      key_id: string;
      public_key_spki: string;
      key_fingerprint: string;
      key_status: string;
    }>();

  if (!row) return apiError(c, 404, "CHALLENGE_NOT_FOUND", "Signing challenge not found.");
  if (row.key_id !== parsed.data.key_id) {
    return apiError(c, 400, "KEY_MISMATCH", "Challenge does not belong to this device key.");
  }
  if (row.key_status !== "ACTIVE") {
    return apiError(c, 403, "KEY_REVOKED", "This device key has been revoked and cannot sign.");
  }
  if (row.used_at !== null) {
    return apiError(c, 409, "CHALLENGE_USED", "Signing challenge was already used.");
  }
  if (row.expires_at <= nowMs) {
    return apiError(c, 410, "CHALLENGE_EXPIRED", "Signing challenge expired. Please try again.");
  }

  const canonicalMessage = buildSigningRecordMessage({
    recordId: parsed.data.record_id,
    nonce: row.nonce,
    finalSha256Hex: parsed.data.final_sha256,
    keyId: row.key_id,
    expiresAtMs: row.expires_at,
  });

  const validSig = await verifyEcdsaP256Signature(
    row.public_key_spki,
    parsed.data.signature,
    canonicalMessage,
  );
  if (!validSig) {
    return apiError(c, 400, "INVALID_SIGNATURE", "Signature verification against device key failed.");
  }

  const country = (c.req.raw.cf as { country?: string } | undefined)?.country ?? null;

  await c.env.DB.batch([
    c.env.DB.prepare("UPDATE challenges SET used_at = ?1 WHERE id = ?2 AND used_at IS NULL").bind(
      nowMs,
      row.challenge_id,
    ),
    c.env.DB.prepare(
      `INSERT INTO signing_records
       (record_id, user_id, key_id, final_sha256, challenge_sig, doc_label, file_size_bytes, page_count, pdf_sig_embedded, idempotency_key, status, signed_at)
       VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, 'VALID', ?11)`,
    ).bind(
      parsed.data.record_id,
      userId,
      row.key_id,
      parsed.data.final_sha256,
      parsed.data.signature,
      parsed.data.doc_label ?? null,
      parsed.data.file_size_bytes ?? null,
      parsed.data.page_count ?? null,
      parsed.data.pdf_sig_embedded ? 1 : 0,
      parsed.data.idempotency_key,
      nowMs,
    ),
    c.env.DB.prepare(
      `INSERT INTO audit_log (user_id, actor_key_id, event_type, target_id, ip_country, created_at)
       VALUES (?1, ?2, 'RECORD_COMMITTED', ?3, ?4, ?5)`,
    ).bind(userId, row.key_id, parsed.data.record_id, country, nowMs),
  ]);

  return c.json(
    {
      record_id: parsed.data.record_id,
      verify_url: `${base}/r/${parsed.data.record_id}`,
      signed_at: nowMs,
      key_fingerprint: row.key_fingerprint,
      status: "VALID",
    },
    201,
  );
});

recordRoutes.get("/records", requireAuth, async (c) => {
  const { userId } = c.get("auth");
  const limitParam = Number(c.req.query("limit") ?? 20);
  const limit = Number.isFinite(limitParam) ? Math.min(Math.max(Math.trunc(limitParam), 1), 50) : 20;
  const cursor = Number(c.req.query("cursor") ?? 0);

  const query = cursor > 0
    ? c.env.DB.prepare(
        `SELECT r.record_id, r.final_sha256, r.doc_label, r.file_size_bytes, r.page_count,
                r.pdf_sig_embedded, r.status, r.signed_at, r.withdrawn_at,
                k.id AS key_id, k.device_label, k.key_fingerprint, k.status AS key_status
         FROM signing_records r
         JOIN device_keys k ON k.id = r.key_id
         WHERE r.user_id = ?1 AND r.signed_at < ?2
         ORDER BY r.signed_at DESC
         LIMIT ?3`,
      ).bind(userId, cursor, limit + 1)
    : c.env.DB.prepare(
        `SELECT r.record_id, r.final_sha256, r.doc_label, r.file_size_bytes, r.page_count,
                r.pdf_sig_embedded, r.status, r.signed_at, r.withdrawn_at,
                k.id AS key_id, k.device_label, k.key_fingerprint, k.status AS key_status
         FROM signing_records r
         JOIN device_keys k ON k.id = r.key_id
         WHERE r.user_id = ?1
         ORDER BY r.signed_at DESC
         LIMIT ?2`,
      ).bind(userId, limit + 1);

  const { results } = await query.all<Record<string, unknown>>();
  const hasMore = results.length > limit;
  const items = hasMore ? results.slice(0, limit) : results;
  const nextCursor = hasMore ? (items[items.length - 1]?.signed_at as number | null) : null;

  return c.json({ records: items, next_cursor: nextCursor });
});

recordRoutes.post("/records/:recordId/withdraw", requireAuth, requireFreshAuth, async (c) => {
  const { userId } = c.get("auth");
  const recordId = c.req.param("recordId");
  const parsed = WithdrawRecordRequestSchema.safeParse(await c.req.json().catch(() => null));
  if (!parsed.success) {
    return apiError(c, 400, "INVALID_REQUEST", "Provide a short withdrawal reason.");
  }

  const record = await c.env.DB.prepare(
    "SELECT record_id, key_id, status, withdrawn_at FROM signing_records WHERE record_id = ?1 AND user_id = ?2",
  )
    .bind(recordId, userId)
    .first<{ record_id: string; key_id: string; status: string; withdrawn_at: number | null }>();

  if (!record) return apiError(c, 404, "RECORD_NOT_FOUND", "Signing record not found.");
  if (record.status === "WITHDRAWN") {
    return c.json({ record_id: recordId, status: "WITHDRAWN", withdrawn_at: record.withdrawn_at });
  }

  const nowMs = Date.now();
  const country = (c.req.raw.cf as { country?: string } | undefined)?.country ?? null;

  await c.env.DB.batch([
    c.env.DB.prepare(
      `UPDATE signing_records SET status = 'WITHDRAWN', withdrawn_at = ?1, withdrawn_reason = ?2
       WHERE record_id = ?3 AND user_id = ?4 AND status = 'VALID'`,
    ).bind(nowMs, parsed.data.reason, recordId, userId),
    c.env.DB.prepare(
      `INSERT INTO audit_log (user_id, actor_key_id, event_type, target_id, metadata_json, ip_country, created_at)
       VALUES (?1, ?2, 'RECORD_WITHDRAWN', ?3, ?4, ?5, ?6)`,
    ).bind(userId, record.key_id, recordId, JSON.stringify({ reason: parsed.data.reason }), country, nowMs),
  ]);

  return c.json({
    record_id: recordId,
    status: "WITHDRAWN",
    withdrawn_at: nowMs,
    withdrawn_reason: parsed.data.reason,
  });
});
