import assert from "node:assert/strict";
import test from "node:test";
import { buildKeyRegistrationMessage, buildSigningRecordMessage, type VerifyResponse } from "@signown/shared";
import worker from "../src/index.ts";
import { base64UrlEncode } from "../src/lib/ids.ts";
import { signSessionJwt } from "../src/lib/jwt.ts";
import { sha256Hex } from "../src/lib/webcrypto.ts";
import type { Env } from "../src/types.ts";
import { createTestD1 } from "./d1-shim.ts";

function p1363ToDer(p1363: Uint8Array): Uint8Array {
  const encodeInt = (part: Uint8Array): Uint8Array => {
    let i = 0;
    while (i < part.length - 1 && part[i] === 0x00) i++;
    let trimmed = part.slice(i);
    if (trimmed[0] & 0x80) {
      const padded = new Uint8Array(trimmed.length + 1);
      padded[0] = 0x00;
      padded.set(trimmed, 1);
      trimmed = padded;
    }
    const out = new Uint8Array(2 + trimmed.length);
    out[0] = 0x02;
    out[1] = trimmed.length;
    out.set(trimmed, 2);
    return out;
  };
  const r = encodeInt(p1363.slice(0, 32));
  const s = encodeInt(p1363.slice(32, 64));
  const out = new Uint8Array(2 + r.length + s.length);
  out[0] = 0x30;
  out[1] = r.length + s.length;
  out.set(r, 2);
  out.set(s, 2 + r.length);
  return out;
}

async function signMessageDer(privateKey: CryptoKey, message: string): Promise<string> {
  const p1363 = new Uint8Array(
    await crypto.subtle.sign(
      { name: "ECDSA", hash: "SHA-256" },
      privateKey,
      new TextEncoder().encode(message),
    ),
  );
  return base64UrlEncode(p1363ToDer(p1363));
}

