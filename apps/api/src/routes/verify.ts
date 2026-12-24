import { formatPublicSigner, type HardwareBacked, type KeyStatus, type RecordStatus, type VerifyResponse } from "@signown/shared";
import { Hono } from "hono";
import { apiError } from "../lib/errors.ts";
import { verifyTurnstileToken } from "../lib/turnstile.ts";
import type { AppVariables, Env } from "../types.ts";

export const verifyRoutes = new Hono<{ Bindings: Env; Variables: AppVariables }>();

/**
 * Public zero-upload verification metadata lookup.
 * NOTE: Deliberately performs NO D1 writes (no audit_log row) so scrapers cannot exhaust D1 daily write quotas.
 */
verifyRoutes.get("/verify/:recordId", async (c) => {
  const recordId = c.req.param("recordId").trim().toUpperCase();
  if (!/^[A-Z0-9]{12,32}$/.test(recordId)) {
    return apiError(c, 400, "INVALID_RECORD_ID", "Record ID format is invalid.");
  }

  const turnstileToken = c.req.header("x-turnstile-token") ?? c.req.query("turnstile_token");
  const remoteIp = c.req.header("cf-connecting-ip") ?? null;
  const turnstileOk = await verifyTurnstileToken(c.env, turnstileToken, remoteIp);
  if (!turnstileOk) {
    return apiError(c, 403, "TURNSTILE_FAILED", "Please complete the verification check.");
  }

  const row = await c.env.DB.prepare(
    `SELECT r.record_id, r.final_sha256, r.status, r.signed_at, r.withdrawn_at, r.withdrawn_reason,
            r.file_size_bytes, r.page_count, r.pdf_sig_embedded,
            u.display_name, u.email, u.public_label, u.show_masked_email,
            k.key_fingerprint, k.device_label, k.hardware_backed, k.status AS key_status, k.revoked_at
     FROM signing_records r
     JOIN users u ON u.id = r.user_id
     JOIN device_keys k ON k.id = r.key_id
     WHERE r.record_id = ?1`,
  )
    .bind(recordId)
    .first<{
      record_id: string;
      final_sha256: string;
      status: RecordStatus;
      signed_at: number;
      withdrawn_at: number | null;
      withdrawn_reason: string | null;
      file_size_bytes: number | null;
      page_count: number | null;
      pdf_sig_embedded: number;
      display_name: string;
      email: string;
      public_label: string | null;
      show_masked_email: number;
      key_fingerprint: string;
      device_label: string;
      hardware_backed: HardwareBacked;
      key_status: KeyStatus;
      revoked_at: number | null;
    }>();

  if (!row) {
    return apiError(c, 404, "RECORD_NOT_FOUND", "No signing record found for this ID.");
  }

  const response: VerifyResponse = {
    record_id: row.record_id,
    final_sha256: row.final_sha256,
    status: row.status,
    signed_at: row.signed_at,
    withdrawn_at: row.withdrawn_at,
    withdrawn_reason: row.withdrawn_reason,
    file_size_bytes: row.file_size_bytes,
    page_count: row.page_count,
    pdf_sig_embedded: row.pdf_sig_embedded === 1,
    signer: formatPublicSigner({
      displayName: row.display_name,
      email: row.email,
      publicLabel: row.public_label,
      showMaskedEmail: row.show_masked_email === 1,
    }),
    key: {
      fingerprint: row.key_fingerprint.slice(0, 16),
      device_label: row.device_label,
      hardware_backed: row.hardware_backed,
      status: row.key_status,
      revoked_at: row.revoked_at,
      revoked_before_signing: row.revoked_at !== null && row.revoked_at <= row.signed_at,
    },
    trust_notice:
      "A match confirms this file is byte-identical to the record registered by this SignOwn account's device key. It is not an accredited CA or government identity certificate.",
  };

  c.header("Cache-Control", "public, max-age=30, stale-while-revalidate=30");
  return c.json(response);
});
