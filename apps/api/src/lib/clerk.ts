import { base64UrlDecode } from "./ids.ts";

const CLERK_API_URL = "https://api.clerk.com/v1";
const CLOCK_SKEW_SECONDS = 5;
const JWKS_TTL_MS = 3600_000;
const JWKS_MIN_REFRESH_MS = 30_000;
const textEncoder = new TextEncoder();
const textDecoder = new TextDecoder();

export interface ClerkSessionClaims {
  /** Clerk user ID (`user_...`). */
  sub: string;
  sid?: string;
  iss: string;
  iat: number;
  exp: number;
  nbf?: number;
  /** Origin that requested the token. Absent for native apps. */
  azp?: string;
  /** Session status; `pending` sessions have not finished signing in. */
  sts?: string;
  /** Minutes since [first, second] factor verification; -1 when never verified. */
  fva?: [number, number];
}

export interface ClerkProfile {
  email: string;
  displayName: string;
}

export type ClerkProfileResult =
  | { ok: true; profile: ClerkProfile }
  | { ok: false; reason: "NO_VERIFIED_EMAIL" | "ACCOUNT_BLOCKED" | "UNAVAILABLE" };

interface ClerkJwk extends JsonWebKey {
  kid: string;
}

interface CachedJwks {
  issuer: string;
  keys: Map<string, ClerkJwk>;
  fetchedAtMs: number;
}

let jwksCache: CachedJwks | null = null;

/**
 * A Clerk publishable key is `pk_(test|live)_` + base64("<frontend-api-host>$").
 * That host is also the issuer of the session tokens, so one setting configures both.
 */
export function clerkIssuerFromPublishableKey(publishableKey: string): string | null {
  const match = /^pk_(?:test|live)_([A-Za-z0-9+/=_-]+)$/.exec(publishableKey.trim());
  if (!match) return null;
  try {
    const encoded = match[1].replace(/=+$/, "").replace(/\+/g, "-").replace(/\//g, "_");
    const decoded = textDecoder.decode(base64UrlDecode(encoded));
    if (!/^[a-z0-9.-]+\$$/i.test(decoded)) return null;
    return `https://${decoded.slice(0, -1)}`;
  } catch {
    return null;
  }
}

async function loadJwks(issuer: string, wantedKid: string): Promise<ClerkJwk | null> {
  const now = Date.now();
  const cached = jwksCache?.issuer === issuer ? jwksCache : null;
  if (cached) {
    const age = now - cached.fetchedAtMs;
    const hit = cached.keys.get(wantedKid);
    if (hit && age < JWKS_TTL_MS) return hit;
    // Tokens with made-up key IDs must not trigger a fetch each.
    if (!hit && age < JWKS_MIN_REFRESH_MS) return null;
  }

  const res = await fetch(`${issuer}/.well-known/jwks.json`);
  if (!res.ok) throw new Error(`Failed to fetch Clerk JWKS: HTTP ${res.status}`);
  const body = (await res.json()) as { keys?: ClerkJwk[] };
  const keys = new Map((body.keys ?? []).filter((k) => k.kid).map((k) => [k.kid, k]));
  jwksCache = { issuer, keys, fetchedAtMs: now };
  return keys.get(wantedKid) ?? null;
}

/**
 * Verifies a Clerk session token (RS256) with native WebCrypto and a cached JWKS.
 * Returns null for any invalid token; throws only when Clerk's keys cannot be fetched.
 */
export async function verifyClerkSessionToken(
  token: string,
  issuer: string,
  authorizedParties: string[],
): Promise<ClerkSessionClaims | null> {
  const parts = token.split(".");
  if (parts.length !== 3) return null;
  const [headerB64, payloadB64, sigB64] = parts;

  let header: { alg?: string; kid?: string };
  let claims: ClerkSessionClaims;
  let signature: Uint8Array;
  try {
    header = JSON.parse(textDecoder.decode(base64UrlDecode(headerB64)));
    claims = JSON.parse(textDecoder.decode(base64UrlDecode(payloadB64)));
    signature = base64UrlDecode(sigB64);
  } catch {
    return null;
  }
  if (header?.alg !== "RS256" || !header.kid) return null;

  const jwk = await loadJwks(issuer, header.kid);
  if (!jwk) return null;

  const key = await crypto.subtle.importKey(
    "jwk",
    jwk,
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["verify"],
  );
  const valid = await crypto.subtle.verify(
    "RSASSA-PKCS1-v1_5",
    key,
    new Uint8Array(signature),
    new Uint8Array(textEncoder.encode(`${headerB64}.${payloadB64}`)),
  );
  if (!valid) return null;

  const nowSec = Math.floor(Date.now() / 1000);
  if (claims.iss !== issuer) return null;
  if (typeof claims.sub !== "string" || claims.sub.length === 0) return null;
  if (typeof claims.iat !== "number") return null;
  if (typeof claims.exp !== "number" || claims.exp <= nowSec - CLOCK_SKEW_SECONDS) return null;
  if (typeof claims.nbf === "number" && claims.nbf > nowSec + CLOCK_SKEW_SECONDS) return null;
  if (claims.sts === "pending") return null;
  if (claims.azp && authorizedParties.length > 0 && !authorizedParties.includes(claims.azp)) {
    return null;
  }
  return claims;
}

/**
 * Epoch seconds at which the user last proved who they are. Clerk refreshes session tokens in the
 * background, so `iat` says nothing about this. Without a usable `fva` the session counts as stale.
 */
export function clerkAuthTime(claims: ClerkSessionClaims): number {
  const firstFactorAgeMinutes = claims.fva?.[0];
  if (typeof firstFactorAgeMinutes !== "number" || firstFactorAgeMinutes < 0) return 0;
  return claims.iat - firstFactorAgeMinutes * 60;
}

/** Session tokens carry no email or name by default, so read them from Clerk's Backend API. */
export async function fetchClerkProfile(
  secretKey: string,
  clerkUserId: string,
): Promise<ClerkProfileResult> {
  const res = await fetch(`${CLERK_API_URL}/users/${encodeURIComponent(clerkUserId)}`, {
    headers: { Authorization: `Bearer ${secretKey}` },
  });
  if (!res.ok) {
    console.error(`Clerk user lookup failed: HTTP ${res.status}`);
    return { ok: false, reason: "UNAVAILABLE" };
  }

  const user = (await res.json()) as {
    first_name?: string | null;
    last_name?: string | null;
    banned?: boolean;
    locked?: boolean;
    primary_email_address_id?: string | null;
    email_addresses?: Array<{
      id: string;
      email_address: string;
      verification?: { status?: string } | null;
    }>;
  };
  if (user.banned || user.locked) return { ok: false, reason: "ACCOUNT_BLOCKED" };

  const primary = user.email_addresses?.find((e) => e.id === user.primary_email_address_id);
  if (!primary || primary.verification?.status !== "verified") {
    return { ok: false, reason: "NO_VERIFIED_EMAIL" };
  }

  const email = primary.email_address.toLowerCase();
  const fullName = [user.first_name, user.last_name]
    .map((s) => s?.trim())
    .filter(Boolean)
    .join(" ");
  return { ok: true, profile: { email, displayName: fullName || email.split("@")[0] } };
}
