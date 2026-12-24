import { base64UrlDecode, bytesToHex } from "./ids.ts";

const textEncoder = new TextEncoder();

export async function sha256Hex(data: Uint8Array | string): Promise<string> {
  const input = typeof data === "string" ? textEncoder.encode(data) : data;
  const copy = new Uint8Array(input.byteLength);
  copy.set(input);
  const digest = await crypto.subtle.digest("SHA-256", copy);
  return bytesToHex(new Uint8Array(digest));
}

/**
 * Converts an ASN.1 DER ECDSA P-256 signature (emitted by Android Keystore)
 * to raw IEEE P1363 format (r || s, fixed 64 bytes) required by WebCrypto.
 * Returns null if DER encoding is malformed.
 */
export function derToP1363(der: Uint8Array, partLength = 32): Uint8Array | null {
  if (der.length < 8 || der[0] !== 0x30) return null;

  let offset = 1;
  let seqLen = der[offset++];
  if (seqLen & 0x80) {
    const lenBytes = seqLen & 0x7f;
    if (lenBytes === 0 || lenBytes > 2 || offset + lenBytes > der.length) return null;
    seqLen = 0;
    for (let i = 0; i < lenBytes; i++) {
      seqLen = (seqLen << 8) | der[offset++];
    }
  }
  if (offset + seqLen !== der.length) return null;

  const readInt = (): Uint8Array | null => {
    if (offset + 2 > der.length || der[offset++] !== 0x02) return null;
    const len = der[offset++];
    if (len === 0 || offset + len > der.length) return null;
    let slice = der.slice(offset, offset + len);
    offset += len;

    // Strip a single leading sign byte 0x00 if present (negative-prevention padding)
    while (slice.length > partLength && slice[0] === 0x00) {
      slice = slice.slice(1);
    }
    if (slice.length > partLength) return null;

    const out = new Uint8Array(partLength);
    out.set(slice, partLength - slice.length);
    return out;
  };

  const r = readInt();
  const s = readInt();
  if (!r || !s || offset !== der.length) return null;

  const combined = new Uint8Array(partLength * 2);
  combined.set(r, 0);
  combined.set(s, partLength);
  return combined;
}

/**
 * Normalizes either a raw 64-byte IEEE P1363 signature or an ASN.1 DER signature
 * into 64-byte P1363 for WebCrypto verification.
 */
export function normalizeEcdsaP256Signature(sigBytes: Uint8Array): Uint8Array | null {
  if (sigBytes.length === 64) {
    return sigBytes;
  }
  return derToP1363(sigBytes, 32);
}

/**
 * Verifies an ECDSA P-256 / SHA-256 signature against an SPKI public key using native WebCrypto.
 */
export async function verifyEcdsaP256Signature(
  spkiBase64Url: string,
  signatureBase64Url: string,
  message: string,
): Promise<boolean> {
  try {
    const spkiBytes = base64UrlDecode(spkiBase64Url);
    const spkiCopy = new Uint8Array(spkiBytes.byteLength);
    spkiCopy.set(spkiBytes);

    const rawSig = base64UrlDecode(signatureBase64Url);
    const p1363 = normalizeEcdsaP256Signature(rawSig);
    if (!p1363) return false;

    const sigCopy = new Uint8Array(p1363.byteLength);
    sigCopy.set(p1363);

    const msgBytes = textEncoder.encode(message);
    const msgCopy = new Uint8Array(msgBytes.byteLength);
    msgCopy.set(msgBytes);

    const key = await crypto.subtle.importKey(
      "spki",
      spkiCopy,
      { name: "ECDSA", namedCurve: "P-256" },
      false,
      ["verify"],
    );

    return await crypto.subtle.verify(
      { name: "ECDSA", hash: "SHA-256" },
      key,
      sigCopy,
      msgCopy,
    );
  } catch {
    return false;
  }
}

export async function computeKeyFingerprint(spkiBase64Url: string): Promise<string> {
  return sha256Hex(base64UrlDecode(spkiBase64Url));
}
