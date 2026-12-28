import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { buildKeyRegistrationMessage, buildSigningRecordMessage, type VerifyResponse } from "@signown/shared";
import worker from "../src/index.ts";
import { base64UrlEncode } from "../src/lib/ids.ts";
import { signSessionJwt } from "../src/lib/jwt.ts";
import { sha256Hex } from "../src/lib/webcrypto.ts";
import type { Env } from "../src/types.ts";

const __dirname = dirname(fileURLToPath(import.meta.url));
const MIGRATION_SQL = readFileSync(join(__dirname, "../migrations/0001_init.sql"), "utf8");

/** Minimal in-memory D1 adapter backed by real SQLite + our actual 0001_init.sql migration. */
function createTestD1(): D1Database {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec(MIGRATION_SQL);

  const normalizeArgs = (args: unknown[]) =>
    args.map((v) => (v === undefined ? null : (v as string | number | null | Uint8Array)));

  // D1 supports ?1, ?2 positional params; SQLite supports them natively.
  const makePrepared = (sql: string, bound: unknown[] = []) => {
    const stmtObj = {
      bind(...params: unknown[]) {
        return makePrepared(sql, normalizeArgs(params));
      },
      async first<T = unknown>() {
        const row = sqlite.prepare(sql).get(...bound) as T | undefined;
        return row ?? null;
      },
      async all<T = unknown>() {
        const results = sqlite.prepare(sql).all(...bound) as T[];
        return { results, success: true, meta: {} };
      },
      async run() {
        const info = sqlite.prepare(sql).run(...bound);
        return { success: true, meta: { changes: info.changes } };
      },
      _execSync() {
        sqlite.prepare(sql).run(...bound);
      },
    };
    return stmtObj;
  };

  return {
    prepare(sql: string) {
      return makePrepared(sql) as unknown as D1PreparedStatement;
    },
    async batch(statements: D1PreparedStatement[]) {
      sqlite.exec("BEGIN");
      try {
        const out = [];
        for (const s of statements) {
          (s as unknown as { _execSync: () => void })._execSync();
          out.push({ success: true, results: [], meta: {} });
        }
        sqlite.exec("COMMIT");
        return out as unknown as D1Result[];
      } catch (err) {
        sqlite.exec("ROLLBACK");
        throw err;
      }
    },
  } as unknown as D1Database;
}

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
    GOOGLE_CLIENT_IDS: "test-client-id.apps.googleusercontent.com",
    VERIFY_BASE_URL: "https://verify.signown.app",
    TURNSTILE_ENABLED: "false",
  };

  const req = (path: string, init?: RequestInit) =>
    worker.fetch(new Request(`https://verify.signown.app${path}`, init), env, {} as ExecutionContext);

  // 1. Health check
  const health = await req("/v1/health");
  assert.equal(health.status, 200);

  // Seed user directly (Google RS256 JWKS verification is tested separately via live Google certs)
  const nowMs = Date.now();
  const userId = "user-uuid-0001";
  await db
    .prepare(
      `INSERT INTO users (id, google_sub, email, email_verified, display_name, session_version, created_at, updated_at)
       VALUES (?1, 'gsub_1', 'muhammad.imran@gmail.com', 1, 'Muhammad Imran', 1, ?2, ?2)`,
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

test("Clerk OAuth requires PKCE and verified identity, independent of Google login", async () => {
 const env:Env={DB:createTestD1(),JWT_SECRET:"test-secret-1234567890123456789012",GOOGLE_CLIENT_IDS:"",VERIFY_BASE_URL:"https://verify.signown.app"}
 const request=(suffix:string,data:object)=>worker.fetch(new Request("https://verify.signown.app/v1/auth/clerk"+suffix,{method:"POST",body:JSON.stringify(data)}),env,{} as ExecutionContext)
 const verifier="x".repeat(43)
 const challenge=base64UrlEncode(new Uint8Array(await crypto.subtle.digest("SHA-256",new TextEncoder().encode(verifier))))
 assert.equal((await request("/start",{challenge})).status,503)
 env.CLERK_ISSUER="https://login.example.org"
 env.CLERK_CLIENT_ID="test"
 const start=await request("/start",{challenge})
 const url=new URL((await start.json() as {url:string}).url)
 assert.equal(url.searchParams.get("code_challenge"),challenge)
 assert.equal(url.searchParams.get("code_challenge_method"),"S256")
 assert.equal((await request("",{code:"wrong",verifier})).status,401)
 const saved=globalThis.fetch
 let verified=false
 try{
 globalThis.fetch=async input=>Response.json(String(input).endsWith("/oauth/token")?{access_token:"test"}:{sub:"user_123",email:"test@example.org",email_verified:verified})
 const code=challenge+".one-time-code"
 assert.equal((await request("",{code,verifier})).status,401)
 verified=true
 const session=await request("",{code,verifier})
 assert.equal(session.status,200)
 const account=await session.json() as {access_token:string,user:{email:string}}
 assert.equal(account.user.email,"test@example.org")
 assert.ok(account.access_token)
 }finally{globalThis.fetch=saved}
})
