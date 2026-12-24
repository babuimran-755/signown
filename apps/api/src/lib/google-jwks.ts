import { base64UrlDecode } from "./ids.ts";

const GOOGLE_JWKS_URL = "https://www.googleapis.com/oauth2/v3/certs";
const ALLOWED_ISSUERS = new Set(["https://accounts.google.com", "accounts.google.com"]);
const textEncoder = new TextEncoder();
const textDecoder = new TextDecoder();

export interface GoogleIdTokenClaims {
  sub: string;
  email: string;
  email_verified: boolean;
  name?: string;
  aud: string;
  iss: string;
  exp: number;
  iat: number;
  auth_time?: number;
}

interface GoogleJwk extends JsonWebKey {
  kid: string;
  alg?: string;
}

interface CachedJwks {
  keys: Map<string, GoogleJwk>;
  expiresAtMs: number;
}

let memoryCache: CachedJwks | null = null;

async function fetchGoogleJwks(forceRefresh = false): Promise<Map<string, GoogleJwk>> {
  const now = Date.now();
  if (!forceRefresh && memoryCache && memoryCache.expiresAtMs > now) {
    return memoryCache.keys;
  }

  const res = await fetch(GOOGLE_JWKS_URL, {
    cf: { cacheTtl: 3600, cacheEverything: true },
  } as RequestInit);

  if (!res.ok) {
    throw new Error(`Failed to fetch Google JWKS: HTTP ${res.status}`);
  }

  const body = (await res.json()) as { keys: GoogleJwk[] };
  const map = new Map<string, GoogleJwk>();
  for (const jwk of body.keys ?? []) {
    if (jwk.kid) map.set(jwk.kid, jwk);
  }

  const cacheControl = res.headers.get("cache-control") ?? "";
  const maxAgeMatch = cacheControl.match(/max-age=(\d+)/);
  const ttlMs = maxAgeMatch ? Number(maxAgeMatch[1]) * 1000 : 3600_000;

  memoryCache = {
    keys: map,
    expiresAtMs: now + Math.max(60_000, Math.min(ttlMs, 6 * 3600_000)),
  };
  return map;
}

/**
 * Verifies a Google Sign-In ID token (RS256) using native WebCrypto and cached JWKS.
 */
export async function verifyGoogleIdToken(
  idToken: string,
  allowedClientIds: string[],
): Promise<GoogleIdTokenClaims | null> {
  try {
    const parts = idToken.split(".");
    if (parts.length !== 3) return null;

    const [headerB64, payloadB64, sigB64] = parts;
    const header = JSON.parse(textDecoder.decode(base64UrlDecode(headerB64))) as {
      alg?: string;
      kid?: string;
    };
    if (header.alg !== "RS256" || !header.kid) return null;

    let jwks = await fetchGoogleJwks(false);
    let jwk = jwks.get(header.kid);
    if (!jwk) {
      jwks = await fetchGoogleJwks(true);
      jwk = jwks.get(header.kid);
      if (!jwk) return null;
    }

    const key = await crypto.subtle.importKey(
      "jwk",
      jwk,
      { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
      false,
      ["verify"],
    );

    const inputBytes = textEncoder.encode(`${headerB64}.${payloadB64}`);
    const inputCopy = new Uint8Array(inputBytes.byteLength);
    inputCopy.set(inputBytes);

    const sigBytes = base64UrlDecode(sigB64);
    const sigCopy = new Uint8Array(sigBytes.byteLength);
    sigCopy.set(sigBytes);

    const valid = await crypto.subtle.verify("RSASSA-PKCS1-v1_5", key, sigCopy, inputCopy);
    if (!valid) return null;

    const claims = JSON.parse(textDecoder.decode(base64UrlDecode(payloadB64))) as GoogleIdTokenClaims;
    const nowSec = Math.floor(Date.now() / 1000);

    if (!ALLOWED_ISSUERS.has(claims.iss)) return null;
    if (!allowedClientIds.includes(claims.aud)) return null;
    if (typeof claims.exp !== "number" || claims.exp <= nowSec) return null;
    if (!claims.sub || !claims.email || claims.email_verified !== true) return null;

    return claims;
  } catch {
    return null;
  }
}
