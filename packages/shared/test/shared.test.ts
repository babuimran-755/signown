import assert from "node:assert/strict";
import test from "node:test";
import {
  abbreviateName,
  buildKeyRegistrationMessage,
  buildSigningRecordMessage,
  evaluateVerificationVerdict,
  formatPublicSigner,
  maskEmail,
  type VerifyResponse,
} from "../src/index.ts";

test("maskEmail masks local part while preserving domain", () => {
  assert.equal(maskEmail("Muhammad.Imran@gmail.com"), "m***@gmail.com");
  assert.equal(maskEmail("a@example.org"), "*@example.org");
  assert.equal(maskEmail("ab@example.org"), "a***@example.org");
  assert.equal(maskEmail("invalid"), "***");
});

test("abbreviateName keeps recognizable first name and initial", () => {
  assert.equal(abbreviateName("Muhammad Imran"), "Muhammad I.");
  assert.equal(abbreviateName("Muhammad Ali Khan"), "Muhammad K.");
  assert.equal(abbreviateName("Imran"), "Imr***");
  assert.equal(abbreviateName("  "), "SignOwn User");
});

test("formatPublicSigner defaults to abbreviated name + masked email", () => {
  assert.deepEqual(
    formatPublicSigner({
      displayName: "Muhammad Imran",
      email: "muhammad.imran@gmail.com",
    }),
    {
      display_name: "Muhammad I.",
      masked_email: "m***@gmail.com",
      public_label: null,
    },
  );
});

test("canonical payload builders lowercase hashes deterministically", () => {
  assert.equal(
    buildKeyRegistrationMessage({
      challengeId: "reg_123",
      nonce: "abc",
      userId: "u_1",
      keyFingerprintHex: "DEADBEEF",
    }),
    "SignOwn:reg:v1|reg_123|abc|u_1|deadbeef",
  );
  assert.equal(
    buildSigningRecordMessage({
      recordId: "K7P2M9X4Q8R5T3W6",
      nonce: "xyz",
      finalSha256Hex: "ABCDEF",
      keyId: "k_1",
      expiresAtMs: 1700000000000,
    }),
    "SignOwn:v1|K7P2M9X4Q8R5T3W6|xyz|abcdef|k_1|1700000000000",
  );
});

test("evaluateVerificationVerdict handles all 5 states", () => {
  const base: VerifyResponse = {
    record_id: "K7P2M9X4Q8R5T3W6",
    final_sha256: "a".repeat(64),
    status: "VALID",
    signed_at: 1000,
    withdrawn_at: null,
    withdrawn_reason: null,
    file_size_bytes: 100,
    page_count: 1,
    pdf_sig_embedded: false,
    signer: { display_name: "Muhammad I.", masked_email: "m***@gmail.com", public_label: null },
    key: {
      fingerprint: "1234",
      device_label: "Pixel 8",
      hardware_backed: "STRONGBOX",
      status: "ACTIVE",
      revoked_at: null,
      revoked_before_signing: false,
    },
    trust_notice: "notice",
  };

  assert.equal(evaluateVerificationVerdict(null, "a".repeat(64)), "NOT_FOUND");
  assert.equal(evaluateVerificationVerdict(base, "a".repeat(64)), "MATCH_VALID");
  assert.equal(evaluateVerificationVerdict(base, "b".repeat(64)), "MISMATCH_TAMPERED");
  assert.equal(
    evaluateVerificationVerdict(
      { ...base, key: { ...base.key, status: "REVOKED", revoked_at: 2000 } },
      "a".repeat(64),
    ),
    "MATCH_KEY_REVOKED_AFTER_SIGN",
  );
  assert.equal(
    evaluateVerificationVerdict(
      { ...base, status: "WITHDRAWN", withdrawn_at: 3000, withdrawn_reason: "Wrong file" },
      "a".repeat(64),
    ),
    "MATCH_RECORD_WITHDRAWN",
  );
});