test("end-to-end signing, idempotency, privacy masking, revocation, withdrawal & logout-all", async () => {
  const db = createTestD1();
  const env: Env = {
    DB: db,
    JWT_SECRET: "integration-test-secret-0123456789abcdef",
    CLERK_PUBLISHABLE_KEY: "pk_test_unused",
    CLERK_SECRET_KEY: "sk_test_unused",
    VERIFY_BASE_URL: "https://verify.signown.app",
    TURNSTILE_ENABLED: "false",
  };

  const req = (path: string, init?: RequestInit) =>
    worker.fetch(new Request(`https://verify.signown.app${path}`, init), env, {} as ExecutionContext);

  // 1. Health check
  const health = await req("/v1/health");
  assert.equal(health.status, 200);

  // Seed user directly (the Clerk session exchange is covered in clerk.test.ts)
  const nowMs = Date.now();
  const userId = "user-uuid-0001";
  await db
    .prepare(
      `INSERT INTO users (id, clerk_user_id, email, email_verified, display_name, session_version, created_at, updated_at)
       VALUES (?1, 'user_1', 'muhammad.imran@gmail.com', 1, 'Muhammad Imran', 1, ?2, ?2)`,
    )
    .bind(userId, nowMs)
    .run();

  const { token } = await signSessionJwt(env.JWT_SECRET, {
    sub: userId,
    sv: 1,
    auth_time: Math.floor(nowMs / 1000),
  });
  const authHeaders = {
    Authorization: `Bearer ${token}`,
    "Content-Type": "application/json",
  };

  // 2. Register hardware-style EC P-256 key with DER Proof-of-Possession signature
  const kp = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, [
    "sign",
    "verify",
  ]);
  const spki = new Uint8Array(await crypto.subtle.exportKey("spki", kp.publicKey));
  const spkiB64 = base64UrlEncode(spki);
  const keyFp = await sha256Hex(spki);

  const regChalRes = await req("/v1/keys/challenge", { method: "POST", headers: authHeaders });
  assert.equal(regChalRes.status, 200);
  const regChal = (await regChalRes.json()) as { challenge_id: string; nonce: string };

  const popMsg = buildKeyRegistrationMessage({
    challengeId: regChal.challenge_id,
    nonce: regChal.nonce,
    userId,
    keyFingerprintHex: keyFp,
  });
  const popSig = await signMessageDer(kp.privateKey, popMsg);

  const regRes = await req("/v1/keys", {
    method: "POST",
    headers: authHeaders,
    body: JSON.stringify({
      challenge_id: regChal.challenge_id,
      public_key_spki: spkiB64,
      pop_signature: popSig,
      device_label: "Pixel 8 Pro",
      hardware_backed: "STRONGBOX",
    }),
  });
  assert.equal(regRes.status, 201);
  const regBody = (await regRes.json()) as { key_id: string; key_fingerprint: string };
  assert.equal(regBody.key_fingerprint, keyFp);

  // 3. Request signing challenge & commit signed PDF hash
  const chalRes = await req("/v1/challenges", {
    method: "POST",
    headers: authHeaders,
    body: JSON.stringify({ key_id: regBody.key_id }),
  });
  assert.equal(chalRes.status, 201);
  const chal = (await chalRes.json()) as {
    record_id: string;
    nonce: string;
    expires_at: number;
    verify_url: string;
  };
  assert.equal(chal.verify_url, `https://verify.signown.app/r/${chal.record_id}`);

  const pdfHash = await sha256Hex("fake-pdf-final-bytes-v1");
  const canonical = buildSigningRecordMessage({
    recordId: chal.record_id,
    nonce: chal.nonce,
    finalSha256Hex: pdfHash,
    keyId: regBody.key_id,
    expiresAtMs: chal.expires_at,
  });
  const sig = await signMessageDer(kp.privateKey, canonical);

  // Tampered hash must be rejected
  const tamperedRes = await req("/v1/records", {
    method: "POST",
    headers: authHeaders,
    body: JSON.stringify({
      record_id: chal.record_id,
      key_id: regBody.key_id,
      final_sha256: await sha256Hex("tampered-pdf-bytes"),
      signature: sig,
      idempotency_key: "idem-key-tampered",
    }),
  });
  assert.equal(tamperedRes.status, 400);

  // Valid commit succeeds
  const commitPayload = {
    record_id: chal.record_id,
    key_id: regBody.key_id,
    final_sha256: pdfHash,
    signature: sig,
    idempotency_key: "idem-key-valid-001",
    file_size_bytes: 12345,
    page_count: 2,
    pdf_sig_embedded: false,
  };
  const commitRes = await req("/v1/records", {
    method: "POST",
    headers: authHeaders,
    body: JSON.stringify(commitPayload),
  });
  assert.equal(commitRes.status, 201);

  // Idempotent retry returns 200 with identical record_id
  const retryRes = await req("/v1/records", {
    method: "POST",
    headers: authHeaders,
    body: JSON.stringify(commitPayload),
  });
  assert.equal(retryRes.status, 200);
  const retryBody = (await retryRes.json()) as { record_id: string };
  assert.equal(retryBody.record_id, chal.record_id);

  // Replay with a new idempotency key must fail (challenge already used)
  const replayRes = await req("/v1/records", {
    method: "POST",
    headers: authHeaders,
    body: JSON.stringify({ ...commitPayload, idempotency_key: "idem-key-replay-002" }),
  });
  assert.equal(replayRes.status, 409);

  // 4. Public verification returns abbreviated name + masked email (NO raw email!)
  const verifyRes = await req(`/v1/verify/${chal.record_id}`);
  assert.equal(verifyRes.status, 200);
  const verifyJson = (await verifyRes.json()) as VerifyResponse;
  assert.equal(verifyJson.final_sha256, pdfHash);
  assert.equal(verifyJson.signer.display_name, "Muhammad I.");
  assert.equal(verifyJson.signer.masked_email, "m***@gmail.com");
  assert.equal(JSON.stringify(verifyJson).includes("muhammad.imran@gmail.com"), false);
  assert.equal(verifyJson.key.status, "ACTIVE");

  // 5. Revoke key -> blocks NEW signing, preserves OLD record with revoked_before_signing=false
  const revokeRes = await req(`/v1/keys/${regBody.key_id}/revoke`, {
    method: "POST",
    headers: authHeaders,
    body: JSON.stringify({ reason: "LOST_DEVICE" }),
  });
  assert.equal(revokeRes.status, 200);

  const blockedChalRes = await req("/v1/challenges", {
    method: "POST",
    headers: authHeaders,
    body: JSON.stringify({ key_id: regBody.key_id }),
  });
  assert.equal(blockedChalRes.status, 403);

  const postRevokeVerify = (await (await req(`/v1/verify/${chal.record_id}`)).json()) as VerifyResponse;
  assert.equal(postRevokeVerify.key.status, "REVOKED");
  assert.equal(postRevokeVerify.key.revoked_before_signing, false);

  // 6. Withdraw record
  const withdrawRes = await req(`/v1/records/${chal.record_id}/withdraw`, {
    method: "POST",
    headers: authHeaders,
    body: JSON.stringify({ reason: "Signed wrong contract" }),
  });
  assert.equal(withdrawRes.status, 200);

  const withdrawnVerify = (await (await req(`/v1/verify/${chal.record_id}`)).json()) as VerifyResponse;
  assert.equal(withdrawnVerify.status, "WITHDRAWN");
  assert.equal(withdrawnVerify.withdrawn_reason, "Signed wrong contract");

  // 7. Global logout invalidates existing JWT immediately
  const logoutRes = await req("/v1/auth/logout-all", { method: "POST", headers: authHeaders });
  assert.equal(logoutRes.status, 200);
  const afterLogout = await req("/v1/me", { headers: authHeaders });
  assert.equal(afterLogout.status, 401);
});
