/**
 * Canonical domain-separated signing messages shared between Android and Cloudflare Worker.
 * Both platforms MUST serialize byte-identically using UTF-8 with no trailing newline.
 */

export const SIGNOWN_REG_PREFIX = "SignOwn:reg:v1";
export const SIGNOWN_RECORD_PREFIX = "SignOwn:v1";

export interface KeyRegistrationPayload {
  challengeId: string;
  nonce: string;
  userId: string;
  keyFingerprintHex: string;
}

export interface SigningRecordPayload {
  recordId: string;
  nonce: string;
  finalSha256Hex: string;
  keyId: string;
  expiresAtMs: number;
}

/**
 * Canonical proof-of-possession payload signed by a newly generated device key.
 */
export function buildKeyRegistrationMessage(input: KeyRegistrationPayload): string {
  return [
    SIGNOWN_REG_PREFIX,
    input.challengeId,
    input.nonce,
    input.userId,
    input.keyFingerprintHex.toLowerCase(),
  ].join("|");
}

/**
 * Canonical payload signed by an active device key after biometric confirmation.
 * Binds record ID, single-use nonce, final PDF SHA-256 hash, key ID, and expiry.
 */
export function buildSigningRecordMessage(input: SigningRecordPayload): string {
  return [
    SIGNOWN_RECORD_PREFIX,
    input.recordId,
    input.nonce,
    input.finalSha256Hex.toLowerCase(),
    input.keyId,
    String(input.expiresAtMs),
  ].join("|");
}
