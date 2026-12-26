import assert from "node:assert/strict";
import test from "node:test";
import worker from "../src/index.ts";
import { clerkAuthTime, clerkIssuerFromPublishableKey } from "../src/lib/clerk.ts";
import { base64UrlEncode } from "../src/lib/ids.ts";
import { verifySessionJwt } from "../src/lib/jwt.ts";
import type { Env } from "../src/types.ts";
import { createTestD1 } from "./d1-shim.ts";

const HOST = "happy-otter-1.clerk.accounts.dev";
const ISSUER = `https://${HOST}`;
const KID = "ins_test_kid";
const encode = (value: unknown) => base64UrlEncode(new TextEncoder().encode(JSON.stringify(value)));

async function makeRsaKeyPair() {
  return crypto.subtle.generateKey(
    {
      name: "RSASSA-PKCS1-v1_5",
      modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]),
      hash: "SHA-256",
    },
    true,
    ["sign", "verify"],
  );
}

async function signToken(privateKey: CryptoKey, overrides: Record<string, unknown> = {}, header = {}) {
  const now = Math.floor(Date.now() / 1000);
  const input = `${encode({ alg: "RS256", kid: KID, typ: "JWT", ...header })}.${encode({
    iss: ISSUER,
    sub: "user_teacher1",
    sid: "sess_1",
    iat: now,
    nbf: now - 10,
    exp: now + 60,
    fva: [0, -1],
    ...overrides,
  })}`;
  const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", privateKey, new TextEncoder().encode(input));
  return `${input}.${base64UrlEncode(new Uint8Array(sig))}`;
}

test("publishable key decodes to the issuer and rejects malformed values", () => {
  assert.equal(clerkIssuerFromPublishableKey(`pk_test_${btoa(`${HOST}$`)}`), ISSUER);
  assert.equal(clerkIssuerFromPublishableKey(`pk_live_${btoa("clerk.school.edu$")}`), "https://clerk.school.edu");
  assert.equal(clerkIssuerFromPublishableKey(`sk_test_${btoa(`${HOST}$`)}`), null);
  assert.equal(clerkIssuerFromPublishableKey(`pk_test_${btoa("evil.com/path$")}`), null);
  assert.equal(clerkIssuerFromPublishableKey("REPLACE_WITH_YOUR_CLERK_PUBLISHABLE_KEY"), null);
});

test("auth time comes from the last factor verification, not from token refreshes", () => {
  const base = { sub: "user_1", iss: ISSUER, iat: 100_000, exp: 100_060 };
  assert.equal(clerkAuthTime({ ...base, fva: [0, -1] }), 100_000);
  assert.equal(clerkAuthTime({ ...base, fva: [20, -1] }), 100_000 - 1200);
  assert.equal(clerkAuthTime({ ...base, fva: [-1, -1] }), 0);
  assert.equal(clerkAuthTime(base), 0);
});

test("Clerk session exchange creates one account, keeps freshness, and rejects bad tokens", async (t) => {
  const keys = await makeRsaKeyPair();
  const attacker = await makeRsaKeyPair();
  const jwk = { ...(await crypto.subtle.exportKey("jwk", keys.publicKey)), kid: KID };
  let clerkUser: Record<string, unknown> = {
    first_name: "Muhammad",
    last_name: "Imran",
    primary_email_address_id: "idn_2",
    email_addresses: [
      { id: "idn_1", email_address: "old@example.com", verification: { status: "verified" } },
      { id: "idn_2", email_address: "Teacher@Example.com", verification: { status: "verified" } },
    ],
  };

  const realFetch = globalThis.fetch;
  t.after(() => {
    globalThis.fetch = realFetch;
  });
  globalThis.fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    if (url === `${ISSUER}/.well-known/jwks.json`) return Response.json({ keys: [jwk] });
    if (url === "https://api.clerk.com/v1/users/user_teacher1") {
      assert.equal(new Headers(init?.headers).get("authorization"), "Bearer sk_test_secret");
      return Response.json(clerkUser);
    }
    throw new Error(`Unexpected fetch: ${url}`);
  }) as typeof fetch;

  const env: Env = {
    DB: createTestD1(),
    JWT_SECRET: "integration-test-secret-0123456789abcdef",
    CLERK_PUBLISHABLE_KEY: `pk_test_${btoa(`${HOST}$`)}`,
    CLERK_SECRET_KEY: "sk_test_secret",
    VERIFY_BASE_URL: "https://verify.signown.app",
    ALLOWED_ORIGINS: "https://verify.signown.app",
  };
  const post = (path: string, body: unknown, bearer?: string) =>
    worker.fetch(
      new Request(`https://verify.signown.app${path}`, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          ...(bearer ? { Authorization: `Bearer ${bearer}` } : {}),
        },
        body: JSON.stringify(body),
      }),
      env,
      {} as ExecutionContext,
    );
  const exchange = (token: string) => post("/v1/auth/clerk", { session_token: token });

  const first = await exchange(await signToken(keys.privateKey));
  assert.equal(first.status, 200);
  const firstBody = (await first.json()) as {
    access_token: string;
    user: { id: string; email: string; display_name: string };
  };
  assert.equal(firstBody.user.email, "teacher@example.com");
  assert.equal(firstBody.user.display_name, "Muhammad Imran");

  // Signing in again reuses the account; an old verification is stale for sensitive actions.
  const second = await exchange(
    await signToken(keys.privateKey, { fva: [30, -1], azp: "https://verify.signown.app" }),
  );
  assert.equal(second.status, 200);
  const secondBody = (await second.json()) as typeof firstBody;
  assert.equal(secondBody.user.id, firstBody.user.id);
  const session = await verifySessionJwt(env.JWT_SECRET, secondBody.access_token);
  assert.ok(session && session.iat - session.auth_time >= 30 * 60 - 5);
  const staleRevoke = await post("/v1/keys/some-key/revoke", {}, secondBody.access_token);
  assert.equal(staleRevoke.status, 403);
  const freshRevoke = await post("/v1/keys/some-key/revoke", {}, firstBody.access_token);
  assert.equal(freshRevoke.status, 404);

  const now = Math.floor(Date.now() / 1000);
  const rejected: Record<string, string> = {
    "wrong key": await signToken(attacker.privateKey),
    "wrong issuer": await signToken(keys.privateKey, { iss: "https://other.clerk.accounts.dev" }),
    expired: await signToken(keys.privateKey, { iat: now - 200, exp: now - 100 }),
    "not yet valid": await signToken(keys.privateKey, { nbf: now + 100 }),
    "other site": await signToken(keys.privateKey, { azp: "https://evil.example" }),
    "pending session": await signToken(keys.privateKey, { sts: "pending" }),
    "unknown key id": await signToken(keys.privateKey, {}, { kid: "made-up" }),
    "alg none": await signToken(keys.privateKey, {}, { alg: "none" }),
    garbage: "not.a.real-jwt-at-all-really",
  };
  for (const [name, token] of Object.entries(rejected)) {
    assert.equal((await exchange(token)).status, 401, name);
  }

  clerkUser = { ...clerkUser, banned: true };
  assert.equal((await exchange(await signToken(keys.privateKey))).status, 403);
  clerkUser = {
    ...clerkUser,
    banned: false,
    email_addresses: [{ id: "idn_2", email_address: "x@y.z", verification: { status: "unverified" } }],
  };
  assert.equal((await exchange(await signToken(keys.privateKey))).status, 403);
});
