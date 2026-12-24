import assert from "node:assert/strict";
import test from "node:test";
import { buildSigningRecordMessage } from "@signown/shared";
import { base64UrlEncode } from "../src/lib/ids.ts";
import { signSessionJwt, verifySessionJwt } from "../src/lib/jwt.ts";
import { derToP1363, verifyEcdsaP256Signature } from "../src/lib/webcrypto.ts";

/** Helper to encode raw 64-byte IEEE P1363 (r || s) into ASN.1 DER like Android Keystore emits. */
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

test("derToP1363 round-trips short, normal, and high-bit padded integers", () => {
  const p1363 = new Uint8Array(64);
  p1363[0] = 0x8f; // triggers leading 0x00 in DER (33 bytes)
  p1363[31] = 0x11;
  // s has leading zero byte (31 bytes in DER)
  p1363[32] = 0x00;
  p1363[33] = 0x22;
  p1363[63] = 0x33;

  const der = p1363ToDer(p1363);
  const converted = derToP1363(der);
  assert.ok(converted);
  assert.deepEqual(converted, p1363);
});

test("verifyEcdsaP256Signature accepts both P1363 and Android DER signatures and rejects tampered hashes", async () => {
  const keyPair = await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" },
    true,
    ["sign", "verify"],
  );
  const spki = new Uint8Array(await crypto.subtle.exportKey("spki", keyPair.publicKey));
  const spkiB64 = base64UrlEncode(spki);

  const msg = buildSigningRecordMessage({
    recordId: "K7P2M9X4Q8R5T3W6",
    nonce: "nonce_abc123",
    finalSha256Hex: "a".repeat(64),
    keyId: "key-1",
    expiresAtMs: 1800000000000,
  });

  const p1363Sig = new Uint8Array(
    await crypto.subtle.sign(
      { name: "ECDSA", hash: "SHA-256" },
      keyPair.privateKey,
      new TextEncoder().encode(msg),
    ),
  );
  const derSig = p1363ToDer(p1363Sig);

  assert.equal(await verifyEcdsaP256Signature(spkiB64, base64UrlEncode(p1363Sig), msg), true);
  assert.equal(await verifyEcdsaP256Signature(spkiB64, base64UrlEncode(derSig), msg), true);

  // Hash-swap attack must fail!
  const tamperedMsg = buildSigningRecordMessage({
    recordId: "K7P2M9X4Q8R5T3W6",
    nonce: "nonce_abc123",
    finalSha256Hex: "b".repeat(64),
    keyId: "key-1",
    expiresAtMs: 1800000000000,
  });
  assert.equal(await verifyEcdsaP256Signature(spkiB64, base64UrlEncode(derSig), tamperedMsg), false);
});

test("HS256 session JWT round-trips and rejects tampering or expiration", async () => {
  const secret = "test-secret-with-plenty-of-entropy-123456";
  const { token } = await signSessionJwt(secret, {
    sub: "user_1",
    sv: 2,
    auth_time: Math.floor(Date.now() / 1000),
  }, 60);

  const payload = await verifySessionJwt(secret, token);
  if (!payload) assert.fail("Expected valid JWT payload");
  assert.equal(payload.sub, "user_1");
  assert.equal(payload.sv, 2);

  assert.equal(await verifySessionJwt("wrong-secret", token), null);
  assert.equal(await verifySessionJwt(secret, `${token}x`), null);

  const expired = await signSessionJwt(secret, {
    sub: "user_1",
    sv: 2,
    auth_time: Math.floor(Date.now() / 1000),
  }, -10);
  assert.equal(await verifySessionJwt(secret, expired.token), null);
});
