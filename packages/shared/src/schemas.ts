import { z } from "zod";

export const HardwareBackedSchema = z.enum(["STRONGBOX", "TEE", "SOFTWARE", "UNKNOWN"]);
export type HardwareBacked = z.infer<typeof HardwareBackedSchema>;

export const KeyStatusSchema = z.enum(["ACTIVE", "REVOKED"]);
export type KeyStatus = z.infer<typeof KeyStatusSchema>;

export const RevokeReasonSchema = z.enum([
  "LOST_DEVICE",
  "STOLEN_DEVICE",
  "ROTATED",
  "SUSPECTED_COMPROMISE",
  "OTHER",
]);
export type RevokeReason = z.infer<typeof RevokeReasonSchema>;

export const RecordStatusSchema = z.enum(["VALID", "WITHDRAWN"]);
export type RecordStatus = z.infer<typeof RecordStatusSchema>;

export const Sha256HexSchema = z
  .string()
  .regex(/^[a-fA-F0-9]{64}$/, "Must be a 64-character hex SHA-256 digest")
  .transform((v) => v.toLowerCase());

export const Base64UrlSchema = z
  .string()
  .min(1)
  .regex(/^[A-Za-z0-9_-]+$/, "Must be unpadded base64url");

export const ClerkAuthRequestSchema = z.object({
  session_token: z.string().min(20).max(8192),
});

export const UpdateMeRequestSchema = z.object({
  public_label: z.string().trim().min(2).max(60).nullable().optional(),
  show_masked_email: z.boolean().optional(),
});

export const RegisterKeyRequestSchema = z.object({
  challenge_id: z.string().min(8).max(64),
  public_key_spki: Base64UrlSchema.max(512),
  pop_signature: Base64UrlSchema.max(256),
  device_label: z.string().trim().min(1).max(64),
  hardware_backed: HardwareBackedSchema.default("UNKNOWN"),
});

export const RevokeKeyRequestSchema = z.object({
  reason: RevokeReasonSchema.default("OTHER"),
});

export const CreateChallengeRequestSchema = z.object({
  key_id: z.string().min(8).max(64),
});

export const CommitRecordRequestSchema = z.object({
  record_id: z.string().regex(/^[A-Za-z0-9]{12,32}$/, "Invalid record_id"),
  key_id: z.string().min(8).max(64),
  final_sha256: Sha256HexSchema,
  signature: Base64UrlSchema.max(256),
  idempotency_key: z.string().min(8).max(64),
  file_size_bytes: z.number().int().positive().max(2_000_000_000).nullable().optional(),
  page_count: z.number().int().positive().max(50_000).nullable().optional(),
  pdf_sig_embedded: z.boolean().optional().default(false),
  doc_label: z.string().trim().min(1).max(80).nullable().optional(),
});

export const WithdrawRecordRequestSchema = z.object({
  reason: z.string().trim().min(2).max(200),
});

export interface VerifyResponse {
  record_id: string;
  final_sha256: string;
  status: RecordStatus;
  signed_at: number;
  withdrawn_at: number | null;
  withdrawn_reason: string | null;
  file_size_bytes: number | null;
  page_count: number | null;
  pdf_sig_embedded: boolean;
  signer: {
    display_name: string;
    masked_email: string | null;
    public_label: string | null;
  };
  key: {
    fingerprint: string;
    device_label: string;
    hardware_backed: HardwareBacked;
    status: KeyStatus;
    revoked_at: number | null;
    revoked_before_signing: boolean;
  };
  trust_notice: string;
}

export type VerificationVerdict =
  | "MATCH_VALID"
  | "MATCH_KEY_REVOKED_AFTER_SIGN"
  | "MATCH_RECORD_WITHDRAWN"
  | "MISMATCH_TAMPERED"
  | "NOT_FOUND";

/**
 * Evaluates a local file SHA-256 hash against the server's verification record.
 */
export function evaluateVerificationVerdict(
  record: VerifyResponse | null,
  localSha256Hex: string,
): VerificationVerdict {
  if (!record) return "NOT_FOUND";
  if (localSha256Hex.toLowerCase() !== record.final_sha256.toLowerCase()) {
    return "MISMATCH_TAMPERED";
  }
  if (record.status === "WITHDRAWN") {
    return "MATCH_RECORD_WITHDRAWN";
  }
  if (record.key.status === "REVOKED") {
    return "MATCH_KEY_REVOKED_AFTER_SIGN";
  }
  return "MATCH_VALID";
}
