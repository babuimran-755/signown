import { base64UrlDecode, base64UrlEncode } from "./ids.ts";

const textEncoder = new TextEncoder();
const textDecoder = new TextDecoder();

export interface SessionJwtPayload {
  sub: string; // user_id
  sv: number; // session_version
  auth_time: number; // epoch seconds
  iat: number; // epoch seconds
  exp: number; // epoch seconds
}

async function importHmacKey(secret: string): Promise<CryptoKey> {
  const bytes = textEncoder.encode(secret);
  const copy = new Uint8Array(bytes.byteLength);
  copy.set(bytes);
  return crypto.subtle.importKey(
    "raw",
    copy,
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign", "verify"],
  );
}

export async function signSessionJwt(
  secret: string,
  payload: Omit<SessionJwtPayload, "iat" | "exp">,
  ttlSeconds = 3600,
): Promise<{ token: string; expiresAtMs: number }> {
  const nowSec = Math.floor(Date.now() / 1000);
  const fullPayload: SessionJwtPayload = {
    ...payload,
    iat: nowSec,
    exp: nowSec + ttlSeconds,
  };

  const headerB64 = base64UrlEncode(textEncoder.encode(JSON.stringify({ alg: "HS256", typ: "JWT" })));
  const payloadB64 = base64UrlEncode(textEncoder.encode(JSON.stringify(fullPayload)));
  const signingInput = `${headerB64}.${payloadB64}`;

  const key = await importHmacKey(secret);
  const inputBytes = textEncoder.encode(signingInput);
  const inputCopy = new Uint8Array(inputBytes.byteLength);
  inputCopy.set(inputBytes);

  const sig = new Uint8Array(await crypto.subtle.sign("HMAC", key, inputCopy));
  return {
    token: `${signingInput}.${base64UrlEncode(sig)}`,
    expiresAtMs: fullPayload.exp * 1000,
  };
}

export async function verifySessionJwt(
  secret: string,
  token: string,
): Promise<SessionJwtPayload | null> {
  try {
    const parts = token.split(".");
    if (parts.length !== 3) return null;

    const [headerB64, payloadB64, sigB64] = parts;
    const header = JSON.parse(textDecoder.decode(base64UrlDecode(headerB64))) as { alg?: string };
    if (header.alg !== "HS256") return null;

    const key = await importHmacKey(secret);
    const inputBytes = textEncoder.encode(`${headerB64}.${payloadB64}`);
    const inputCopy = new Uint8Array(inputBytes.byteLength);
    inputCopy.set(inputBytes);

    const sigBytes = base64UrlDecode(sigB64);
    const sigCopy = new Uint8Array(sigBytes.byteLength);
    sigCopy.set(sigBytes);

    const valid = await crypto.subtle.verify("HMAC", key, sigCopy, inputCopy);
    if (!valid) return null;

    const payload = JSON.parse(textDecoder.decode(base64UrlDecode(payloadB64))) as SessionJwtPayload;
    const nowSec = Math.floor(Date.now() / 1000);
    if (
      typeof payload.sub !== "string" ||
      typeof payload.sv !== "number" ||
      typeof payload.exp !== "number" ||
      payload.exp <= nowSec
    ) {
      return null;
    }
    return payload;
  } catch {
    return null;
  }
}
